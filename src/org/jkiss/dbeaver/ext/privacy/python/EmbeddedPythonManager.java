package org.jkiss.dbeaver.ext.privacy.python;

import org.jkiss.dbeaver.ext.privacy.PrivacyPlugin;
import org.apache.commons.compress.archivers.tar.*;
import org.apache.commons.compress.compressors.gzip.*;

import java.io.*;
import java.nio.file.*;
import java.util.*;
import java.util.zip.ZipEntry;
import java.util.zip.ZipInputStream;

/**
 * Manages embedded Python environments bundled within the plugin
 * UPDATED: Handles both ZIP (Windows) and TAR.GZ (Linux/macOS)
 * FIX: Proper symlink handling in TAR.GZ extraction
 */
public class EmbeddedPythonManager {
    
    private final Map<String, PythonEnv> environments = new HashMap<>();
    private Path runtimeDir;
    private final String platform;
    private volatile boolean initialized = false;
    
    public EmbeddedPythonManager() {
        try {
            this.runtimeDir = PrivacyPlugin.getDefault()
                .getStateLocation()
                .toFile()
                .toPath()
                .resolve("python-runtime");
        } catch (Exception e) {
            this.runtimeDir = Paths.get(System.getProperty("java.io.tmpdir"), "dbeaver-privacy-python");
        }
        
        this.platform = detectPlatform();
        System.out.println("Detected platform: " + platform);
    }
    
    private String detectPlatform() {
        String os = System.getProperty("os.name").toLowerCase();
        if (os.contains("win")) return "windows";
        else if (os.contains("mac")) return "macos";
        else return "linux";
    }
    
    public void initializeAsync() {
        new Thread(() -> {
            try {
                Files.createDirectories(runtimeDir);
                
                String qrlewArchive = getArchiveName("qrlew");
                String dopsqlArchive = getArchiveName("dopsql");
                
                PythonEnv qrlewEnv = extractEnvironment("qrlew", qrlewArchive);
                if (qrlewEnv != null) {
                    environments.put("qrlew", qrlewEnv);
                    System.out.println("✓ Qrlew environment ready:");
                    System.out.println("  Python: " + qrlewEnv.getPythonExecutable());
                    System.out.println("  Site-packages: " + qrlewEnv.getSitePackagesPath());
                }
                
                PythonEnv dopsqlEnv = extractEnvironment("dopsql", dopsqlArchive);
                if (dopsqlEnv != null) {
                    environments.put("dopsql", dopsqlEnv);
                    System.out.println("✓ DOP-SQL environment ready:");
                    System.out.println("  Python: " + dopsqlEnv.getPythonExecutable());
                    System.out.println("  Site-packages: " + dopsqlEnv.getSitePackagesPath());
                }
                
                initialized = true;
                System.out.println("✓ Embedded Python environments initialized successfully");
                
            } catch (Exception e) {
                System.err.println("✗ Failed to initialize Python environments: " + e.getMessage());
                e.printStackTrace();
            }
        }, "Python-Init").start();
    }
    
    private String getArchiveName(String tool) {
        if (platform.equals("windows")) {
            return tool + "-python-windows.zip";
        } else {
            return tool + "-python-" + platform + ".tar.gz";
        }
    }
    
