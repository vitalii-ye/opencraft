package opencraft.utils;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Properties;

public class ConfigurationManager {
    private static final String CONFIG_FILE = "launcher_options.txt";
    private static final String KEY_USERNAME = "username";
    private static final String KEY_LAST_VERSION = "lastVersion";
    private static final String KEY_JAVA_21_PATH = "java21Path";
    private static final String KEY_JAVA_25_PATH = "java25Path";
    
    private final Properties properties;
    private final Path configPath;

    public ConfigurationManager() {
        this.properties = new Properties();
        this.configPath = MinecraftPathResolver.getMinecraftDirectory().resolve(CONFIG_FILE);
        load();
    }

    private void load() {
        if (Files.exists(configPath)) {
            try (var reader = Files.newBufferedReader(configPath)) {
                properties.load(reader);
            } catch (IOException e) {
                System.err.println("Failed to load configuration: " + e.getMessage());
            }
        }
    }

    public void save() {
        try (var writer = Files.newBufferedWriter(configPath)) {
            properties.store(writer, "OpenCraft Launcher Options");
        } catch (IOException e) {
            System.err.println("Failed to save configuration: " + e.getMessage());
        }
    }

    public String getUsername() {
        return properties.getProperty(KEY_USERNAME, "OpenCitizen");
    }

    public void setUsername(String username) {
        properties.setProperty(KEY_USERNAME, username);
    }

    public String getLastUsedVersion() {
        return properties.getProperty(KEY_LAST_VERSION);
    }

    public void setLastUsedVersion(String version) {
        properties.setProperty(KEY_LAST_VERSION, version);
    }

    public String getJava21Path() {
        return properties.getProperty(KEY_JAVA_21_PATH);
    }

    public void setJava21Path(String javaPath) {
        if (javaPath == null) {
            properties.remove(KEY_JAVA_21_PATH);
        } else {
            properties.setProperty(KEY_JAVA_21_PATH, javaPath);
        }
    }

    public String getJava25Path() {
        return properties.getProperty(KEY_JAVA_25_PATH);
    }

    public void setJava25Path(String javaPath) {
        if (javaPath == null) {
            properties.remove(KEY_JAVA_25_PATH);
        } else {
            properties.setProperty(KEY_JAVA_25_PATH, javaPath);
        }
    }
}
