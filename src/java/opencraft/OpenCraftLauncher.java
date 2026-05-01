package opencraft;

import opencraft.execution.LauncherCommandBuilder;
import opencraft.execution.ProcessManager;
import opencraft.execution.FabricLauncher;
import opencraft.mods.ModManager;
import opencraft.network.FabricDownloader;
import opencraft.network.FabricVersionManager;
import opencraft.network.MinecraftDownloader;
import opencraft.network.MinecraftVersionManager;
import opencraft.network.MinecraftVersionManager.MinecraftVersion;
import opencraft.network.VersionCacheManager;
import opencraft.ui.RoundedButton;
import opencraft.ui.VersionComboBoxRenderer;
import opencraft.utils.ConfigurationManager;
import opencraft.utils.JavaRuntimeResolver;
import opencraft.utils.MinecraftPathResolver;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import javax.swing.*;
import java.awt.*;
import java.awt.event.ActionEvent;
import java.awt.event.ActionListener;
import java.io.File;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.nio.file.StandardCopyOption;
import java.util.List;

public class OpenCraftLauncher extends JFrame {
  private static final long serialVersionUID = 1L;
  private static final Logger LOGGER = LoggerFactory.getLogger(OpenCraftLauncher.class);
  private JTextField usernameField;
  private final JComboBox<MinecraftVersion> versionComboBox;
  private JButton playButton;
  private JButton downloadButton;
  private JButton screenshotsButton;
  private JButton modsButton;
  private JCheckBox showSnapshotsCheckBox;
  
  private final transient ConfigurationManager configManager;
  private final transient ProcessManager processManager;
  private final transient VersionCacheManager versionCacheManager;
  private String lastUsedVersion; // Loaded from config to restore selection
  
  // Cache for Fabric loader version
  private transient String latestFabricLoaderVersion = null;
  private transient java.util.Set<String> supportedFabricGameVersions = null;


  /**
   * Opens the Minecraft directory in the system's default file explorer
   */
  private void openScreenshotsDirectory() {
    try {
      Path screenshotsDir = MinecraftPathResolver.getScreenshotsDirectory();
      File dirFile = screenshotsDir.toFile();

      // Create directory if it doesn't exist
      if (!dirFile.exists()) {
        dirFile.mkdirs();
      }
      
      Desktop.getDesktop().open(dirFile);
    } catch (IOException e) {
      SwingUtilities.invokeLater(() -> {
        JOptionPane.showMessageDialog(OpenCraftLauncher.this,
            "Error opening directory: " + e.getMessage(),
            "Error",
            JOptionPane.ERROR_MESSAGE);
      });
      LOGGER.error("Error opening screenshots directory", e);
    }
  }

  @SuppressWarnings("this-escape")
  public OpenCraftLauncher() {
    this.versionComboBox = new JComboBox<>();
    this.playButton = new RoundedButton("Play");
    this.configManager = new ConfigurationManager();
    this.processManager = new ProcessManager();
    this.versionCacheManager = new VersionCacheManager();

    // Load last used version early so it can be used when populating combo box
    this.lastUsedVersion = configManager.getLastUsedVersion();

    initializeGUI();
    loadVersions(); // Load versions first (from cache or fetch)
    loadConfiguration(); // Load username (version is restored in populateVersionComboBox)
  }
  
  /**
   * Loads Minecraft versions from cache or fetches them from the server.
   * Uses hybrid caching approach with TTL and ETag validation.
   */
  private void loadVersions() {
    // Try to load from cache first
    List<MinecraftVersionManager.MinecraftVersion> cachedVersions = versionCacheManager.getCachedVersions();

    if (cachedVersions != null && !cachedVersions.isEmpty()) {
      // Cache is valid (within TTL), use it immediately
      // LOGGER.info("Loading versions from cache ({} versions)", cachedVersions.size());
      populateVersionComboBox(cachedVersions);

      // If snapshots are enabled but cache lacks them, force a full refresh.
      if (configManager.isShowSnapshots() && !hasSnapshots(cachedVersions)) {
        versionCacheManager.clearCache();
        fetchVersionsInBackground();
      }

      // Don't fetch in background if cache is fresh
      return;
    }

    // Cache is expired or doesn't exist, check if we need ETag validation
    if (versionCacheManager.needsValidation()) {
      // Cache exists but TTL expired, try to use old cache while validating
      try {
        List<MinecraftVersionManager.MinecraftVersion> oldCachedVersions = versionCacheManager.getCachedVersions();
        if (oldCachedVersions == null) {
          // Try to read from cache file directly
          oldCachedVersions = readCacheDirectly();
        }

        if (oldCachedVersions != null && !oldCachedVersions.isEmpty()) {
          // LOGGER.info("Loading expired cache while validating ({} versions)", oldCachedVersions.size());
          populateVersionComboBox(oldCachedVersions);
        }
      } catch (Exception e) {
        LOGGER.warn("Error loading expired cache", e);
      }
    }

    // Fetch versions in background
    fetchVersionsInBackground();
  }

