package org.jkiss.dbeaver.ext.privacy.python;

import java.io.BufferedReader;
import java.io.File;
import java.io.InputStreamReader;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.TimeUnit;

public class PythonProcessExecutor {
    
    private static final int TIMEOUT_SECONDS = 300;
    
    public static CompletableFuture<ExecutionResult> executeAsync(
            String pythonExecutable, File scriptFile, String... args) {
        
        return CompletableFuture.supplyAsync(() -> {
            try {
                List<String> command = new ArrayList<>();
                command.add(pythonExecutable);
                command.add("-u"); 
                command.add(scriptFile.getAbsolutePath());
                for (String arg : args) {
                    command.add(arg);
                }
                
                ProcessBuilder pb = new ProcessBuilder(command);
                
                // CRITICAL FIX: Set PYTHONPATH to site-packages
                Map<String, String> env = pb.environment();
                
                // Get Python executable path
                Path pythonPath = Paths.get(pythonExecutable);
                Path pythonDir = pythonPath.getParent();
                
                // Determine environment root
                Path envRoot;
                String dirName = pythonDir.getFileName().toString().toLowerCase();
                if (dirName.equals("scripts") || dirName.equals("bin")) {
                    envRoot = pythonDir.getParent();
                } else {
                    envRoot = pythonDir;
                }
                
                // Determine site-packages location based on OS
                String os = System.getProperty("os.name").toLowerCase();
                Path sitePackages;
                
                if (os.contains("win")) {
                    // Windows: env_root/Lib/site-packages
                    sitePackages = envRoot.resolve("Lib").resolve("site-packages");
                } else {
                    // Linux/Mac: env_root/lib/python3.*/site-packages
                    Path libDir = envRoot.resolve("lib");
                    
                    // Try to find python3.X directory
                    try {
                        sitePackages = java.nio.file.Files.list(libDir)
                            .filter(p -> p.getFileName().toString().startsWith("python3"))
                            .findFirst()
                            .map(p -> p.resolve("site-packages"))
                            .orElse(libDir.resolve("python3.10").resolve("site-packages"));
                    } catch (Exception e) {
                        // Fallback
                        sitePackages = libDir.resolve("python3.10").resolve("site-packages");
                    }
                }
                
                // Set PYTHONPATH
                if (java.nio.file.Files.exists(sitePackages)) {
                    env.put("PYTHONPATH", sitePackages.toString());
                    System.out.println("PYTHONPATH set to: " + sitePackages);
                } else {
                    System.err.println("WARNING: site-packages not found at: " + sitePackages);
                }
                
                // Prevent Python from using user site-packages
                env.put("PYTHONNOUSERSITE", "1");
                env.put("PYTHONDONTWRITEBYTECODE", "1");
                
                // CRITICAL: Don't redirect error stream - read them separately
                pb.redirectErrorStream(false);
                
                Process process = pb.start();
                
                StringBuilder stdout = new StringBuilder();
                StringBuilder stderr = new StringBuilder();
                
                // Read stdout in separate thread
                Thread stdoutReader = new Thread(() -> {
                    try (BufferedReader reader = new BufferedReader(
                            new InputStreamReader(process.getInputStream()))) {
                        String line;
                        while ((line = reader.readLine()) != null) {
                            stdout.append(line).append("\n");
                            System.out.println("[PYTHON] " + line);
                        }
                    } catch (Exception e) {
                        System.err.println("Error reading stdout: " + e.getMessage());
                    }
                });
                
                // Read stderr in separate thread
                Thread stderrReader = new Thread(() -> {
                    try (BufferedReader reader = new BufferedReader(
                            new InputStreamReader(process.getErrorStream()))) {
                        String line;
                        while ((line = reader.readLine()) != null) {
                            stderr.append(line).append("\n");
                            System.err.println("[PYTHON ERROR] " + line);
                        }
                    } catch (Exception e) {
                        System.err.println("Error reading stderr: " + e.getMessage());
                    }
                });
                
                stdoutReader.start();
                stderrReader.start();
                
                boolean completed = process.waitFor(TIMEOUT_SECONDS, TimeUnit.SECONDS);
                
                // Wait for readers to finish
                stdoutReader.join(5000);
                stderrReader.join(5000);
                
                if (!completed) {
                    process.destroyForcibly();
                    return new ExecutionResult(false, "", "Execution timeout after " + TIMEOUT_SECONDS + " seconds");
                }
                
                int exitCode = process.exitValue();
                String stdoutStr = stdout.toString();
                String stderrStr = stderr.toString();
                
                System.out.println("=== Python Process Completed ===");
                System.out.println("Exit code: " + exitCode);
                System.out.println("Stdout length: " + stdoutStr.length());
                System.out.println("Stderr length: " + stderrStr.length());
                
                if (exitCode == 0) {
                    // Success - return stdout
                    if (stdoutStr.trim().isEmpty()) {
                        return new ExecutionResult(false, "", 
                            "Python process succeeded but produced no output. Check logs for details.\n" + 
                            "Stderr: " + stderrStr);
                    }
                    return new ExecutionResult(true, stdoutStr, "");
                } else {
                    // Error - combine stdout and stderr for debugging
                    String errorMessage = "Python process failed with exit code: " + exitCode + "\n" +
                                        "Stdout: " + stdoutStr + "\n" +
                                        "Stderr: " + stderrStr;
                    System.err.println(errorMessage);
                    return new ExecutionResult(false, stdoutStr, errorMessage);
                }
                
            } catch (Exception e) {
                e.printStackTrace();
                return new ExecutionResult(false, "", "Exception: " + e.getMessage());
            }
        });
    }
    
    public static class ExecutionResult {
        private final boolean success;
        private final String output;
        private final String error;
        
        public ExecutionResult(boolean success, String output, String error) {
            this.success = success;
            this.output = output;
            this.error = error;
        }
        
        public boolean isSuccess() {
            return success;
        }
        
        public String getOutput() {
            return output;
        }
        
        public String getError() {
            return error;
        }
    }
}