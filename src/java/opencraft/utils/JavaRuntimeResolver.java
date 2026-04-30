package opencraft.utils;

import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;

public final class JavaRuntimeResolver {
    public static String resolveJava25Executable(ConfigurationManager configManager) {
        String javaHome = System.getProperty("java.home");
        if (javaHome == null || javaHome.isBlank()) {
            return null;
        }

        String javaExecutable = isWindows() ? "java.exe" : "java";
        Path javaPath = Paths.get(javaHome, "bin", javaExecutable);

        if (Files.exists(javaPath) && Files.isRegularFile(javaPath)) {
            return javaPath.toString();
        }

        return null;
    }


    private static boolean isWindows() {
        String osName = System.getProperty("os.name");
        return osName != null && osName.toLowerCase().contains("win");
    }
}