  /**
   * Reads cache directly even if expired (for initial UI load)
   */
  private List<MinecraftVersionManager.MinecraftVersion> readCacheDirectly() {
    try {
      Path cacheFile = MinecraftPathResolver.getMinecraftDirectory().resolve("version_cache.json");
      if (!Files.exists(cacheFile)) {
        return null;
      }

      com.fasterxml.jackson.databind.ObjectMapper mapper = new com.fasterxml.jackson.databind.ObjectMapper();
      com.fasterxml.jackson.databind.JsonNode root = mapper.readTree(cacheFile.toFile());

      List<MinecraftVersionManager.MinecraftVersion> versions = new java.util.ArrayList<>();
      if (root.isArray()) {
        for (com.fasterxml.jackson.databind.JsonNode versionNode : root) {
          String id = versionNode.get("id").asText();
          String type = versionNode.get("type").asText();
          String url = versionNode.get("url").asText();
          String releaseTime = versionNode.get("releaseTime").asText();
          versions.add(new MinecraftVersionManager.MinecraftVersion(id, type, url, releaseTime));
        }
      }

      return versions;
    } catch (Exception e) {
      LOGGER.warn("Error reading cache directly", e);
      return null;
    }
  }

  /**
   * Fetches versions in background and updates UI when done
   */
  private void fetchVersionsInBackground() {
    SwingWorker<List<MinecraftVersionManager.MinecraftVersion>, Void> worker =
        new SwingWorker<List<MinecraftVersionManager.MinecraftVersion>, Void>() {
      @Override
      protected List<MinecraftVersionManager.MinecraftVersion> doInBackground() throws Exception {
        try {
          String storedETag = versionCacheManager.getStoredETag();

          // Fetch with ETag validation
          MinecraftVersionManager.VersionResponse response =
              MinecraftVersionManager.fetchAvailableVersionsWithETag(storedETag);

          if (response.isNotModified()) {
            // Data hasn't changed, update cache timestamp and return cached versions
            LOGGER.info("Versions not modified (304), using cache");
            List<MinecraftVersionManager.MinecraftVersion> cached = readCacheDirectly();
            if (cached != null) {
              // Update cache timestamp
              versionCacheManager.saveToCache(cached, storedETag);
            }
            return cached;
          }

          List<MinecraftVersionManager.MinecraftVersion> allVersions = response.getVersions();

          // Save to cache
          versionCacheManager.saveToCache(allVersions, response.getEtag());

          LOGGER.info("Fetched {} versions from server", allVersions.size());
          return allVersions;

        } catch (IOException | InterruptedException e) {
          LOGGER.error("Error fetching versions", e);

          // Try to use cache as fallback
          List<MinecraftVersionManager.MinecraftVersion> cached = readCacheDirectly();
          if (cached != null && !cached.isEmpty()) {
            LOGGER.info("Using cached versions as fallback");
            return cached;
          }

          throw e;
        }
      }

      @Override
      protected void done() {
        try {
          List<MinecraftVersionManager.MinecraftVersion> versions = get();
          if (versions != null && !versions.isEmpty()) {
            populateVersionComboBox(versions);
            // LOGGER.info("Version list updated in UI");
          }
        } catch (Exception e) {
          LOGGER.error("Failed to update versions", e);

          // Show error message to user
          SwingUtilities.invokeLater(() -> {
            JOptionPane.showMessageDialog(OpenCraftLauncher.this,
                "Failed to fetch Minecraft versions.\nPlease check your internet connection.\n\n" +
                "Error: " + e.getMessage(),
                "Version Fetch Error",
                JOptionPane.ERROR_MESSAGE);
          });
        }
      }
    };

    worker.execute();
  }

