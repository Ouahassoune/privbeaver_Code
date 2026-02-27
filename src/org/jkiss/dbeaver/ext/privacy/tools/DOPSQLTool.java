package org.jkiss.dbeaver.ext.privacy.tools;

import org.jkiss.dbeaver.ext.privacy.PrivacyPlugin;
import org.jkiss.dbeaver.ext.privacy.core.DatabaseConnectionProvider.ConnectionInfo;
import org.jkiss.dbeaver.ext.privacy.python.EmbeddedPythonManager;
import org.jkiss.dbeaver.ext.privacy.ui.ErrorDialogHelper;

import java.io.*;
import java.lang.management.ManagementFactory;
import java.lang.management.ThreadMXBean;
import java.net.URL;
import java.nio.file.*;
import java.util.*;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import com.google.gson.Gson;
import com.google.gson.JsonObject;

public class DOPSQLTool implements PrivacyTool {

    private static final Gson gson = new Gson();
    private static Path cachedScriptsPath = null;
    private static final int TIMEOUT_SECONDS = 300;

    private static final ExecutorService DOPSQL_EXECUTOR =
        Executors.newFixedThreadPool(1, r -> {
            Thread t = new Thread(r, "DOP-SQL-Worker");
            t.setDaemon(true);
            return t;
        });

    private static void logThreadCount(String step) {
        ThreadMXBean threadMXBean = ManagementFactory.getThreadMXBean();
        int count = threadMXBean.getThreadCount();
        System.out.println("[THREAD-COUNT] " + step + " → " + count + " threads active");
    }

    @Override
    public String getName() {
        return "DOP-SQL";
    }