    private PythonEnv extractEnvironment(String name, String archiveResource) {
        try {
            Path envDir = runtimeDir.resolve(name);
            Path marker = envDir.resolve(".extracted");
            
            if (Files.exists(marker)) {
                System.out.println(name + " environment already extracted");
                return new PythonEnv(name, envDir);
            }
            
            if (Files.exists(envDir)) {
                System.out.println("Cleaning up incomplete extraction: " + envDir);
                deleteDirectory(envDir);
            }
            
            System.out.println("Extracting " + name + " environment from " + archiveResource + "...");
            
            InputStream archiveStream;
            try {
                archiveStream = PrivacyPlugin.getDefault().getBundle()
                    .getResource("resources/python/" + archiveResource)
                    .openStream();
            } catch (Exception e) {
                System.err.println("Platform-specific bundle not found: " + archiveResource);
                return null;
            }
            
            if (archiveResource.endsWith(".zip")) {
                extractZip(archiveStream, envDir);
            } else if (archiveResource.endsWith(".tar.gz")) {
                extractTarGz(archiveStream, envDir);
            } else {
                throw new IOException("Unsupported archive format: " + archiveResource);
            }
            
            Files.createFile(marker);
            
            System.out.println(name + " environment extracted successfully");
            return new PythonEnv(name, envDir);
            
        } catch (Exception e) {
            System.err.println("Failed to extract " + name + " environment: " + e.getMessage());
            e.printStackTrace();
            return null;
        }
    }
    
    /**
     * Extract ZIP archive (Windows)
     */
    private void extractZip(InputStream zipStream, Path targetDir) throws IOException {
        Files.createDirectories(targetDir);
        
        List<ZipEntryData> entries = new ArrayList<>();
        byte[] buffer = new byte[8192];
        
        try (ZipInputStream zis = new ZipInputStream(zipStream)) {
            ZipEntry entry;
            while ((entry = zis.getNextEntry()) != null) {
                String name = entry.getName();
                
                if (name.contains("__MACOSX") || name.endsWith(".DS_Store")) {
                    zis.closeEntry();
                    continue;
                }
                
                byte[] content = null;
                if (!entry.isDirectory()) {
                    ByteArrayOutputStream baos = new ByteArrayOutputStream();
                    int len;
                    while ((len = zis.read(buffer)) > 0) {
                        baos.write(buffer, 0, len);
                    }
                    content = baos.toByteArray();
                }
                
                entries.add(new ZipEntryData(name, entry.isDirectory(), content, 0, null));
                zis.closeEntry();
            }
        }
        
        System.out.println("Read " + entries.size() + " entries from ZIP");
        writeEntries(entries, targetDir, "windows");
    }
    
    /**
     * Extract TAR.GZ archive (Linux/macOS)
     * FIX: Properly handles symlinks via TarArchiveEntry.isSymbolicLink()
     */
    private void extractTarGz(InputStream tarGzStream, Path targetDir) throws IOException {
        Files.createDirectories(targetDir);
        
        List<ZipEntryData> entries = new ArrayList<>();
        byte[] buffer = new byte[8192];
        
        try (GzipCompressorInputStream gzis = new GzipCompressorInputStream(tarGzStream);
             TarArchiveInputStream tis = new TarArchiveInputStream(gzis)) {
            
            TarArchiveEntry entry;
            while ((entry = tis.getNextTarEntry()) != null) {
                String name = entry.getName();
                
                if (name.contains("__MACOSX") || name.endsWith(".DS_Store")) {
                    continue;
                }
                
                if (entry.isSymbolicLink()) {
                    // *** FIX: capture symlink target instead of reading empty content ***
                    String linkTarget = entry.getLinkName();
                    entries.add(new ZipEntryData(name, false, null, entry.getMode(), linkTarget));
                    continue;
                }
                
                byte[] content = null;
                if (!entry.isDirectory()) {
                    ByteArrayOutputStream baos = new ByteArrayOutputStream();
                    int len;
                    while ((len = tis.read(buffer)) > 0) {
                        baos.write(buffer, 0, len);
                    }
                    content = baos.toByteArray();
                }
                
                int mode = entry.getMode();
                entries.add(new ZipEntryData(name, entry.isDirectory(), content, mode, null));
            }
        }
        
        System.out.println("Read " + entries.size() + " entries from TAR.GZ");
        writeEntries(entries, targetDir, platform);
    }
    