  /**
   * Populates the version combo box with both vanilla and Fabric versions.
   * For each vanilla version, adds a corresponding Fabric version if supported.
   */
  private void populateVersionComboBox(List<MinecraftVersionManager.MinecraftVersion> versions) {
    SwingUtilities.invokeLater(() -> {
      MinecraftVersion currentSelection = (MinecraftVersion) versionComboBox.getSelectedItem();
      String currentSelectionId = currentSelection != null ? currentSelection.getId() : null;

      versionComboBox.removeAllItems();

      // Fetch latest Fabric loader version if not cached
      if (latestFabricLoaderVersion == null) {
        try {
          FabricVersionManager.FabricLoaderVersion loader = FabricVersionManager.getLatestStableLoader();
          if (loader != null) {
            latestFabricLoaderVersion = loader.getVersion();
          }
        } catch (Exception e) {
          LOGGER.warn("Failed to fetch Fabric loader version", e);
        }
      }

      // Fetch Fabric-supported game versions if not cached
      if (supportedFabricGameVersions == null) {
        try {
          java.util.List<FabricVersionManager.FabricGameVersion> supportedVersions =
              FabricVersionManager.fetchSupportedGameVersions();
          java.util.Set<String> supportedSet = new java.util.HashSet<>();
          for (FabricVersionManager.FabricGameVersion v : supportedVersions) {
            supportedSet.add(v.getVersion());
          }
          supportedFabricGameVersions = supportedSet;
        } catch (Exception e) {
          LOGGER.warn("Failed to fetch Fabric supported game versions", e);
          supportedFabricGameVersions = null;
        }
      }

      // Add both vanilla and Fabric versions for each release
      boolean showSnapshots = configManager.isShowSnapshots();
      for (MinecraftVersionManager.MinecraftVersion version : versions) {
        if (!showSnapshots && !version.isRelease()) {
          continue;
        }

        // Add vanilla version
        versionComboBox.addItem(version);
        
        // Add Fabric version if loader is available and game version is supported
        boolean fabricSupported = supportedFabricGameVersions == null
            || supportedFabricGameVersions.contains(version.getBaseGameVersion());
        if (latestFabricLoaderVersion != null && fabricSupported) {
          MinecraftVersion fabricVersion = version.toFabricVersion(latestFabricLoaderVersion);
          versionComboBox.addItem(fabricVersion);
        }
      }

      // Prioritize: 1) lastUsedVersion from config, 2) current selection, 3) first item
      String targetVersionId = null;

      // First time loading - use lastUsedVersion from config
      if (lastUsedVersion != null && currentSelectionId == null) {
        targetVersionId = lastUsedVersion;
      }
      // Re-populating (e.g., after background refresh) - preserve current selection
      else if (currentSelectionId != null) {
        targetVersionId = currentSelectionId;
      }

      // Try to select the target version
      if (targetVersionId != null) {
        for (int i = 0; i < versionComboBox.getItemCount(); i++) {
          MinecraftVersion item = versionComboBox.getItemAt(i);
          if (item.getId().equals(targetVersionId)) {
            versionComboBox.setSelectedIndex(i);
            return; // Selection successful
          }
        }
        LOGGER.info("Version {} not found in available versions", targetVersionId);
      }

      // If no selection or selection not found, select first item
      if (versionComboBox.getSelectedIndex() == -1 && versionComboBox.getItemCount() > 0) {
        versionComboBox.setSelectedIndex(0);
      }
    });
  }

  private void loadConfiguration() {
    // Load username
    String username = configManager.getUsername();
    usernameField.setText(username);
    
    // Note: Version selection is handled in populateVersionComboBox()
    // using the lastUsedVersion field loaded in constructor
  }