    @Override
    public CompletableFuture<ToolResult> execute(String query, Map<String, Object> parameters,
                                                 ConnectionInfo connection) {
        return CompletableFuture.supplyAsync(() -> {
            try {
                System.out.println("\n=== DOP-SQL Tool Execution ===");
                logThreadCount("START");

                EmbeddedPythonManager pythonManager = PrivacyPlugin.getDefault().getPythonManager();
                if (pythonManager == null) {
                    ErrorDialogHelper.showError("DOP-SQL Error", "Python manager not initialized");
                    return ToolResult.error("Python manager not initialized");
                }

                EmbeddedPythonManager.PythonEnv env = pythonManager.getEnvironment("dopsql");
                if (env == null) {
                    ErrorDialogHelper.showError("DOP-SQL Not Ready", "DOP-SQL environment not found");
                    return ToolResult.error("DOP-SQL environment not found");
                }

                String pythonExe = env.getPythonExecutable();
                if (pythonExe == null) {
                    ErrorDialogHelper.showError("DOP-SQL Error", "Python executable not found");
                    return ToolResult.error("Python executable not found");
                }

                System.out.println("Python: " + pythonExe);
                logThreadCount("BEFORE-SCRIPT-EXTRACT");

                Path scriptsPath = getOrExtractScripts();
                if (scriptsPath == null || !Files.exists(scriptsPath)) {
                    ErrorDialogHelper.showError("DOP-SQL Error", "Failed to extract DOP-SQL scripts");
                    return ToolResult.error("Failed to extract DOP-SQL scripts");
                }

                System.out.println("Scripts: " + scriptsPath);
                logThreadCount("AFTER-SCRIPT-EXTRACT");

                double epsilon = ((Number) parameters.get("epsilon")).doubleValue();
                double beta = ((Number) parameters.get("beta")).doubleValue();

                System.out.println("Epsilon: " + epsilon + ", Beta: " + beta);

                String dbUrl = buildDatabaseUrl(connection);
                System.out.println("Database URL: " + maskPassword(dbUrl));

                List<String> command = new ArrayList<>();
                command.add(pythonExe);
                command.add("-u");
                command.add(scriptsPath.resolve("dopsql_executor.py").toString());
                command.add("--url");
                command.add(dbUrl);
                command.add("--query");
                command.add(query);
                command.add("--epsilon");
                command.add(String.valueOf(epsilon));
                command.add("--beta");
                command.add(String.valueOf(beta));

                ProcessBuilder pb = new ProcessBuilder(command);
                pb.directory(scriptsPath.toFile());

                Map<String, String> envVars = pb.environment();

                Path sitePackages = env.getSitePackagesPath();
                if (sitePackages != null && Files.exists(sitePackages)) {
                    String pythonPath = scriptsPath.toString() + File.pathSeparator + sitePackages.toString();
                    envVars.put("PYTHONPATH", pythonPath);
                    System.out.println("PYTHONPATH: " + pythonPath);
                } else {
                    System.err.println("WARNING: site-packages not found at: " + sitePackages);
                }

                envVars.put("PYTHONNOUSERSITE", "1");
                envVars.put("PYTHONDONTWRITEBYTECODE", "1");
                envVars.put("OMP_NUM_THREADS", "1");
                envVars.put("OPENBLAS_NUM_THREADS", "1");
                envVars.put("MKL_NUM_THREADS", "1");
                envVars.put("NUMEXPR_NUM_THREADS", "1");
                envVars.put("PYTHONUNBUFFERED", "1");

                logThreadCount("BEFORE-PROCESS-START");
                System.out.println("Starting process...");
                Process process = pb.start();
                System.out.println("Process started. PID info: " + process.toString());
                logThreadCount("AFTER-PROCESS-START");

                StringBuilder output = new StringBuilder();
                StringBuilder errors = new StringBuilder();

                // Use inline reading without extra threads to reduce thread count
                System.out.println("Starting output reader threads...");
                logThreadCount("BEFORE-READER-THREADS");

                Thread outputThread = new Thread(() -> {
                    System.out.println("[STDOUT-READER] started");
                    try (BufferedReader reader = new BufferedReader(
                            new InputStreamReader(process.getInputStream()))) {
                        String line;
                        while ((line = reader.readLine()) != null) {
                            System.out.println("[OUT] " + line);
                            output.append(line).append("\n");
                        }
                    } catch (IOException e) {
                        System.err.println("[STDOUT-READER] error: " + e.getMessage());
                    }
                    System.out.println("[STDOUT-READER] finished");
                }, "DOP-SQL-stdout");
                outputThread.setDaemon(true);
                outputThread.start();

                Thread errorThread = new Thread(() -> {
                    System.out.println("[STDERR-READER] started");
                    try (BufferedReader reader = new BufferedReader(
                            new InputStreamReader(process.getErrorStream()))) {
                        String line;
                        while ((line = reader.readLine()) != null) {
                            System.err.println("[ERR] " + line);
                            errors.append(line).append("\n");
                        }
                    } catch (IOException e) {
                        System.err.println("[STDERR-READER] error: " + e.getMessage());
                    }
                    System.out.println("[STDERR-READER] finished");
                }, "DOP-SQL-stderr");
                errorThread.setDaemon(true);
                errorThread.start();

                logThreadCount("AFTER-READER-THREADS");

                // Log thread count every 30 seconds while waiting
                System.out.println("Waiting for process (timeout: " + TIMEOUT_SECONDS + "s)...");

                long startTime = System.currentTimeMillis();
                boolean completed = false;
                while (!completed) {
                    completed = process.waitFor(30, TimeUnit.SECONDS);
                    long elapsed = (System.currentTimeMillis() - startTime) / 1000;
                    if (!completed) {
                        logThreadCount("WAITING-" + elapsed + "s");
                        System.out.println("[WAITING] Process still running at " + elapsed + "s");
                        if (elapsed >= TIMEOUT_SECONDS) {
                            break;
                        }
                    }
                }

                if (!completed) {
                    process.destroyForcibly();
                    String msg = "DOP-SQL timeout after " + TIMEOUT_SECONDS + "s.";
                    ErrorDialogHelper.showError("DOP-SQL Timeout", msg);
                    return ToolResult.error(msg, "TIMEOUT");
                }

                logThreadCount("PROCESS-COMPLETED");
                outputThread.join(5000);
                errorThread.join(5000);
                logThreadCount("READERS-JOINED");

                int exitCode = process.exitValue();
                System.out.println("Exit code: " + exitCode);

                if (exitCode != 0) {
                    String errorMsg = errors.toString().trim();
                    if (errorMsg.isEmpty()) errorMsg = "Process exited with code " + exitCode;

                    if (errorMsg.contains("ModuleNotFoundError")) {
                        ErrorDialogHelper.showError("Missing Dependencies",
                            "Missing Python package for DOP-SQL.\n\nError: " + errorMsg);
                        return ToolResult.error(errorMsg, "DEPENDENCY_ERROR");
                    }

                    ErrorDialogHelper.showError("DOP-SQL Failed", errorMsg);
                    return ToolResult.error(errorMsg);
                }

                return parseOutput(output.toString());

            } catch (Exception e) {
                e.printStackTrace();
                ErrorDialogHelper.showError("DOP-SQL Exception", e.getMessage());
                return ToolResult.error("Exception: " + e.getMessage());
            }
        }, DOPSQL_EXECUTOR);
    }

