package com.andrei1058.bedwars.serverreplay.recorder;

import com.andrei1058.bedwars.api.arena.IArena;
import com.andrei1058.bedwars.api.arena.NextEvent;
import com.andrei1058.bedwars.api.arena.team.ITeam;
import net.minecraft.server.v1_8_R3.IScoreboardCriteria;
import net.minecraft.server.v1_8_R3.Packet;
import net.minecraft.server.v1_8_R3.PacketPlayOutScoreboardDisplayObjective;
import net.minecraft.server.v1_8_R3.PacketPlayOutScoreboardObjective;
import net.minecraft.server.v1_8_R3.PacketPlayOutScoreboardScore;
import net.minecraft.server.v1_8_R3.PacketPlayOutScoreboardTeam;
import net.minecraft.server.v1_8_R3.Scoreboard;
import net.minecraft.server.v1_8_R3.ScoreboardObjective;
import net.minecraft.server.v1_8_R3.ScoreboardScore;
import net.minecraft.server.v1_8_R3.ScoreboardTeam;
import org.bukkit.ChatColor;
import org.bukkit.entity.Player;

import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.function.Consumer;

/**
 * 中立旁观者视角计分板合成器：基于 BedWars 队伍状态生成无单人偏置的队伍配色与可选右侧状态栏。
 */
public final class SpectatorScoreboardSynth {

    private static final String OBJECTIVE_NAME = "bw_replay_sb";
    private static final String[] LINE_ENTRIES = {
            "§0§r", "§1§r", "§2§r", "§3§r", "§4§r",
            "§5§r", "§6§r", "§7§r", "§8§r", "§9§r",
            "§a§r", "§b§r", "§c§r", "§d§r", "§e§r"
    };

    private final IArena arena;
    private final boolean recordSidebar;
    private final Consumer<Packet<?>> packetSink;

    private final Scoreboard scoreboard = new Scoreboard();
    private final Map<String, ScoreboardTeam> bwTeams = new HashMap<>();
    private final Map<String, Set<String>> teamMembers = new HashMap<>();

    private ScoreboardObjective sidebarObjective;
    private final ScoreboardTeam[] lineTeams = new ScoreboardTeam[LINE_ENTRIES.length];
    private final String[] lastLines = new String[LINE_ENTRIES.length];
    private int activeLineCount = 0;

    public SpectatorScoreboardSynth(IArena arena, boolean recordSidebar, Consumer<Packet<?>> packetSink) {
        this.arena = arena;
        this.recordSidebar = recordSidebar;
        this.packetSink = packetSink;
    }

    /**
     * 初始化所有 BedWars 队伍配色与可选侧边栏。
     */
    public void initialize(long elapsedMs) {
        int idx = 0;
        for (ITeam team : arena.getTeams()) {
            String teamKey = "bw_t_" + (idx++);
            ScoreboardTeam sbTeam = scoreboard.createTeam(teamKey);
            ChatColor color = team.getColor() != null ? team.getColor().chat() : ChatColor.WHITE;
            String initial = team.getName() != null && !team.getName().isEmpty()
                    ? team.getName().substring(0, 1).toUpperCase()
                    : "?";
            sbTeam.setPrefix(truncate(color.toString() + initial + " ", 16));
            sbTeam.setSuffix("");

            Set<String> members = new HashSet<>();
            for (Player member : team.getMembers()) {
                String name = member.getName();
                scoreboard.addPlayerToTeam(name, teamKey);
                members.add(name);
            }
            bwTeams.put(team.getName(), sbTeam);
            teamMembers.put(team.getName(), members);
            packetSink.accept(new PacketPlayOutScoreboardTeam(sbTeam, 0));
        }

        if (recordSidebar) {
            sidebarObjective = scoreboard.registerObjective(OBJECTIVE_NAME, IScoreboardCriteria.b);
            sidebarObjective.setDisplayName(truncate(ChatColor.YELLOW.toString() + ChatColor.BOLD + "BED WARS", 32));
            packetSink.accept(new PacketPlayOutScoreboardObjective(sidebarObjective, 0));
            packetSink.accept(new PacketPlayOutScoreboardDisplayObjective(1, sidebarObjective));

            for (int i = 0; i < LINE_ENTRIES.length; i++) {
                ScoreboardTeam lt = scoreboard.createTeam("bw_l_" + i);
                scoreboard.addPlayerToTeam(LINE_ENTRIES[i], lt.getName());
                lt.setPrefix("");
                lt.setSuffix("");
                lineTeams[i] = lt;
                packetSink.accept(new PacketPlayOutScoreboardTeam(lt, 0));
            }
            updateSidebar(elapsedMs);
        }
    }

    /**
     * 差量同步新增/重连的队伍成员与可选侧边栏。
     */
    public void tickSecond(long elapsedMs) {
        syncTeamMembers();
        if (recordSidebar && sidebarObjective != null) {
            updateSidebar(elapsedMs);
        }
    }

    public void syncTeamMembers() {
        for (ITeam team : arena.getTeams()) {
            ScoreboardTeam sbTeam = bwTeams.get(team.getName());
            Set<String> tracked = teamMembers.get(team.getName());
            if (sbTeam == null || tracked == null) {
                continue;
            }
            List<String> added = null;
            for (Player member : team.getMembers()) {
                if (tracked.add(member.getName())) {
                    scoreboard.addPlayerToTeam(member.getName(), sbTeam.getName());
                    if (added == null) {
                        added = new ArrayList<>();
                    }
                    added.add(member.getName());
                }
            }
            if (added != null) {
                packetSink.accept(new PacketPlayOutScoreboardTeam(sbTeam, added, 3));
            }
        }
    }