  private void initializeGUI() {
    setTitle("OpenCraft Launcher");
    setDefaultCloseOperation(JFrame.EXIT_ON_CLOSE);
    setSize(370, 470);
    setResizable(false);

    // Create main panel
    JPanel mainPanel = new JPanel(new BorderLayout());
    mainPanel.setBackground(new Color(20, 20, 20));
    mainPanel.setBorder(BorderFactory.createEmptyBorder(20, 20, 20, 20));

    // Content Panel (Center)
    JPanel contentPanel = new JPanel(new GridBagLayout());
    contentPanel.setBackground(new Color(20, 20, 20));
    GridBagConstraints gbc = new GridBagConstraints();
    gbc.insets = new Insets(5, 5, 5, 5);
    gbc.fill = GridBagConstraints.HORIZONTAL;

    // Title
    JLabel titleLabel = new JLabel("OpenCraft Launcher", SwingConstants.CENTER);
    titleLabel.setForeground(Color.WHITE);
    titleLabel.setFont(new Font("Arial", Font.BOLD, 24));
    gbc.gridx = 0;
    gbc.gridy = 0;
    gbc.gridwidth = 2;
    gbc.insets = new Insets(0, 0, 30, 0);
    contentPanel.add(titleLabel, gbc);

    // Username row (Hidden in screenshot but likely needed, keeping it but maybe less prominent or just there)
    // The screenshot doesn't show username field, but I should probably keep it for functionality.
    // I'll keep it.
    gbc.gridy = 1;
    gbc.gridwidth = 1;
    gbc.insets = new Insets(5, 5, 5, 5);
    
    // Username field styling
    usernameField = new JTextField("OpenCitizen", 15);
    usernameField.setBackground(new Color(45, 45, 45));
    usernameField.setForeground(Color.WHITE);
    usernameField.setCaretColor(Color.WHITE);
    usernameField.setBorder(BorderFactory.createEmptyBorder(5, 5, 5, 5));
    
    // Version row
    // Version ComboBox styling
    versionComboBox.setBackground(new Color(45, 45, 45));
    versionComboBox.setForeground(Color.WHITE);
    versionComboBox.setOpaque(true);
    
    // Custom renderer to show checkmark for downloaded versions
    versionComboBox.setRenderer(new VersionComboBoxRenderer());
//    versionComboBox.setPrototypeDisplayValue(
//        new MinecraftVersionManager.MinecraftVersion("1.21 [Snapshot] [Fabric]", "release", "", ""));

    showSnapshotsCheckBox = new JCheckBox("Snapshots");
    showSnapshotsCheckBox.setBackground(new Color(20, 20, 20));
    showSnapshotsCheckBox.setForeground(Color.WHITE);
    showSnapshotsCheckBox.setFocusPainted(false);
    showSnapshotsCheckBox.setSelected(configManager.isShowSnapshots());
    showSnapshotsCheckBox.addActionListener(e -> {
      configManager.setShowSnapshots(showSnapshotsCheckBox.isSelected());
      configManager.save();

      List<MinecraftVersionManager.MinecraftVersion> currentVersions = readCacheDirectly();
      boolean wantsSnapshots = showSnapshotsCheckBox.isSelected();
      boolean cacheHasSnapshots = hasSnapshots(currentVersions);

      if (currentVersions != null && !currentVersions.isEmpty()) {
        if (wantsSnapshots && !cacheHasSnapshots) {
          // Cache likely contains only releases; force a full refresh without ETag.
          versionCacheManager.clearCache();
          fetchVersionsInBackground();
          return;
        }

        populateVersionComboBox(currentVersions);
        return;
      }

      // Cache missing or unreadable; fetch from server
      fetchVersionsInBackground();
    });

    JPanel formPanel = new JPanel(new GridLayout(2, 1, 0, 10));
    formPanel.setBackground(new Color(20, 20, 20));
    formPanel.add(usernameField);
    
    JPanel versionPanel = new JPanel(new BorderLayout());
    versionPanel.setBackground(new Color(20, 20, 20));
    
    versionPanel.add(versionComboBox, BorderLayout.CENTER);
    versionPanel.add(showSnapshotsCheckBox, BorderLayout.EAST);
    formPanel.add(versionPanel);

    gbc.gridx = 0;
    gbc.gridy = 1;
    gbc.gridwidth = 2;
    gbc.insets = new Insets(0, 0, 20, 0);
    contentPanel.add(formPanel, gbc);

    // Buttons
    playButton = new RoundedButton("Play");
    playButton.setBackground(new Color(76, 175, 80)); // Green
    playButton.setForeground(Color.WHITE);
    playButton.setFont(new Font("Arial", Font.BOLD, 20));
    playButton.setPreferredSize(new Dimension(200, 50));

    downloadButton = new RoundedButton("Download");
    downloadButton.setBackground(new Color(45, 45, 45)); // Dark Grey
    downloadButton.setForeground(Color.WHITE);
    downloadButton.setFont(new Font("Arial", Font.PLAIN, 14));
    downloadButton.setPreferredSize(new Dimension(150, 40));

    gbc.gridy = 2;
    gbc.insets = new Insets(10, 0, 10, 0);
    gbc.fill = GridBagConstraints.NONE; // Do not stretch buttons
    contentPanel.add(playButton, gbc);

    gbc.gridy = 3;
    gbc.insets = new Insets(0, 0, 0, 0);
    contentPanel.add(downloadButton, gbc);

    mainPanel.add(contentPanel, BorderLayout.CENTER);

    // Footer Panel (South)
    JPanel footerPanel = new JPanel(new BorderLayout());
    footerPanel.setBackground(new Color(20, 20, 20));
    footerPanel.setBorder(BorderFactory.createEmptyBorder(10, 0, 0, 0));

    screenshotsButton = new JButton("Screenshots");
    styleTextButton(screenshotsButton);
    
    modsButton = new JButton("Mods");
    styleTextButton(modsButton);

    footerPanel.add(screenshotsButton, BorderLayout.WEST);
    footerPanel.add(modsButton, BorderLayout.EAST);

    mainPanel.add(footerPanel, BorderLayout.SOUTH);

    add(mainPanel);

    // Add action listeners
    playButton.addActionListener(new PlayButtonListener());
    downloadButton.addActionListener(new DownloadButtonListener());
    screenshotsButton.addActionListener(new ScreenshotButtonListener());
    modsButton.addActionListener(e -> openUnifiedModsDialog());
    
    // Set initial focus
    SwingUtilities.invokeLater(() -> usernameField.requestFocus());
  }

  private void styleTextButton(JButton btn) {
    btn.setBorderPainted(false);
    btn.setFocusPainted(false);
    btn.setContentAreaFilled(false);
    btn.setForeground(Color.WHITE);
    btn.setFont(new Font("Arial", Font.PLAIN, 16));
    btn.setCursor(new Cursor(Cursor.HAND_CURSOR));
  }

