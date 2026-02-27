package org.jkiss.dbeaver.ext.privacy.tools;

import org.jkiss.dbeaver.ext.privacy.PrivacyPlugin;
import org.jkiss.dbeaver.ext.privacy.core.DatabaseConnectionProvider.ConnectionInfo;
import org.jkiss.dbeaver.ext.privacy.python.EmbeddedPythonManager;
import org.jkiss.dbeaver.ext.privacy.python.PythonProcessExecutor;
import org.jkiss.dbeaver.ext.privacy.ui.ErrorDialogHelper;

import java.io.File;
import java.io.FileWriter;
import java.io.InputStream;
import java.nio.file.Files;
import java.nio.file.StandardCopyOption;
import java.util.*;
import java.util.concurrent.CompletableFuture;
import com.google.gson.Gson;
import com.google.gson.JsonObject;

public class QrlewTool implements PrivacyTool {
    
    private static final Gson gson = new Gson();
    
    @Override
    public String getName() {
        return "Qrlew";
    }
    
    @Override
    public CompletableFuture<ToolResult> execute(String query, Map<String, Object> parameters, 
                                                 ConnectionInfo connection) {
        return CompletableFuture.supplyAsync(() -> {
            try {
                System.out.println("=== Qrlew Tool Execution ===");
                
                EmbeddedPythonManager pythonManager = PrivacyPlugin.getDefault().getPythonManager();
                if (pythonManager == null) {
                    ErrorDialogHelper.showError("Qrlew Error", "Python manager not initialized");
                    return ToolResult.error("Python manager not initialized");
                }
                
                EmbeddedPythonManager.PythonEnv env = pythonManager.getEnvironment("qrlew");
                if (env == null) {
                    String msg = "Qrlew environment not found. Please wait for Python initialization.";
                    ErrorDialogHelper.showError("Qrlew Not Ready", msg);
                    return ToolResult.error(msg);
                }
                
                String pythonExe = env.getPythonExecutable();
                if (pythonExe == null) {
                    ErrorDialogHelper.showError("Qrlew Error", "Python executable not found");
                    return ToolResult.error("Python executable not found");
                }
                
                System.out.println("Python executable: " + pythonExe);
                
                File scriptFile = getOrCreateScript();
                if (scriptFile == null || !scriptFile.exists()) {
                    String msg = "Failed to create script file";
                    ErrorDialogHelper.showError("Qrlew Error", msg);
                    return ToolResult.error(msg);
                }
                
                System.out.println("Script file: " + scriptFile.getAbsolutePath());
                
                double epsilon = ((Number) parameters.get("epsilon")).doubleValue();
                double delta = ((Number) parameters.get("delta")).doubleValue();
                
                System.out.println("Epsilon: " + epsilon + ", Delta: " + delta);
                
                String dbUrl = buildDatabaseUrl(connection);
                System.out.println("Database URL: " + maskPassword(dbUrl));
                System.out.println("Query: " + query.substring(0, Math.min(100, query.length())) + "...");
                
                CompletableFuture<PythonProcessExecutor.ExecutionResult> future = 
                    PythonProcessExecutor.executeAsync(
                        pythonExe, scriptFile,
                        "--url", dbUrl,
                        "--query", query,
                        "--epsilon", String.valueOf(epsilon),
                        "--delta", String.valueOf(delta)
                    );
                
                PythonProcessExecutor.ExecutionResult result = future.join();
                
                if (!result.isSuccess()) {
                    String errorMsg = result.getError();
                    if (errorMsg.contains("ModuleNotFoundError")) {
                        ErrorDialogHelper.showError("Missing Dependencies", 
                            "Missing Python package. Please install: sqlalchemy, pyqrlew, psycopg2, sqlparse");
                        return ToolResult.error(errorMsg, "DEPENDENCY_ERROR");
                    }
                    ErrorDialogHelper.showError("Qrlew Failed", errorMsg);
                    return ToolResult.error(errorMsg);
                }
                
                return parseQrlewOutput(result.getOutput());
                
            } catch (Exception e) {
                e.printStackTrace();
                ErrorDialogHelper.showError("Qrlew Exception", e.getMessage());
                return ToolResult.error(e.getMessage());
            }
        });
    }
    
    @Override
    public boolean isAvailable() {
        try {
            EmbeddedPythonManager pythonManager = PrivacyPlugin.getDefault().getPythonManager();
            if (pythonManager == null) return false;
            EmbeddedPythonManager.PythonEnv env = pythonManager.getEnvironment("qrlew");
            return env != null && env.getPythonExecutable() != null;
        } catch (Exception e) {
            return false;
        }
    }
    
    private String maskPassword(String url) {
        return url.replaceAll(":[^:@]+@", ":***@");
    }
    
