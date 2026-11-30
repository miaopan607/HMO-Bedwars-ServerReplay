package com.andrei1058.bedwars.serverreplay.command;

import com.andrei1058.bedwars.serverreplay.config.ReplayPluginConfig;
import com.andrei1058.bedwars.serverreplay.manager.ReplayManager;
import com.andrei1058.bedwars.serverreplay.recorder.ArenaReplayRecorder;
import org.bukkit.ChatColor;
import org.bukkit.command.Command;
import org.bukkit.command.CommandExecutor;
import org.bukkit.command.CommandSender;
import org.bukkit.command.TabCompleter;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collection;
import java.util.Collections;
import java.util.List;
import java.util.Locale;

/**
 * 独立管理命令：/serverreplay（别名 /bwrec、/sr），提供开关、状态查看、手动停止与配置重载。
 */
public final class ServerReplayCommand implements CommandExecutor, TabCompleter {

    private static final String PREFIX = ChatColor.DARK_AQUA + "[ServerReplay] " + ChatColor.RESET;
    private static final List<String> SUBCOMMANDS = Arrays.asList("on", "off", "toggle", "status", "stop", "reload");

    private final ReplayPluginConfig config;
    private final ReplayManager manager;
    private final Runnable onReloadCallback;

    public ServerReplayCommand(ReplayPluginConfig config, ReplayManager manager, Runnable onReloadCallback) {
        this.config = config;
        this.manager = manager;
        this.onReloadCallback = onReloadCallback;
    }

    @Override
    public boolean onCommand(CommandSender sender, Command command, String label, String[] args) {
        if (!sender.hasPermission(ReplayManager.ADMIN_PERMISSION)) {
            sender.sendMessage(PREFIX + ChatColor.RED + "你没有权限执行此命令。");
            return true;
        }
        if (args.length == 0) {
            sendHelp(sender, label);
            return true;
        }

        String sub = args[0].toLowerCase(Locale.ROOT);
        switch (sub) {
            case "on":
            case "enable":
                config.setEnabled(true);
                sender.sendMessage(PREFIX + ChatColor.GREEN + "已开启自动按局 .mcpr 录制（新开对局将在进入 playing 时自动开始录制）。");
                return true;

            case "off":
            case "disable":
                config.setEnabled(false);
                int running = manager.getActiveRecorders().size();
                sender.sendMessage(PREFIX + ChatColor.YELLOW + "已关闭自动按局 .mcpr 录制。"
                        + (running > 0 ? ChatColor.GRAY + "（当前仍有 " + running + " 局正在录制，可使用 /" + label + " stop all 手动停止）" : ""));
                return true;

            case "toggle":
                boolean next = !config.isEnabled();
                config.setEnabled(next);
                sender.sendMessage(PREFIX + (next
                        ? ChatColor.GREEN + "已开启自动按局 .mcpr 录制。"
                        : ChatColor.YELLOW + "已关闭自动按局 .mcpr 录制。"));
                return true;

            case "status":
                sendStatus(sender);
                return true;

            case "stop":
                handleStop(sender, label, args);
                return true;

            case "reload":
                config.reload();
                if (onReloadCallback != null) {
                    onReloadCallback.run();
                }
                sender.sendMessage(PREFIX + ChatColor.GREEN + "配置已重新加载，当前开关状态: "
                        + (config.isEnabled() ? ChatColor.GREEN + "开启" : ChatColor.RED + "关闭"));
                return true;

            default:
                sendHelp(sender, label);
                return true;
        }
    }

    private void handleStop(CommandSender sender, String label, String[] args) {
        if (args.length < 2) {
            sender.sendMessage(PREFIX + ChatColor.RED + "用法: /" + label + " stop <竞技场名|all> [true|false]");
            return;
        }
        String target = args[1];
        boolean save = args.length < 3 || !args[2].equalsIgnoreCase("false");

        if (target.equalsIgnoreCase("all")) {
            int count = manager.stopAll(save, false, "管理员手动停止");
            sender.sendMessage(PREFIX + ChatColor.YELLOW + "已触发停止全部活跃录制，共 " + count + " 局（save=" + save + "）。");
            return;
        }

        ArenaReplayRecorder recorder = manager.findByArenaOrWorld(target);
        if (recorder == null) {
            sender.sendMessage(PREFIX + ChatColor.RED + "未找到正在录制的竞技场: " + target);
            return;
        }
        manager.stopRecording(recorder.getWorldName(), save, "管理员手动停止");
        sender.sendMessage(PREFIX + ChatColor.YELLOW + "已触发停止录制 " + recorder.getArenaName() + "（save=" + save + "）。");
    }