  /**
   * Opens the unified mods and shaders management dialog.
   */
  private void openUnifiedModsDialog() {
    MinecraftVersion selectedVersion = (MinecraftVersion) versionComboBox.getSelectedItem();
    if (selectedVersion == null) {
      JOptionPane.showMessageDialog(this,
          "Please select a Minecraft version first.",
          "No Version Selected",
          JOptionPane.WARNING_MESSAGE);
      return;
    }
    
    if (!selectedVersion.isFabric()) {
      JOptionPane.showMessageDialog(this,
          "Mods and shaders are only supported for Fabric versions.\nPlease select a Fabric version (e.g., \"1.21 [Fabric]\").",
          "Fabric Required",
          JOptionPane.WARNING_MESSAGE);
      return;
    }
    
    // Open unified mods dialog
    opencraft.ui.UnifiedModsDialog dialog = new opencraft.ui.UnifiedModsDialog(this, selectedVersion);
    dialog.setVisible(true);
  }

  private class PlayButtonListener implements ActionListener {
    @Override
    public void actionPerformed(ActionEvent e) {
        String username = usernameField.getText().trim();
        // Disable play button to prevent multiple instances
        playButton.setEnabled(false);
        playButton.setText("Starting...");
        downloadButton.setEnabled(false);
      if (username.isEmpty()) {
        username = "OpenCitizen";
      }

      MinecraftVersion selectedVersion = (MinecraftVersion) versionComboBox.getSelectedItem();
      if (selectedVersion == null) {
          JOptionPane.showMessageDialog(OpenCraftLauncher.this,
              "Please select a Minecraft version first.",
              "No Version Selected",
              JOptionPane.WARNING_MESSAGE);
          return;
      }

      // Save username and version to options file if they have changed
        if (configManager.getUsername().equals(username) || !configManager.getLastUsedVersion().equals(selectedVersion.getId())) {
            configManager.setUsername(username);
            configManager.setLastUsedVersion(selectedVersion.getId());
            configManager.save();
        }

      final String finalUsername = username;
      final MinecraftVersion finalVersion = selectedVersion;



      // Run minecraft launcher in a separate thread
      SwingWorker<Void, String> worker = new SwingWorker<Void, String>() {
        @Override
        protected Void doInBackground() throws Exception {
          if (finalVersion.isFabric()) {
            launchFabricMinecraft(finalUsername, finalVersion);
          } else {
            launchMinecraft(finalUsername, finalVersion);
          }
          return null;
        }

        @Override
        protected void done() {
          // Only re-enable if process is not running
          if (!processManager.isRunning()) {
            playButton.setEnabled(true);
            playButton.setText("Play");
            downloadButton.setEnabled(true);
          } else {
              playButton.setEnabled(false);
            // Start a background thread to monitor the process
            monitorMinecraftProcess();
          }
        }
      };

      worker.execute();
    }
  }

  private class DownloadButtonListener implements ActionListener {
    @Override
    public void actionPerformed(ActionEvent e) {
      MinecraftVersion selectedVersion = (MinecraftVersion) versionComboBox.getSelectedItem();
      if (selectedVersion == null) {
        JOptionPane.showMessageDialog(OpenCraftLauncher.this,
            "Please select a Minecraft version first.",
            "No Version Selected",
            JOptionPane.WARNING_MESSAGE);
        return;
      }

      // Save selected version to options
      configManager.setLastUsedVersion(selectedVersion.getId());
      configManager.save();

      final MinecraftVersion finalVersion = selectedVersion;

      playButton.setEnabled(false);
      downloadButton.setEnabled(false);
      downloadButton.setText("Downloading...");
      
      // Run downloader in a separate thread
      SwingWorker<Void, String> worker = new SwingWorker<Void, String>() {
        @Override
        protected Void doInBackground() throws Exception {
          try {
            java.nio.file.Path baseDir = MinecraftPathResolver.getMinecraftDirectory();

            if (finalVersion.isFabric()) {
              // Download Fabric version
              publish("Downloading Fabric " + finalVersion.getBaseGameVersion() + "...");

              // First, ensure vanilla version is fully downloaded (including assets)
              publish("Checking vanilla " + finalVersion.getBaseGameVersion() + "...");
              java.nio.file.Path vanillaLibs = baseDir.resolve("libraries_" + finalVersion.getBaseGameVersion() + ".txt");
              
              if (!java.nio.file.Files.exists(vanillaLibs)) {
                // Download vanilla first
                publish("Downloading vanilla " + finalVersion.getBaseGameVersion() + "...");

                java.util.List<MinecraftVersionManager.MinecraftVersion> versions = 
                    MinecraftVersionManager.fetchAvailableVersions();

                MinecraftVersionManager.MinecraftVersion vanillaVersion = null;
                for (MinecraftVersionManager.MinecraftVersion v : versions) {
                  if (v.getId().equals(finalVersion.getBaseGameVersion())) {
                    vanillaVersion = v;
                    break;
                  }
                }

                if (vanillaVersion != null) {
                  MinecraftDownloader.downloadMinecraft(vanillaVersion, baseDir, this::publish);
                }
              }

              // Now download Fabric
              publish("Downloading Fabric loader...");
              FabricDownloader.downloadFabric(
                  finalVersion.getBaseGameVersion(), 
                  finalVersion.getFabricLoaderVersion(), 
                  this::publish
              );
              
              publish("Fabric download complete!");
            } else {
              // Download vanilla version
              publish("Starting Minecraft " + finalVersion.getId() + " download...");

              // Find the specific version in the Minecraft version manifest
              java.util.List<MinecraftVersionManager.MinecraftVersion> versions = 
                  MinecraftVersionManager.fetchAvailableVersions();

              MinecraftVersionManager.MinecraftVersion targetVersion = null;
              for (MinecraftVersionManager.MinecraftVersion version : versions) {
                if (version.getId().equals(finalVersion.getId())) {
                  targetVersion = version;
                  break;
                }
              }

              if (targetVersion == null) {
                throw new RuntimeException("Version " + finalVersion.getId() + 
                    " not found in Minecraft version manifest");
              }

              publish("Found version " + finalVersion.getId() + " in manifest, downloading...");
              MinecraftDownloader.downloadMinecraft(targetVersion, baseDir, this::publish);
              publish("Download completed successfully!");
            }

          } catch (Exception ex) {
            publish("Error during download: " + ex.getMessage());
            LOGGER.error("Error during download", ex);
          }
          return null;
        }

        @Override
        protected void process(java.util.List<String> chunks) {
          for (String message : chunks) {
            downloadButton.setText(message.length() > 20 ? message.substring(0, 17) + "..." : message);
            LOGGER.info("Download: {}", message);
          }
        }

        @Override
        protected void done() {
          downloadButton.setEnabled(true);
          downloadButton.setText("Download");
          playButton.setEnabled(true);
          List<MinecraftVersionManager.MinecraftVersion> currentVersions = versionCacheManager.getCachedVersions();
          if (currentVersions != null) {
            populateVersionComboBox(currentVersions);
          }
        }
      };

      worker.execute();
    }
  }