    /**
     * Copy script and config files to temporary directory
     * FIXED: Don't delete temp directory until JVM exits
     */
    private File getOrCreateScript() {
        try {
            // Create temporary directory - DON'T call deleteOnExit() yet
            File tempDir = Files.createTempDirectory("qrlew_").toFile();
            
            if (!tempDir.exists()) {
                System.err.println("ERROR: Failed to create temp directory");
                return null;
            }
            
            System.out.println("Created temp directory: " + tempDir.getAbsolutePath());
            
            // Verify directory is writable
            if (!tempDir.canWrite()) {
                System.err.println("ERROR: Temp directory not writable: " + tempDir);
                return null;
            }
            
            // Copy main script
            InputStream scriptStream = null;
            try {
                scriptStream = PrivacyPlugin.getDefault().getBundle()
                    .getResource("resources/python/qrlew_executor.py")
                    .openStream();
            } catch (Exception e) {
                System.err.println("ERROR: qrlew_executor.py not found in plugin resources");
                e.printStackTrace();
                return null;
            }
            
            if (scriptStream == null) {
                System.err.println("ERROR: Script stream is null");
                return null;
            }
            
            File scriptFile = new File(tempDir, "qrlew_executor.py");
            Files.copy(scriptStream, scriptFile.toPath(), StandardCopyOption.REPLACE_EXISTING);
            scriptStream.close();
            
            // Verify file was created
            if (!scriptFile.exists()) {
                System.err.println("ERROR: Failed to copy script file to: " + scriptFile);
                return null;
            }
            
            // On Linux, make script executable
            if (!System.getProperty("os.name").toLowerCase().contains("win")) {
                scriptFile.setExecutable(true);
            }
            
            System.out.println("✓ Copied qrlew_executor.py to: " + scriptFile.getAbsolutePath());
            System.out.println("  File exists: " + scriptFile.exists());
            System.out.println("  File readable: " + scriptFile.canRead());
            
            // Create qrlew subdirectory
            File qrlewDir = new File(tempDir, "qrlew");
            if (!qrlewDir.mkdir()) {
                System.err.println("ERROR: Failed to create qrlew subdirectory");
                return null;
            }
            
            System.out.println("✓ Created qrlew subdirectory: " + qrlewDir.getAbsolutePath());
            
            // Copy unsupported_functions.txt
            try {
                InputStream configStream = PrivacyPlugin.getDefault().getBundle()
                    .getResource("resources/python/qrlew/unsupported_functions.txt")
                    .openStream();
                
                if (configStream != null) {
                    File configFile = new File(qrlewDir, "unsupported_functions.txt");
                    Files.copy(configStream, configFile.toPath(), StandardCopyOption.REPLACE_EXISTING);
                    configStream.close();
                    
                    System.out.println("✓ Copied unsupported_functions.txt");
                } else {
                    System.err.println("Warning: unsupported_functions.txt not found");
                }
            } catch (Exception e) {
                System.err.println("Warning: Could not copy unsupported_functions.txt: " + e.getMessage());
            }
            
            // NOW register for deletion on exit (after everything is created)
            // tempDir.deleteOnExit();
            // scriptFile.deleteOnExit();
            // qrlewDir.deleteOnExit();
            
            // Double-check everything before returning
            if (!tempDir.exists()) {
                System.err.println("FATAL: Temp directory disappeared!");
                return null;
            }
            
            if (!scriptFile.exists()) {
                System.err.println("FATAL: Script file disappeared!");
                return null;
            }
            
            System.out.println("✓ All files ready. Temp directory: " + tempDir.getAbsolutePath());
            
            return scriptFile;
            
        } catch (Exception e) {
            System.err.println("ERROR in getOrCreateScript:");
            e.printStackTrace();
            return null;
        }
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
    
    private ToolResult parseQrlewOutput(String output) {
        try {
            // Log the raw output for debugging
            System.out.println("=== Raw Python Output ===");
            System.out.println(output);
            System.out.println("=== End Raw Output ===");
            
            int jsonStart = output.indexOf("{");
            int jsonEnd = output.lastIndexOf("}") + 1;
            
            if (jsonStart == -1) {
                String msg = "No JSON found in Python output. Output was: " + output.substring(0, Math.min(200, output.length()));
                System.err.println(msg);
                ErrorDialogHelper.showError("Parse Error", msg);
                return ToolResult.error(msg);
            }
            
            String jsonOutput = output.substring(jsonStart, jsonEnd);
            System.out.println("Extracted JSON: " + jsonOutput);
            
            JsonObject json = gson.fromJson(jsonOutput, JsonObject.class);
            
            if (!json.get("success").getAsBoolean()) {
                String error = json.get("error").getAsString();
                String errorType = json.has("error_type") ? json.get("error_type").getAsString() : null;
                String userMessage = ErrorDialogHelper.formatErrorMessage(error, errorType);
                ErrorDialogHelper.showError("Qrlew Query Failed", userMessage);
                return ToolResult.error(error, errorType);
            }
            
            List<String> columns = gson.fromJson(json.get("columns"), List.class);
            List<Map<String, Object>> rows = gson.fromJson(json.get("rows"), List.class);
            return ToolResult.success(rows, columns);
            
        } catch (Exception e) {
            System.err.println("Parse error:");
            e.printStackTrace();
            ErrorDialogHelper.showError("Parse Error", e.getMessage());
            return ToolResult.error(e.getMessage());
        }
    }
    
    private String extractDbName(String url) {
        int lastSlash = url.lastIndexOf('/');
        if (lastSlash > 0) {
            String dbPart = url.substring(lastSlash + 1);
            int questionMark = dbPart.indexOf('?');
            return questionMark > 0 ? dbPart.substring(0, questionMark) : dbPart;
        }
        return "postgres";
    }
    
    private String extractHost(String url) {
        try {
            return url.split("//")[1].split("/")[0].split(":")[0];
        } catch (Exception e) {
            return "localhost";
        }
    }
    
    private String extractPort(String url) {
        try {
            String[] parts = url.split("//")[1].split("/")[0].split(":");
            return parts.length > 1 ? parts[1] : "5432";
        } catch (Exception e) {
            return "5432";
        }
    }
}