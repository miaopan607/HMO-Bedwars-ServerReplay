package com.andrei1058.bedwars.serverreplay.manager;

import com.andrei1058.bedwars.api.arena.IArena;
import com.andrei1058.bedwars.serverreplay.config.ReplayPluginConfig;
import com.andrei1058.bedwars.serverreplay.io.McprAsyncWriter;
import com.andrei1058.bedwars.serverreplay.recorder.ArenaReplayRecorder;
import org.bukkit.Bukkit;
import org.bukkit.ChatColor;
import org.bukkit.entity.Player;
import org.bukkit.plugin.java.JavaPlugin;
import org.bukkit.scheduler.BukkitTask;

import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Collection;
import java.util.Collections;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.TimeUnit;
import java.util.logging.Level;

/**
 * 全局对局录制调度器：管理各竞技场活跃录制器、驱动每 tick 维护任务、播报管理员通知与优雅关停。
 */
public final class ReplayManager {

    public static final String ADMIN_PERMISSION = "bw.serverreplay.admin";
    private static final String PREFIX = ChatColor.DARK_AQUA + "[ServerReplay] " + ChatColor.RESET;

    private final JavaPlugin plugin;
    private final ReplayPluginConfig config;
    private final Map<String, ArenaReplayRecorder> activeByWorld = new ConcurrentHashMap<>();

    private BukkitTask tickTask;
    private volatile String lastSavedSummary = "暂无";

    public ReplayManager(JavaPlugin plugin, ReplayPluginConfig config) {
        this.plugin = plugin;
        this.config = config;
    }

    public void startTickLoop() {
        stopTickLoop();
        this.tickTask = Bukkit.getScheduler().runTaskTimer(plugin, this::tickAll, 1L, 1L);
    }

    public void stopTickLoop() {
        if (tickTask != null) {
            tickTask.cancel();
            tickTask = null;
        }
    }

    private void tickAll() {
        if (activeByWorld.isEmpty()) {
            return;
        }
        List<ArenaReplayRecorder> toStop = null;
        for (ArenaReplayRecorder recorder : activeByWorld.values()) {
            try {
                recorder.tick();
                if (recorder.isOverLimits()) {
                    if (toStop == null) {
                        toStop = new ArrayList<>();
                    }
                    toStop.add(recorder);
                }
            } catch (Exception e) {
                plugin.getLogger().log(Level.WARNING, "录制器 tick 异常: " + recorder.getArenaName(), e);
            }
        }
        if (toStop != null) {
            for (ArenaReplayRecorder recorder : toStop) {
                stopRecording(recorder.getWorldName(), true, recorder.getLimitReason());
            }
        }
    }

    /**
     * 为指定竞技场启动一局新的全局旁观者视角录制。
     */
    public boolean startRecording(IArena arena) {
        if (arena == null || arena.getWorld() == null) {
            return false;
        }
        String worldName = arena.getWorldName();
        if (activeByWorld.containsKey(worldName)) {
            return false;
        }
        try {
            ArenaReplayRecorder recorder = new ArenaReplayRecorder(
                    plugin.getLogger(),
                    config,
                    plugin.getDescription().getVersion(),
                    arena
            );
            activeByWorld.put(worldName, recorder);
            notifyAdmins(ChatColor.GREEN + "开始录制对局 " + ChatColor.YELLOW + arena.getArenaName()
                    + ChatColor.GRAY + " (" + arena.getDisplayName() + ", 区块快照: " + recorder.getSentChunkCount() + ")");
            return true;
        } catch (Exception e) {
            plugin.getLogger().log(Level.SEVERE, "启动对局录制失败: " + arena.getArenaName(), e);
            notifyAdmins(ChatColor.RED + "启动对局录制失败 (" + arena.getArenaName() + "): " + e.getMessage());
            return false;
        }
    }