  private class ScreenshotButtonListener implements ActionListener {
    @Override
    public void actionPerformed(ActionEvent e) {
      openScreenshotsDirectory();
    }
  }

  private void launchMinecraft(String username, MinecraftVersion version) {
    try {
      Path minecraftDir = MinecraftPathResolver.getMinecraftDirectory();
      String versionId = version.getId();
      // Check if required files exist
      File librariesFile = minecraftDir.resolve("libraries_" + versionId + ".txt").toFile();
      File minecraftJar = minecraftDir.resolve("versions/" + versionId + "/" + versionId + ".jar").toFile();
      File versionJson = minecraftDir.resolve("versions/" + versionId + "/" + versionId + ".json").toFile();

      if (!librariesFile.exists()) {
        SwingUtilities.invokeLater(() -> {
          JOptionPane.showMessageDialog(OpenCraftLauncher.this,
              "Libraries file not found for version " + versionId + "!\nPlease download this version first.",
              "Files Missing",
              JOptionPane.ERROR_MESSAGE);
        });
        return;
      }

      if (!minecraftJar.exists()) {
        SwingUtilities.invokeLater(() -> {
          JOptionPane.showMessageDialog(OpenCraftLauncher.this,
              "Minecraft JAR not found for version " + versionId + "!\nPlease download this version first.",
              "Files Missing",
              JOptionPane.ERROR_MESSAGE);
        });
        return;
      }

      if (!versionJson.exists()) {
        SwingUtilities.invokeLater(() -> {
          JOptionPane.showMessageDialog(OpenCraftLauncher.this,
              "Minecraft version " + versionId + " is incomplete.\nPlease download this version first.",
              "Files Missing",
              JOptionPane.ERROR_MESSAGE);
        });
        return;
      }

      // Read libraries path
      String librariesPath = Files.readString(minecraftDir.resolve("libraries_" + versionId + ".txt")).trim();

      // Read version manifest to get asset index
      com.fasterxml.jackson.databind.ObjectMapper mapper = new com.fasterxml.jackson.databind.ObjectMapper();
      com.fasterxml.jackson.databind.JsonNode versionManifest = mapper.readTree(versionJson);
      String assetIndex = versionManifest.path("assetIndex").path("id").asText();
      int requiredJavaMajor = resolveRequiredJavaMajor(minecraftDir, versionManifest);

      if (requiredJavaMajor > 25) {
        SwingUtilities.invokeLater(() -> {
          JOptionPane.showMessageDialog(OpenCraftLauncher.this,
              "This Minecraft version requires Java " + requiredJavaMajor + ".\n" +
              "OpenCraft is configured to use Java 25.\n" +
              "Please choose an older version or update the launcher configuration.",
              "Java Version Required",
              JOptionPane.ERROR_MESSAGE);
        });
        return;
      }

      String javaPath = JavaRuntimeResolver.resolveJava25Executable(configManager);
      if (javaPath == null) {
        SwingUtilities.invokeLater(() -> {
          JOptionPane.showMessageDialog(OpenCraftLauncher.this,
              "Java 25 was not found.\n" +
              "Install JDK 25 or set java25Path in launcher_options.txt.",
              "Java 25 Not Found",
              JOptionPane.ERROR_MESSAGE);
        });
        return;
      }

      // Build the command
      String osName = System.getProperty("os.name").toLowerCase();
      boolean isMac = osName.contains("mac") || osName.contains("darwin");

      String minecraftDirStr = minecraftDir.toString();
      String versionJarPath = minecraftDir.resolve("versions/" + versionId + "/" + versionId + ".jar").toString();
      String nativesPath = minecraftDir.resolve("libraries/natives").toString();
      String assetsPath = minecraftDir.resolve("assets").toString();
      
        LauncherCommandBuilder builder = new LauncherCommandBuilder(
          "net.minecraft.client.main.Main",
          Paths.get(nativesPath),
          javaPath);
      
      if (isMac) {
          builder.addJvmArg("-XstartOnFirstThread");
          builder.addJvmArg("-Xmx4G");
          builder.addJvmArg("-Xms1G");
      } else {
          builder.addJvmArg("-Xmx4G");
          builder.addJvmArg("-Xms1G");
      }
      
      builder.addJvmArg("-Dfile.encoding=UTF-8");
      builder.addJvmArg("--enable-native-access=ALL-UNNAMED");
      
      // Add classpath
      builder.addClasspathEntry(librariesPath);
      builder.addClasspathEntry(versionJarPath);
      
      // Add game args
      builder.addGameArg("--version");
      builder.addGameArg(versionId);
      builder.addGameArg("--accessToken");
      builder.addGameArg("dummy");
      builder.addGameArg("--uuid");
      builder.addGameArg("0B004000-00E0-00A0-0500-000000700000");
      builder.addGameArg("--username");
      builder.addGameArg(username);
      builder.addGameArg("--userType");
      builder.addGameArg("legacy");
      builder.addGameArg("--versionType");
      builder.addGameArg(version.getType());
      builder.addGameArg("--gameDir");
      builder.addGameArg(minecraftDirStr);
      builder.addGameArg("--assetsDir");
      builder.addGameArg(assetsPath);
      builder.addGameArg("--assetIndex");
      builder.addGameArg(assetIndex);
      builder.addGameArg("--clientId");
      builder.addGameArg("dummy");

      List<String> command = builder.build();

      // Start the process with Minecraft directory as working directory
      processManager.startProcess(command, line -> LOGGER.info("MC: {}", line), minecraftDir.toFile());

      // Don't wait for process - let it run independently
      // This prevents the launcher from freezing and allows proper game exit
      SwingUtilities.invokeLater(() -> {
        LOGGER.debug("Minecraft process started successfully");
        playButton.setText("Running");
      });

    } catch (IOException e) {
      SwingUtilities.invokeLater(() -> {
        LOGGER.error("Error starting Minecraft", e);
        playButton.setEnabled(true);
        playButton.setText("Play");
        downloadButton.setEnabled(true);
      });
    }
  }

