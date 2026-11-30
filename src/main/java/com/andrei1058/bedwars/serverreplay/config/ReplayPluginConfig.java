package com.andrei1058.bedwars.serverreplay.config;

import org.bukkit.configuration.file.FileConfiguration;
import org.bukkit.plugin.java.JavaPlugin;

import java.nio.file.Path;
import java.nio.file.Paths;
import java.util.Locale;

/**
 * 插件强类型配置封装，支持运行时热重载与持久化开关状态。
 */
public final class ReplayPluginConfig {

    public enum ChatCaptureMode {
        REFERENCE,
        BROADCAST,
        NONE;

        public static ChatCaptureMode fromString(String value) {
            if (value == null) {
                return REFERENCE;
            }
            switch (value.trim().toLowerCase(Locale.ROOT)) {
                case "broadcast":
                    return BROADCAST;
                case "none":
                    return NONE;
                case "reference":
                default:
                    return REFERENCE;
            }
        }
    }

    private final JavaPlugin plugin;

    private volatile boolean enabled;
    private volatile boolean notifyAdmins;

    private volatile Path recordingsDir;
    private volatile String fileNamePattern;
    private volatile long maxDurationMillis;
    private volatile long maxRawSizeBytes;
    private volatile boolean recoverUnsavedReplays;
    private volatile long deleteReplaysAfterMillis;
    private volatile boolean logDeletedReplays;

    private volatile String serverName;
    private volatile String mcVersion;
    private volatile int chunkPadding;
    private volatile int maxChunkRadius;
    private volatile long fixedDaylightCycle;
    private volatile boolean hideSpectators;
    private volatile String hologramLanguage;
    private volatile boolean hideBedHolograms;
    private volatile boolean recordSidebar;
    private volatile boolean recordMarkers;
    private volatile boolean recordFinalKillMarkers;

    private volatile boolean ignoreChatPackets;
    private volatile boolean ignoreActionBarPackets;
    private volatile boolean ignoreTitlePackets;
    private volatile boolean ignoreSoundPackets;
    private volatile boolean ignoreParticlePackets;
    private volatile boolean optimizeExplosionPackets;
    private volatile ChatCaptureMode chatCaptureMode;

    public ReplayPluginConfig(JavaPlugin plugin) {
        this.plugin = plugin;
        reload();
    }

    public void reload() {
        plugin.saveDefaultConfig();
        plugin.reloadConfig();
        FileConfiguration cfg = plugin.getConfig();

        this.enabled = cfg.getBoolean("enabled", false);
        this.notifyAdmins = cfg.getBoolean("notify-admins", true);

        String dirRaw = cfg.getString("storage.recordings-dir", "recordings");
        Path configured = Paths.get(dirRaw == null || dirRaw.trim().isEmpty() ? "recordings" : dirRaw.trim());
        this.recordingsDir = configured.isAbsolute()
                ? configured.normalize()
                : plugin.getDataFolder().toPath().resolve(configured).normalize();

        String pattern = cfg.getString("storage.file-name-pattern", "{date}_{arena}");
        this.fileNamePattern = (pattern == null || pattern.trim().isEmpty()) ? "{date}_{arena}" : pattern.trim();

        long maxSec = Math.max(0L, cfg.getLong("storage.max-duration-seconds", 0L));
        this.maxDurationMillis = maxSec * 1000L;

        long maxMb = Math.max(0L, cfg.getLong("storage.max-raw-size-mb", 0L));
        this.maxRawSizeBytes = maxMb * 1024L * 1024L;

        this.recoverUnsavedReplays = cfg.getBoolean("storage.recover-unsaved-replays", true);
        long deleteHours = Math.max(0L, cfg.getLong("storage.delete-replays-after-hours", 0L));
        this.deleteReplaysAfterMillis = deleteHours * 3600L * 1000L;
        this.logDeletedReplays = cfg.getBoolean("storage.log-deleted-replays", true);

        this.serverName = cfg.getString("recording.server-name", "HMO-Bedwars");
        this.mcVersion = cfg.getString("recording.mc-version", "1.8.9");
        this.chunkPadding = Math.max(1, Math.min(8, cfg.getInt("recording.chunk-padding", 3)));
        this.maxChunkRadius = Math.max(4, Math.min(32, cfg.getInt("recording.max-chunk-radius", 16)));
        this.fixedDaylightCycle = cfg.getLong("recording.fixed-daylight-cycle", -1L);
        this.hideSpectators = cfg.getBoolean("recording.hide-spectators", true);
        String holoLang = cfg.getString("recording.hologram-language", "zh_cn");
        this.hologramLanguage = (holoLang == null || holoLang.trim().isEmpty()) ? "zh_cn" : holoLang.trim().toLowerCase(Locale.ROOT);
        this.hideBedHolograms = cfg.getBoolean("recording.hide-bed-holograms", true);
        this.recordSidebar = cfg.getBoolean("recording.record-sidebar", true);
        this.recordMarkers = cfg.getBoolean("recording.record-markers", true);
        this.recordFinalKillMarkers = cfg.getBoolean("recording.record-final-kill-markers", true);

        this.ignoreChatPackets = cfg.getBoolean("filters.ignore-chat-packets", false);
        this.ignoreActionBarPackets = cfg.getBoolean("filters.ignore-action-bar-packets", false);
        this.ignoreTitlePackets = cfg.getBoolean("filters.ignore-title-packets", false);
        this.ignoreSoundPackets = cfg.getBoolean("filters.ignore-sound-packets", false);
        this.ignoreParticlePackets = cfg.getBoolean("filters.ignore-particle-packets", false);
        this.optimizeExplosionPackets = cfg.getBoolean("filters.optimize-explosion-packets", false);
        this.chatCaptureMode = ChatCaptureMode.fromString(cfg.getString("filters.chat-capture-mode", "reference"));
    }