    /**
     * Write extracted entries to disk
     * FIX: Handles symlinks properly on Linux/macOS
     */
    private void writeEntries(List<ZipEntryData> entries, Path targetDir, String os) throws IOException {
        // Pass 1: Create directories
        for (ZipEntryData entryData : entries) {
            if (entryData.isDirectory) {
                Path targetPath = targetDir.resolve(entryData.name);
                createDirectorySafe(targetPath);
            }
        }
        
        // Pass 2: Write regular files
        for (ZipEntryData entryData : entries) {
            if (!entryData.isDirectory && entryData.content != null && entryData.symlinkTarget == null) {
                Path targetPath = targetDir.resolve(entryData.name);
                
                if (targetPath.getParent() != null) {
                    createDirectorySafe(targetPath.getParent());
                }
                
                if (Files.isDirectory(targetPath)) {
                    continue;
                }
                
                try {
                    Files.write(targetPath, entryData.content, 
                        StandardOpenOption.CREATE, 
                        StandardOpenOption.TRUNCATE_EXISTING);
                    
                    // Set executable permissions on Unix
                    if (!os.equals("windows")) {
                        if (entryData.mode != 0) {
                            boolean executable = (entryData.mode & 0100) != 0;
                            if (executable) {
                                targetPath.toFile().setExecutable(true, false);
                            }
                        } else {
                            if (entryData.name.contains("bin/python") || 
                                entryData.name.endsWith(".so") ||
                                entryData.name.endsWith(".dylib")) {
                                targetPath.toFile().setExecutable(true, false);
                            }
                        }
                    }
                } catch (Exception e) {
                    System.err.println("Failed to write file: " + entryData.name + " - " + e.getMessage());
                }
            }
        }
        
        // Pass 3: Create symlinks (Linux/macOS only)
        if (!os.equals("windows")) {
            for (ZipEntryData entryData : entries) {
                if (entryData.symlinkTarget != null) {
                    Path linkPath = targetDir.resolve(entryData.name);
                    
                    if (linkPath.getParent() != null) {
                        createDirectorySafe(linkPath.getParent());
                    }
                    
                    // Delete existing file/link at this path
                    try {
                        Files.deleteIfExists(linkPath);
                    } catch (Exception ignored) {}
                    
                    // Resolve symlink target
                    // Target can be relative (e.g. "python3.12") or absolute
                    Path targetPath;
                    if (Paths.get(entryData.symlinkTarget).isAbsolute()) {
                        targetPath = Paths.get(entryData.symlinkTarget);
                    } else {
                        // Relative to the directory containing the link
                        targetPath = Paths.get(entryData.symlinkTarget);
                    }
                    
                    try {
                        Files.createSymbolicLink(linkPath, targetPath);
                        System.out.println("Created symlink: " + entryData.name + " -> " + entryData.symlinkTarget);
                    } catch (Exception e) {
                        // Fallback: copy the target file if symlink creation fails
                        System.err.println("Symlink creation failed for " + entryData.name + 
                                         ", trying file copy fallback: " + e.getMessage());
                        
                        Path resolvedTarget = linkPath.getParent().resolve(entryData.symlinkTarget).normalize();
                        if (Files.exists(resolvedTarget) && !Files.isDirectory(resolvedTarget)) {
                            try {
                                Files.copy(resolvedTarget, linkPath, StandardCopyOption.REPLACE_EXISTING);
                                linkPath.toFile().setExecutable(true, false);
                                System.out.println("Fallback copy: " + entryData.name + " <- " + resolvedTarget);
                            } catch (Exception ex) {
                                System.err.println("Fallback copy also failed for: " + entryData.name);
                            }
                        }
                    }
                }
            }
        }
    }
    
    private void createDirectorySafe(Path dir) {
        if (Files.exists(dir)) return;
        try {
            Files.createDirectories(dir);
        } catch (Exception e) {
            // Ignore
        }
    }
    
    private void deleteDirectory(Path directory) throws IOException {
        if (Files.exists(directory)) {
            Files.walk(directory)
                .sorted((a, b) -> b.compareTo(a))
                .forEach(path -> {
                    try { Files.delete(path); } catch (IOException e) {}
                });
        }
    }
    