  /**
   * Launches Minecraft with Fabric mod loader.
   * Uses the existing FabricLauncher class for Fabric-specific launch logic.
   */
  private void launchFabricMinecraft(String username, MinecraftVersion version) {
    try {
      Path minecraftDir = MinecraftPathResolver.getMinecraftDirectory();
      String fabricVersionId = version.getId();
      String baseGameVersion = version.getBaseGameVersion();

      // Check if Fabric version is installed
      File fabricJson = minecraftDir.resolve("versions/" + fabricVersionId + "/" + fabricVersionId + ".json").toFile();
      File baseLibraries = minecraftDir.resolve("libraries_" + baseGameVersion + ".txt").toFile();

      if (!fabricJson.exists()) {
        SwingUtilities.invokeLater(() -> {
          JOptionPane.showMessageDialog(OpenCraftLauncher.this,
              "Fabric version not found!\nPlease download this version first.",
              "Files Missing",
              JOptionPane.ERROR_MESSAGE);
        });
        return;
      }

      if (!baseLibraries.exists()) {
        SwingUtilities.invokeLater(() -> {
          JOptionPane.showMessageDialog(OpenCraftLauncher.this,
              "Vanilla version " + baseGameVersion + " is incomplete.\nPlease download this version first.",
              "Files Missing",
              JOptionPane.ERROR_MESSAGE);
        });
        return;
      }

      // Sync version-specific mods to the game mods folder
      try {
        Path gameModsDir = minecraftDir.resolve("mods");
        LOGGER.info("Syncing mods for version {} to: {}", baseGameVersion, gameModsDir);
        ModManager.syncModsToDirectory(baseGameVersion, gameModsDir, msg -> LOGGER.info("Mod sync: {}", msg));
      } catch (IOException e) {
        LOGGER.warn("Failed to sync mods", e);
        // Non-fatal, continue with launch
      }

      // Sync shaderpacks to the game shaderpacks folder
      try {
        Path sourceShaderpacksDir = MinecraftPathResolver.getShaderpacksDirectory();
        Path gameShaderpacksDir = minecraftDir.resolve("shaderpacks");
        // When gameDir is root, shaderpacks dir is already correct; skip redundant copy
        if (Files.exists(sourceShaderpacksDir) && !sourceShaderpacksDir.equals(gameShaderpacksDir)) {
          Files.createDirectories(gameShaderpacksDir);
          Files.walk(sourceShaderpacksDir)
               .filter(Files::isRegularFile)
               .forEach(source -> {
                 try {
                   Path dest = gameShaderpacksDir.resolve(sourceShaderpacksDir.relativize(source));
                   Files.createDirectories(dest.getParent());
                   Files.copy(source, dest, StandardCopyOption.REPLACE_EXISTING);
                   LOGGER.info("Synced shader: {}", source.getFileName());
                 } catch (IOException e) {
                   LOGGER.warn("Failed to copy shader {}", source, e);
                 }
               });
        }
      } catch (IOException e) {
        LOGGER.warn("Failed to sync shaderpacks", e);
        // Non-fatal, continue with launch
      }

      // Use FabricLauncher to launch
      // LOGGER.info("Launching Fabric version: {}", fabricVersionId);
      FabricLauncher.launchMinecraft(fabricVersionId, username, minecraftDir, processManager);

      SwingUtilities.invokeLater(() -> {
        // LOGGER.debug("Fabric Minecraft process started successfully");
        playButton.setText("Running");
      });

    } catch (Exception e) {
      SwingUtilities.invokeLater(() -> {
        LOGGER.error("Error starting Fabric Minecraft", e);
        JOptionPane.showMessageDialog(OpenCraftLauncher.this,
            "Error launching Fabric: " + e.getMessage(),
            "Launch Error",
            JOptionPane.ERROR_MESSAGE);
        playButton.setEnabled(true);
        playButton.setText("Play");
        downloadButton.setEnabled(true);
      });
    }
  }

