package opencraft.utils;

import java.io.File;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.util.ArrayList;
import java.util.List;

public final class JavaRuntimeResolver {
    private JavaRuntimeResolver() {
    }

    public static String resolveJava25Executable(ConfigurationManager configManager) {
        Path fromConfig = resolveFromConfig(configManager);
        if (fromConfig != null) {
            return fromConfig.toString();
        }

        Path fromEnv = resolveFromEnvironment();
        if (fromEnv != null) {
            return fromEnv.toString();
        }

        Path fromCurrent = resolveFromCurrentRuntimeIf21();
        if (fromCurrent != null) {
            return fromCurrent.toString();
        }

        Path fromCommon = resolveFromCommonLocations();
        if (fromCommon != null) {
            return fromCommon.toString();
        }

        return null;
    }

    private static Path resolveFromConfig(ConfigurationManager configManager) {
        if (configManager == null) {
            return null;
        }
        String configuredPath = configManager.getJava25Path();
        Path java25 = resolveJavaExecutablePath(configuredPath);
        if (java25 != null) {
            return java25;
        }

        String java21Path = configManager.getJava21Path();
        return resolveJavaExecutablePath(java21Path);
    }

    private static Path resolveFromEnvironment() {
        String[] envKeys = new String[] {
            "JAVA_25_HOME",
            "JAVA25_HOME",
            "JDK_25",
            "JDK25_HOME",
            "JAVA_21_HOME",
            "JAVA21_HOME",
            "JDK_21",
            "JDK21_HOME",
            "JAVA_HOME"
        };

        for (String key : envKeys) {
            String value = System.getenv(key);
            Path resolved = resolveJavaExecutablePath(value);
            if (resolved != null) {
                return resolved;
            }
        }

        return null;
    }

    private static Path resolveFromCurrentRuntimeIf21() {
        String specVersion = System.getProperty("java.specification.version");
        if (specVersion != null && (specVersion.startsWith("25") || specVersion.startsWith("21"))) {
            String javaHome = System.getProperty("java.home");
            return resolveJavaExecutablePath(javaHome);
        }
        return null;
    }

    private static Path resolveFromCommonLocations() {
        List<Path> candidates = new ArrayList<>();
        boolean isWindows = isWindows();

        if (isWindows) {
            candidates.add(Paths.get("C:\\Program Files\\Java\\jdk-25\\bin\\java.exe"));
            candidates.add(Paths.get("C:\\Program Files\\Java\\jre-25\\bin\\java.exe"));
            candidates.add(Paths.get("C:\\Program Files\\Eclipse Adoptium\\jdk-25\\bin\\java.exe"));
            candidates.add(Paths.get("C:\\Program Files\\Microsoft\\jdk-25\\bin\\java.exe"));
            candidates.add(Paths.get("C:\\Program Files\\Amazon Corretto\\jdk25\\bin\\java.exe"));
            candidates.add(Paths.get("C:\\Program Files\\Java\\jdk-21\\bin\\java.exe"));
            candidates.add(Paths.get("C:\\Program Files\\Java\\jre-21\\bin\\java.exe"));
            candidates.add(Paths.get("C:\\Program Files\\Eclipse Adoptium\\jdk-21\\bin\\java.exe"));
            candidates.add(Paths.get("C:\\Program Files\\Microsoft\\jdk-21\\bin\\java.exe"));
            candidates.add(Paths.get("C:\\Program Files\\Amazon Corretto\\jdk21\\bin\\java.exe"));
        } else {
            candidates.add(Paths.get("/usr/lib/jvm/java-25/bin/java"));
            candidates.add(Paths.get("/usr/lib/jvm/jdk-25/bin/java"));
            candidates.add(Paths.get("/Library/Java/JavaVirtualMachines/jdk-25.jdk/Contents/Home/bin/java"));
            candidates.add(Paths.get("/usr/lib/jvm/java-21/bin/java"));
            candidates.add(Paths.get("/usr/lib/jvm/jdk-21/bin/java"));
            candidates.add(Paths.get("/Library/Java/JavaVirtualMachines/jdk-21.jdk/Contents/Home/bin/java"));
        }

        for (Path candidate : candidates) {
            if (Files.exists(candidate)) {
                return candidate;
            }
        }

        return null;
    }

    private static Path resolveJavaExecutablePath(String basePath) {
        if (basePath == null || basePath.isBlank()) {
            return null;
        }

        Path path = Paths.get(basePath);
        if (Files.exists(path) && Files.isRegularFile(path) && isJavaExecutableName(path.getFileName().toString())) {
            return path;
        }

        String javaExecutable = isWindows() ? "java.exe" : "java";
        Path candidate = path.resolve("bin").resolve(javaExecutable);
        if (Files.exists(candidate) && Files.isRegularFile(candidate)) {
            return candidate;
        }

        return null;
    }

    private static boolean isJavaExecutableName(String fileName) {
        if (fileName == null) {
            return false;
        }
        String normalized = fileName.toLowerCase();
        return normalized.equals("java") || normalized.equals("java.exe");
    }

    private static boolean isWindows() {
        String osName = System.getProperty("os.name");
        return osName != null && osName.toLowerCase().contains("win");
    }
}
