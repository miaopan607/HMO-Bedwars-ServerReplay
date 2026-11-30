package com.andrei1058.bedwars.serverreplay;

import com.andrei1058.bedwars.api.BedWars;
import com.andrei1058.bedwars.serverreplay.command.ServerReplayCommand;
import com.andrei1058.bedwars.serverreplay.config.ReplayPluginConfig;
import com.andrei1058.bedwars.serverreplay.io.CrashRecoveryService;
import com.andrei1058.bedwars.serverreplay.io.ReplayCleanupService;
import com.andrei1058.bedwars.serverreplay.manager.BedWarsEventListener;
import com.andrei1058.bedwars.serverreplay.manager.ReplayManager;
import org.bukkit.Bukkit;
import org.bukkit.command.PluginCommand;
import org.bukkit.plugin.RegisteredServiceProvider;
import org.bukkit.plugin.java.JavaPlugin;
import org.bukkit.scheduler.BukkitTask;

/**
 * HMO-Bedwars-ServerReplay 独立插件主类：为 1.8.8 HMO-Bedwars 提供全局旁观者视角 .mcpr 录制。
 */
public final class BedWarsServerReplayPlugin extends JavaPlugin {

    private static final long CLEANUP_INTERVAL_TICKS = 20L * 60L * 30L;

    private ReplayPluginConfig pluginConfig;
    private ReplayManager replayManager;
    private CrashRecoveryService recoveryService;
    private ReplayCleanupService cleanupService;
    private BukkitTask cleanupTask;

    @Override
    public void onEnable() {
        if (!checkEnvironment()) {
            Bukkit.getPluginManager().disablePlugin(this);
            return;
        }

        this.pluginConfig = new ReplayPluginConfig(this);
        this.replayManager = new ReplayManager(this, pluginConfig);
        this.recoveryService = new CrashRecoveryService(getLogger(), pluginConfig);
        this.cleanupService = new ReplayCleanupService(getLogger(), pluginConfig);

        // 注册命令与事件监听。
        ServerReplayCommand cmdExecutor = new ServerReplayCommand(pluginConfig, replayManager, this::rescheduleCleanup);
        PluginCommand cmd = getCommand("serverreplay");
        if (cmd != null) {
            cmd.setExecutor(cmdExecutor);
            cmd.setTabCompleter(cmdExecutor);
        }

        Bukkit.getPluginManager().registerEvents(new BedWarsEventListener(this, pluginConfig, replayManager), this);
        replayManager.startTickLoop();

        // 启动时异步执行崩溃恢复与过期清理，不阻塞主线程启动。
        Bukkit.getScheduler().runTaskAsynchronously(this, () -> {
            int recovered = recoveryService.recoverPendingRecordings();
            if (recovered > 0) {
                getLogger().info("启动恢复完成，共打包 " + recovered + " 份未正常封口的录像。");
            }
            cleanupService.cleanupExpiredReplays();
        });
        rescheduleCleanup();

        getLogger().info("HMO-Bedwars-ServerReplay 已加载（自动录制开关: "
                + (pluginConfig.isEnabled() ? "开启" : "关闭")
                + ", 输出目录: " + pluginConfig.getRecordingsDir() + "）。");
    }

    @Override
    public void onDisable() {
        if (cleanupTask != null) {
            cleanupTask.cancel();
            cleanupTask = null;
        }
        if (replayManager != null) {
            replayManager.stopTickLoop();
            int stopped = replayManager.stopAll(true, true, "服务器关闭");
            if (stopped > 0) {
                getLogger().info("关服前已安全收尾并打包 " + stopped + " 局录像。");
            }
        }
    }

    private boolean checkEnvironment() {
        String nmsPackage = Bukkit.getServer().getClass().getPackage().getName();
        if (!nmsPackage.contains("v1_8_R3")) {
            getLogger().severe("仅支持 Minecraft 1.8.8 (v1_8_R3)，当前服务端包名: " + nmsPackage);
            return false;
        }
        RegisteredServiceProvider<BedWars> provider = Bukkit.getServicesManager().getRegistration(BedWars.class);
        if (provider == null || provider.getProvider() == null) {
            getLogger().severe("未检测到 HMO-Bedwars API 服务，插件已停用。");
            return false;
        }
        return true;
    }

    private void rescheduleCleanup() {
        if (cleanupTask != null) {
            cleanupTask.cancel();
            cleanupTask = null;
        }
        if (pluginConfig.getDeleteReplaysAfterMillis() > 0L) {
            cleanupTask = Bukkit.getScheduler().runTaskTimerAsynchronously(
                    this,
                    () -> cleanupService.cleanupExpiredReplays(),
                    CLEANUP_INTERVAL_TICKS,
                    CLEANUP_INTERVAL_TICKS
            );
        }
    }
}