    /**
     * 停止指定竞技场世界的录制并按需异步打包为 .mcpr。
     */
    public CompletableFuture<McprAsyncWriter.CloseResult> stopRecording(String worldName, boolean save, String reason) {
        if (worldName == null) {
            return CompletableFuture.completedFuture(null);
        }
        ArenaReplayRecorder recorder = activeByWorld.remove(worldName);
        if (recorder == null) {
            return CompletableFuture.completedFuture(null);
        }

        String arenaName = recorder.getArenaName();
        CompletableFuture<McprAsyncWriter.CloseResult> future = recorder.stop(save);
        future.whenComplete((result, err) -> {
            if (err != null) {
                plugin.getLogger().log(Level.SEVERE, "停止对局录制异常: " + arenaName, err);
                notifyAdminsSync(ChatColor.RED + "保存录像失败 (" + arenaName + "): " + err.getMessage());
                return;
            }
            if (result == null) {
                return;
            }
            if (result.getError() != null) {
                notifyAdminsSync(ChatColor.RED + "打包 .mcpr 失败 (" + arenaName + "): " + result.getError().getMessage());
                return;
            }
            if (!save) {
                notifyAdminsSync(ChatColor.YELLOW + "已停止并丢弃对局录像 " + arenaName
                        + (reason != null ? ChatColor.GRAY + " (" + reason + ")" : ""));
                return;
            }
            if (result.isSaved()) {
                Path out = result.getOutputPath();
                String summary = out.getFileName().toString()
                        + " (" + formatDuration(result.getDurationMs())
                        + ", " + formatBytes(result.getCompressedSizeBytes()) + ")";
                lastSavedSummary = summary;
                notifyAdminsSync(ChatColor.GREEN + "已保存对局录像: " + ChatColor.AQUA + summary
                        + (reason != null ? ChatColor.GRAY + " [" + reason + "]" : ""));
            }
        });
        return future;
    }

    /**
     * 根据竞技场名称或世界名称查找活跃录制器。
     */
    public ArenaReplayRecorder findByArenaOrWorld(String key) {
        if (key == null || key.isEmpty()) {
            return null;
        }
        ArenaReplayRecorder direct = activeByWorld.get(key);
        if (direct != null) {
            return direct;
        }
        for (ArenaReplayRecorder recorder : activeByWorld.values()) {
            if (recorder.getArenaName().equalsIgnoreCase(key) || recorder.getWorldName().equalsIgnoreCase(key)) {
                return recorder;
            }
        }
        return null;
    }

    public ArenaReplayRecorder getByWorldName(String worldName) {
        return worldName == null ? null : activeByWorld.get(worldName);
    }

    public Collection<ArenaReplayRecorder> getActiveRecorders() {
        return Collections.unmodifiableCollection(new ArrayList<>(activeByWorld.values()));
    }

    public int stopAll(boolean save, boolean await, String reason) {
        List<String> worlds = new ArrayList<>(activeByWorld.keySet());
        List<CompletableFuture<McprAsyncWriter.CloseResult>> futures = new ArrayList<>(worlds.size());
        for (String world : worlds) {
            futures.add(stopRecording(world, save, reason));
        }
        if (await && !futures.isEmpty()) {
            try {
                CompletableFuture.allOf(futures.toArray(new CompletableFuture[0])).get(30L, TimeUnit.SECONDS);
            } catch (Exception e) {
                plugin.getLogger().log(Level.WARNING, "等待录像异步打包超时或被中断，剩余暂存目录将在下次启动时自动恢复", e);
            }
        }
        return worlds.size();
    }

    public String getLastSavedSummary() {
        return lastSavedSummary;
    }

    public void notifyAdmins(String message) {
        if (!config.isNotifyAdmins()) {
            return;
        }
        plugin.getLogger().info(ChatColor.stripColor(message));
        for (Player player : Bukkit.getOnlinePlayers()) {
            if (player.hasPermission(ADMIN_PERMISSION)) {
                player.sendMessage(PREFIX + message);
            }
        }
    }

    private void notifyAdminsSync(String message) {
        if (!config.isNotifyAdmins()) {
            return;
        }
        if (!plugin.isEnabled()) {
            plugin.getLogger().info(ChatColor.stripColor(message));
            return;
        }
        if (Bukkit.isPrimaryThread()) {
            notifyAdmins(message);
        } else {
            Bukkit.getScheduler().runTask(plugin, () -> notifyAdmins(message));
        }
    }

    public static String formatDuration(long millis) {
        long sec = Math.max(0L, millis / 1000L);
        long min = sec / 60L;
        long remSec = sec % 60L;
        long hr = min / 60L;
        long remMin = min % 60L;
        if (hr > 0L) {
            return String.format(Locale.ROOT, "%dh%02dm%02ds", hr, remMin, remSec);
        }
        return String.format(Locale.ROOT, "%02dm%02ds", remMin, remSec);
    }

    public static String formatBytes(long bytes) {
        if (bytes < 1024L) {
            return bytes + " B";
        }
        double kb = bytes / 1024.0;
        if (kb < 1024.0) {
            return String.format(Locale.ROOT, "%.1f KB", kb);
        }
        double mb = kb / 1024.0;
        if (mb < 1024.0) {
            return String.format(Locale.ROOT, "%.2f MB", mb);
        }
        return String.format(Locale.ROOT, "%.2f GB", mb / 1024.0);
    }
}