    /**
     * 更新录制开关并持久化写入 config.yml。
     */
    public void setEnabled(boolean enabled) {
        this.enabled = enabled;
        plugin.getConfig().set("enabled", enabled);
        plugin.saveConfig();
    }

    public boolean isEnabled() {
        return enabled;
    }

    public boolean isNotifyAdmins() {
        return notifyAdmins;
    }

    public Path getRecordingsDir() {
        return recordingsDir;
    }

    public Path getStagingDir() {
        return recordingsDir.resolve(".staging");
    }

    public String getFileNamePattern() {
        return fileNamePattern;
    }

    public long getMaxDurationMillis() {
        return maxDurationMillis;
    }

    public long getMaxRawSizeBytes() {
        return maxRawSizeBytes;
    }

    public boolean isRecoverUnsavedReplays() {
        return recoverUnsavedReplays;
    }

    public long getDeleteReplaysAfterMillis() {
        return deleteReplaysAfterMillis;
    }

    public boolean isLogDeletedReplays() {
        return logDeletedReplays;
    }

    public String getServerName() {
        return serverName;
    }

    public String getMcVersion() {
        return mcVersion;
    }

    public int getChunkPadding() {
        return chunkPadding;
    }

    public int getMaxChunkRadius() {
        return maxChunkRadius;
    }

    public long getFixedDaylightCycle() {
        return fixedDaylightCycle;
    }

    public boolean isHideSpectators() {
        return hideSpectators;
    }

    public String getHologramLanguage() {
        return hologramLanguage;
    }

    public boolean isHideBedHolograms() {
        return hideBedHolograms;
    }

    public boolean isRecordSidebar() {
        return recordSidebar;
    }

    public boolean isRecordMarkers() {
        return recordMarkers;
    }

    public boolean isRecordFinalKillMarkers() {
        return recordFinalKillMarkers;
    }

    public boolean isIgnoreChatPackets() {
        return ignoreChatPackets;
    }

    public boolean isIgnoreActionBarPackets() {
        return ignoreActionBarPackets;
    }

    public boolean isIgnoreTitlePackets() {
        return ignoreTitlePackets;
    }

    public boolean isIgnoreSoundPackets() {
        return ignoreSoundPackets;
    }

    public boolean isIgnoreParticlePackets() {
        return ignoreParticlePackets;
    }

    public boolean isOptimizeExplosionPackets() {
        return optimizeExplosionPackets;
    }

    public ChatCaptureMode getChatCaptureMode() {
        return chatCaptureMode;
    }
}