  private int resolveRequiredJavaMajor(Path minecraftDir, com.fasterxml.jackson.databind.JsonNode versionManifest)
      throws IOException {
    com.fasterxml.jackson.databind.JsonNode targetManifest = versionManifest;

    if (versionManifest.has("inheritsFrom")) {
      String baseVersion = versionManifest.get("inheritsFrom").asText();
      Path baseVersionJson = minecraftDir.resolve("versions/" + baseVersion + "/" + baseVersion + ".json");
      if (Files.exists(baseVersionJson)) {
        com.fasterxml.jackson.databind.ObjectMapper mapper = new com.fasterxml.jackson.databind.ObjectMapper();
        targetManifest = mapper.readTree(baseVersionJson.toFile());
      }
    }

    return extractJavaMajor(targetManifest);
  }

  private int extractJavaMajor(com.fasterxml.jackson.databind.JsonNode manifest) {
    com.fasterxml.jackson.databind.JsonNode javaVersion = manifest.path("javaVersion");
    if (javaVersion.has("majorVersion")) {
      return javaVersion.get("majorVersion").asInt();
    }
    return 8;
  }

  /**
   * Monitors the Minecraft process in a background thread and re-enables
   * the Play button when it exits
   */
  private void monitorMinecraftProcess() {
    Thread monitorThread = new Thread(() -> {
      try {
        processManager.waitFor();
        LOGGER.info("Minecraft process exited");
      } catch (InterruptedException e) {
        LOGGER.warn("Minecraft monitoring interrupted", e);
        Thread.currentThread().interrupt();
      } finally {
        SwingUtilities.invokeLater(() -> {
          playButton.setEnabled(true);
          playButton.setText("Play");
          downloadButton.setEnabled(true);
        });
      }
    }, "Minecraft-Monitor");
    monitorThread.setDaemon(true);
    monitorThread.start();
  }

  /**
   * Loads username and version from opencraft_options.txt file if it exists
   */

  public static void main(String[] args) {
    try {
      // Use CrossPlatformLookAndFeel (Metal) to ensure custom colors are respected on all platforms (especially macOS)
      UIManager.setLookAndFeel(UIManager.getCrossPlatformLookAndFeelClassName());
    } catch (Exception e) {
      LOGGER.error("Failed to set look and feel", e);
    }
    SwingUtilities.invokeLater(() -> {
      new OpenCraftLauncher().setVisible(true);
    });
  }

  private boolean hasSnapshots(List<MinecraftVersionManager.MinecraftVersion> versions) {
    if (versions == null) {
      return false;
    }

    for (MinecraftVersionManager.MinecraftVersion version : versions) {
      if (version.isSnapshot()) {
        return true;
      }
    }

    return false;
  }
}