    private void sendStatus(CommandSender sender) {
        Collection<ArenaReplayRecorder> active = manager.getActiveRecorders();
        sender.sendMessage(PREFIX + ChatColor.GOLD + "===== 运行状态 =====");
        sender.sendMessage(ChatColor.GRAY + "自动录制开关: "
                + (config.isEnabled() ? ChatColor.GREEN + "已开启" : ChatColor.RED + "已关闭"));
        sender.sendMessage(ChatColor.GRAY + "录像目录: " + ChatColor.WHITE + config.getRecordingsDir());
        sender.sendMessage(ChatColor.GRAY + "最近保存: " + ChatColor.AQUA + manager.getLastSavedSummary());
        sender.sendMessage(ChatColor.GRAY + "当前活跃录制 (" + active.size() + "):");
        if (active.isEmpty()) {
            sender.sendMessage(ChatColor.DARK_GRAY + "  (无正在录制的对局)");
            return;
        }
        for (ArenaReplayRecorder rec : active) {
            sender.sendMessage(ChatColor.YELLOW + "  - " + rec.getArenaName()
                    + ChatColor.GRAY + " [" + rec.getWorldName() + "] "
                    + ChatColor.WHITE + "时长=" + ReplayManager.formatDuration(rec.getElapsedMillis())
                    + ", 帧=" + rec.getFramesWritten()
                    + ", 原始=" + ReplayManager.formatBytes(rec.getRawBytesWritten())
                    + ", 区块=" + rec.getSentChunkCount()
                    + ", 书签=" + rec.getMarkerCount());
        }
    }

    private void sendHelp(CommandSender sender, String label) {
        sender.sendMessage(PREFIX + ChatColor.GOLD + "命令列表:");
        sender.sendMessage(ChatColor.YELLOW + "  /" + label + " on|off|toggle " + ChatColor.GRAY + "- 开关自动按局 .mcpr 录制");
        sender.sendMessage(ChatColor.YELLOW + "  /" + label + " status " + ChatColor.GRAY + "- 查看当前录制状态与活跃会话");
        sender.sendMessage(ChatColor.YELLOW + "  /" + label + " stop <竞技场|all> [true|false] " + ChatColor.GRAY + "- 手动停止并保存/丢弃指定录制");
        sender.sendMessage(ChatColor.YELLOW + "  /" + label + " reload " + ChatColor.GRAY + "- 重载配置文件");
    }

    @Override
    public List<String> onTabComplete(CommandSender sender, Command command, String alias, String[] args) {
        if (!sender.hasPermission(ReplayManager.ADMIN_PERMISSION)) {
            return Collections.emptyList();
        }
        if (args.length == 1) {
            return filterPrefix(SUBCOMMANDS, args[0]);
        }
        if (args.length == 2 && args[0].equalsIgnoreCase("stop")) {
            List<String> targets = new ArrayList<>();
            targets.add("all");
            for (ArenaReplayRecorder rec : manager.getActiveRecorders()) {
                targets.add(rec.getArenaName());
            }
            return filterPrefix(targets, args[1]);
        }
        if (args.length == 3 && args[0].equalsIgnoreCase("stop")) {
            return filterPrefix(Arrays.asList("true", "false"), args[2]);
        }
        return Collections.emptyList();
    }

    private static List<String> filterPrefix(List<String> candidates, String prefix) {
        String lower = prefix == null ? "" : prefix.toLowerCase(Locale.ROOT);
        List<String> out = new ArrayList<>();
        for (String c : candidates) {
            if (c.toLowerCase(Locale.ROOT).startsWith(lower)) {
                out.add(c);
            }
        }
        return out;
    }
}