    private void updateSidebar(long elapsedMs) {
        List<String> lines = buildSidebarLines(elapsedMs);
        int count = Math.min(lines.size(), LINE_ENTRIES.length);

        for (int i = 0; i < count; i++) {
            String text = lines.get(i);
            int scoreValue = count - i;
            if (!text.equals(lastLines[i])) {
                lastLines[i] = text;
                String[] parts = splitPrefixSuffix(text);
                lineTeams[i].setPrefix(parts[0]);
                lineTeams[i].setSuffix(parts[1]);
                packetSink.accept(new PacketPlayOutScoreboardTeam(lineTeams[i], 2));
            }
            if (i >= activeLineCount || count != activeLineCount) {
                ScoreboardScore score = scoreboard.getPlayerScoreForObjective(LINE_ENTRIES[i], sidebarObjective);
                score.setScore(scoreValue);
                packetSink.accept(new PacketPlayOutScoreboardScore(score));
            }
        }

        for (int i = count; i < activeLineCount; i++) {
            lastLines[i] = null;
            packetSink.accept(new PacketPlayOutScoreboardScore(LINE_ENTRIES[i], sidebarObjective));
        }
        activeLineCount = count;
    }

    private List<String> buildSidebarLines(long elapsedMs) {
        List<String> lines = new ArrayList<>(15);
        long totalSec = Math.max(0L, elapsedMs / 1000L);
        String timeStr = String.format("%02d:%02d", totalSec / 60L, totalSec % 60L);

        lines.add(ChatColor.GRAY + truncate(arena.getDisplayName(), 16) + " " + ChatColor.DARK_GRAY + timeStr);
        lines.add(" ");

        NextEvent nextEvent = arena.getNextEvent();
        if (nextEvent != null) {
            lines.add(ChatColor.WHITE + formatNextEvent(nextEvent));
            int countdown = getNextEventCountdownSeconds();
            if (countdown >= 0) {
                lines.add(ChatColor.GREEN + String.format("%02d:%02d", countdown / 60, countdown % 60));
            }
            lines.add("  ");
        }

        for (ITeam team : arena.getTeams()) {
            if (lines.size() >= LINE_ENTRIES.length) {
                break;
            }
            ChatColor color = team.getColor() != null ? team.getColor().chat() : ChatColor.WHITE;
            String initial = team.getName() != null && !team.getName().isEmpty()
                    ? team.getName().substring(0, 1).toUpperCase()
                    : "?";
            String status;
            if (!team.isBedDestroyed()) {
                status = ChatColor.GREEN + "✔";
            } else if (!team.getMembers().isEmpty()) {
                status = ChatColor.YELLOW.toString() + team.getMembers().size();
            } else {
                status = ChatColor.RED + "✗";
            }
            String label = truncate(team.getName(), 10);
            lines.add(color.toString() + ChatColor.BOLD + initial + " " + ChatColor.WHITE + label + ": " + status);
        }

        if (lines.isEmpty()) {
            return Collections.singletonList(ChatColor.GRAY + "Spectator Replay");
        }
        return lines;
    }

    private int getNextEventCountdownSeconds() {
        if (arena.getPlayingTask() == null || arena.getNextEvent() == null) {
            return -1;
        }
        switch (arena.getNextEvent()) {
            case DIAMOND_GENERATOR_TIER_II:
            case DIAMOND_GENERATOR_TIER_III:
                return arena.getUpgradeDiamondsCount();
            case EMERALD_GENERATOR_TIER_II:
            case EMERALD_GENERATOR_TIER_III:
                return arena.getUpgradeEmeraldsCount();
            case BEDS_DESTROY:
                return arena.getPlayingTask().getBedsDestroyCountdown();
            case ENDER_DRAGON:
                return arena.getPlayingTask().getDragonSpawnCountdown();
            case GAME_END:
                return arena.getPlayingTask().getGameEndCountdown();
            default:
                return -1;
        }
    }

    private static String formatNextEvent(NextEvent event) {
        switch (event) {
            case DIAMOND_GENERATOR_TIER_II:
                return "Diamond II";
            case DIAMOND_GENERATOR_TIER_III:
                return "Diamond III";
            case EMERALD_GENERATOR_TIER_II:
                return "Emerald II";
            case EMERALD_GENERATOR_TIER_III:
                return "Emerald III";
            case BEDS_DESTROY:
                return "Bed Gone";
            case ENDER_DRAGON:
                return "Sudden Death";
            case GAME_END:
                return "Game End";
            default:
                return event.name();
        }
    }

    /**
     * 将一行 32 字符以内文本安全拆分为 1.8 协议兼容的 prefix(<=16) 与 suffix(<=16)，同时延续末尾颜色代码。
     */
    private static String[] splitPrefixSuffix(String text) {
        if (text == null) {
            return new String[]{"", ""};
        }
        if (text.length() <= 16) {
            return new String[]{text, ""};
        }
        int split = 16;
        if (text.charAt(15) == ChatColor.COLOR_CHAR) {
            split = 15;
        }
        String prefix = text.substring(0, split);
        String colors = ChatColor.getLastColors(prefix);
        String remainder = colors + text.substring(split);
        String suffix = truncate(remainder, 16);
        return new String[]{prefix, suffix};
    }

    private static String truncate(String s, int maxLen) {
        if (s == null) {
            return "";
        }
        if (s.length() <= maxLen) {
            return s;
        }
        String cut = s.substring(0, maxLen);
        if (cut.endsWith(String.valueOf(ChatColor.COLOR_CHAR))) {
            cut = cut.substring(0, cut.length() - 1);
        }
        return cut;
    }
}