    public PythonEnv getEnvironment(String tool) {
        return environments.get(tool.toLowerCase());
    }
    
    public boolean isInitialized() {
        return initialized;
    }
    
    public String getPlatform() {
        return platform;
    }
    
    public void cleanup() {}
    
    private static class ZipEntryData {
        final String name;
        final boolean isDirectory;
        final byte[] content;
        final int mode;
        final String symlinkTarget; // null if not a symlink
        
        ZipEntryData(String name, boolean isDirectory, byte[] content, int mode, String symlinkTarget) {
            this.name = name;
            this.isDirectory = isDirectory;
            this.content = content;
            this.mode = mode;
            this.symlinkTarget = symlinkTarget;
        }
    }
    
    public static class PythonEnv {
        private final String name;
        private final Path envPath;
        private final String pythonExecutable;
        private final Path sitePackagesPath;
        
        public PythonEnv(String name, Path envPath) {
            this.name = name;
            this.envPath = envPath;
            this.pythonExecutable = findPythonExecutable(envPath);
            this.sitePackagesPath = findSitePackages(envPath, name);
        }
        
        private String findPythonExecutable(Path envPath) {
            String os = System.getProperty("os.name").toLowerCase();
            
            String[] paths = os.contains("win") 
                ? new String[]{"python.exe", "python3.exe", "Scripts/python.exe", "Scripts/python3.exe"}
                : new String[]{"bin/python3", "bin/python", "python/bin/python3", "python/bin/python"};
            
            for (String path : paths) {
                Path exe = envPath.resolve(path);
                if (Files.exists(exe) && exe.toFile().length() > 0) {
                    System.out.println("Found Python executable: " + exe);
                    return exe.toString();
                }
            }
            
            // Fallback: search for versioned python3.X binary
            if (!os.contains("win")) {
                for (String binDir : new String[]{"bin", "python/bin"}) {
                    Path binPath = envPath.resolve(binDir);
                    if (Files.exists(binPath)) {
                        try {
                            Path versioned = Files.list(binPath)
                                .filter(p -> p.getFileName().toString().matches("python3\\.\\d+") 
                                          && p.toFile().length() > 0
                                          && p.toFile().canExecute())
                                .findFirst()
                                .orElse(null);
                            if (versioned != null) {
                                System.out.println("Found versioned Python executable: " + versioned);
                                return versioned.toString();
                            }
                        } catch (IOException ignored) {}
                    }
                }
            }
            
            System.err.println("Warning: Python executable not found in " + envPath);
            return null;
        }
        
        private Path findSitePackages(Path envPath, String toolName) {
            String os = System.getProperty("os.name").toLowerCase();
            
            if (os.contains("win")) {
                return envPath.resolve("Lib").resolve("site-packages");
            } else {
                Path pythonSubdir = envPath.resolve("python");
                Path searchRoot = Files.exists(pythonSubdir) ? pythonSubdir : envPath;
                
                Path libDir = searchRoot.resolve("lib");
                
                if (Files.exists(libDir)) {
                    try {
                        Path pythonDir = Files.list(libDir)
                            .filter(p -> p.getFileName().toString().matches("python3\\.\\d+"))
                            .findFirst()
                            .orElse(null);
                        
                        if (pythonDir != null) {
                            Path sp = pythonDir.resolve("site-packages");
                            System.out.println("Found site-packages: " + sp);
                            return sp;
                        }
                    } catch (IOException e) {
                        System.err.println("Error searching for site-packages: " + e.getMessage());
                    }
                }
                
                String pythonVersion = toolName.equals("qrlew") ? "python3.12" : "python3.10";
                return searchRoot.resolve("lib").resolve(pythonVersion).resolve("site-packages");
            }
        }
        
        public String getPythonExecutable() {
            return pythonExecutable;
        }
        
        public Path getEnvPath() {
            return envPath;
        }
        
        public Path getSitePackagesPath() {
            return sitePackagesPath;
        }
    }
}