    @Override
    public boolean isAvailable() {
        try {
            EmbeddedPythonManager pythonManager = PrivacyPlugin.getDefault().getPythonManager();
            if (pythonManager == null) return false;
            EmbeddedPythonManager.PythonEnv env = pythonManager.getEnvironment("dopsql");
            return env != null && env.getPythonExecutable() != null;
        } catch (Exception e) {
            return false;
        }
    }

    private String maskPassword(String url) {
        return url.replaceAll(":[^:@]+@", ":***@");
    }

    private String buildDatabaseUrl(ConnectionInfo connection) {
        String url = connection.getUrl().replace("jdbc:", "");
        if (!url.contains("@")) {
            return String.format("postgresql://%s:%s@%s:%s/%s",
                connection.getUsername(), connection.getPassword(),
                extractHost(url), extractPort(url), extractDbName(url));
        }
        return url;
    }

    private synchronized Path getOrExtractScripts() {
        if (cachedScriptsPath != null && Files.exists(cachedScriptsPath)) {
            System.out.println("Using cached scripts at: " + cachedScriptsPath);
            return cachedScriptsPath;
        }

        try {
            System.out.println("Extracting DOP-SQL scripts...");
            Path tempDir = Files.createTempDirectory("dbeaver-dopsql-");
            System.out.println("Created temp directory: " + tempDir);

            extractResource("/resources/python/dopsql_executor.py",
                          tempDir.resolve("dopsql_executor.py"));
            extractDirectory("/resources/python/dopsql/src", tempDir.resolve("src"));
            extractDirectory("/resources/python/dopsql/config", tempDir.resolve("config"));

            try {
                Path dopsqlDir = tempDir.resolve("dopsql");
                Files.createDirectories(dopsqlDir);
                extractResource("/resources/python/dopsql/unsupported_functions.txt",
                              dopsqlDir.resolve("unsupported_functions.txt"));
                System.out.println("✓ Extracted unsupported_functions.txt");
            } catch (Exception e) {
                System.err.println("Warning: Could not extract unsupported_functions.txt: " + e.getMessage());
            }

            Path executorPath = tempDir.resolve("dopsql_executor.py");
            if (!Files.exists(executorPath)) {
                System.err.println("ERROR: dopsql_executor.py was not extracted");
                return null;
            }

            if (!System.getProperty("os.name").toLowerCase().contains("win")) {
                executorPath.toFile().setExecutable(true);
            }

            cachedScriptsPath = tempDir;
            System.out.println("✓ Scripts extracted to: " + tempDir);
            return tempDir;

        } catch (Exception e) {
            System.err.println("ERROR extracting scripts: " + e.getMessage());
            e.printStackTrace();
            return null;
        }
    }

    private void extractDirectory(String resourcePath, Path destination) throws IOException {
        Files.createDirectories(destination);

        Map<String, String[]> structure = new HashMap<>();
        structure.put("/resources/python/dopsql/src", new String[]{
            "__init__.py", "parser.py", "process.py", "util.py"
        });
        structure.put("/resources/python/dopsql/src/algorithm", new String[]{
            "FastSJA.py", "MultiSJA.py", "MultiSJF.py",
            "MaxSJA1.py", "MaxSJA2.py", "OptSJA.py"
        });
        structure.put("/resources/python/dopsql/config", new String[]{
            "parameter.config", "primary_keys.txt",
            "foreign_keys.txt", "table.txt"
        });

        String[] files = structure.get(resourcePath);
        if (files != null) {
            for (String file : files) {
                try {
                    extractResource(resourcePath + "/" + file, destination.resolve(file));
                } catch (Exception e) {
                    System.err.println("Warning: Could not extract " + file + ": " + e.getMessage());
                }
            }
        }

        if (resourcePath.endsWith("/src")) {
            extractDirectory(resourcePath + "/algorithm", destination.resolve("algorithm"));
        }
    }

    private void extractResource(String resourcePath, Path destination) throws IOException {
        URL url = PrivacyPlugin.getDefault().getBundle().getEntry(resourcePath);
        if (url == null) throw new IOException("Resource not found: " + resourcePath);

        Files.createDirectories(destination.getParent());

        try (InputStream in = url.openStream();
             OutputStream out = Files.newOutputStream(destination)) {
            byte[] buffer = new byte[8192];
            int bytesRead;
            while ((bytesRead = in.read(buffer)) != -1) {
                out.write(buffer, 0, bytesRead);
            }
        }
        System.out.println("  Extracted: " + destination.getFileName());
    }

    private ToolResult parseOutput(String output) {
        try {
            System.out.println("=== Raw DOP-SQL Output ===");
            System.out.println(output);
            System.out.println("=== End Raw Output ===");

            int jsonStart = output.indexOf("{");
            int jsonEnd = output.lastIndexOf("}") + 1;

            if (jsonStart == -1 || jsonEnd <= jsonStart) {
                String msg = "No JSON found in output. Output was: " +
                             output.substring(0, Math.min(200, output.length()));
                ErrorDialogHelper.showError("DOP-SQL Parse Error", msg);
                return ToolResult.error(msg);
            }

            String jsonOutput = output.substring(jsonStart, jsonEnd);
            JsonObject json = gson.fromJson(jsonOutput, JsonObject.class);

            if (!json.get("success").getAsBoolean()) {
                String error = json.get("error").getAsString();
                String errorType = json.has("error_type") ? json.get("error_type").getAsString() : null;
                String userMessage = ErrorDialogHelper.formatErrorMessage(error, errorType);
                ErrorDialogHelper.showError("DOP-SQL Query Failed", userMessage);
                return ToolResult.error(error, errorType);
            }

            List<String> columns = gson.fromJson(json.get("columns"), List.class);
            List<Map<String, Object>> rows = gson.fromJson(json.get("rows"), List.class);
            return ToolResult.success(rows, columns);

        } catch (Exception e) {
            e.printStackTrace();
            ErrorDialogHelper.showError("DOP-SQL Parse Error", "Failed to parse output: " + e.getMessage());
            return ToolResult.error("Failed to parse output: " + e.getMessage());
        }
    }

    private String extractDbName(String url) {
        int lastSlash = url.lastIndexOf('/');
        if (lastSlash > 0 && lastSlash < url.length() - 1) {
            String dbPart = url.substring(lastSlash + 1);
            int questionMark = dbPart.indexOf('?');
            return questionMark > 0 ? dbPart.substring(0, questionMark) : dbPart;
        }
        return "postgres";
    }

    private String extractHost(String url) {
        try { return url.split("//")[1].split("/")[0].split(":")[0]; }
        catch (Exception e) { return "localhost"; }
    }

    private String extractPort(String url) {
        try {
            String[] parts = url.split("//")[1].split("/")[0].split(":");
            return parts.length > 1 ? parts[1] : "5432";
        } catch (Exception e) { return "5432"; }
    }
}