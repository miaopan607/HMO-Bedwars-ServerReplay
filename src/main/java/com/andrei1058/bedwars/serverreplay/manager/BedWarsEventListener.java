package com.andrei1058.bedwars.serverreplay.manager;

import com.andrei1058.bedwars.api.arena.GameState;
import com.andrei1058.bedwars.api.arena.IArena;
import com.andrei1058.bedwars.api.arena.NextEvent;
import com.andrei1058.bedwars.api.arena.team.ITeam;
import com.andrei1058.bedwars.api.events.gameplay.GameEndEvent;
import com.andrei1058.bedwars.api.events.gameplay.GameStateChangeEvent;
import com.andrei1058.bedwars.api.events.gameplay.NextEventChangeEvent;
import com.andrei1058.bedwars.api.events.player.PlayerBedBreakEvent;
import com.andrei1058.bedwars.api.events.player.PlayerJoinArenaEvent;
import com.andrei1058.bedwars.api.events.player.PlayerKillEvent;
import com.andrei1058.bedwars.api.events.player.PlayerLeaveArenaEvent;
import com.andrei1058.bedwars.api.events.player.PlayerReJoinEvent;
import com.andrei1058.bedwars.api.events.player.PlayerReSpawnEvent;
import com.andrei1058.bedwars.api.events.server.ArenaDisableEvent;
import com.andrei1058.bedwars.api.events.server.ArenaRestartEvent;
import com.andrei1058.bedwars.api.events.team.TeamEliminatedEvent;
import com.andrei1058.bedwars.serverreplay.config.ReplayPluginConfig;
import com.andrei1058.bedwars.serverreplay.recorder.ArenaReplayRecorder;
import org.bukkit.Bukkit;
import org.bukkit.Location;
import org.bukkit.entity.Player;
import org.bukkit.event.EventHandler;
import org.bukkit.event.EventPriority;
import org.bukkit.event.Listener;
import org.bukkit.event.player.PlayerQuitEvent;
import org.bukkit.event.world.ChunkLoadEvent;
import org.bukkit.event.world.WorldUnloadEvent;
import org.bukkit.plugin.java.JavaPlugin;

import java.util.ArrayList;
import java.util.List;
import java.util.UUID;

/**
 * 监听 HMO-Bedwars 对局生命周期、关键事件书签与区块加载事件。
 */
public final class BedWarsEventListener implements Listener {

    private final JavaPlugin plugin;
    private final ReplayPluginConfig config;
    private final ReplayManager manager;

    public BedWarsEventListener(JavaPlugin plugin, ReplayPluginConfig config, ReplayManager manager) {
        this.plugin = plugin;
        this.config = config;
        this.manager = manager;
    }

    @EventHandler(priority = EventPriority.MONITOR)
    public void onGameStateChange(GameStateChangeEvent event) {
        IArena arena = event.getArena();
        if (arena == null) {
            return;
        }
        GameState newState = event.getNewState();
        if (newState == GameState.playing) {
            if (config.isEnabled()) {
                manager.startRecording(arena);
            }
        } else if (newState == GameState.restarting) {
            ArenaReplayRecorder recorder = manager.getByWorldName(arena.getWorldName());
            if (recorder != null) {
                recorder.markRestartingPhase();
            }
        }
    }

    @EventHandler(priority = EventPriority.MONITOR)
    public void onGameEnd(GameEndEvent event) {
        IArena arena = event.getArena();
        if (arena == null) {
            return;
        }
        ArenaReplayRecorder recorder = manager.getByWorldName(arena.getWorldName());
        if (recorder == null) {
            return;
        }
        recorder.markRestartingPhase();

        ITeam winner = event.getTeamWinner();
        String winnerName = winner != null ? winner.getName() : "Draw";
        recorder.putExtraMeta("winnerTeam", winnerName);
        recorder.putExtraMeta("winners", uuidsToStrings(event.getWinners()));
        recorder.putExtraMeta("losers", uuidsToStrings(event.getLosers()));

        Location markerLoc = winner != null && winner.getSpawn() != null
                ? winner.getSpawn()
                : arena.getSpectatorLocation();
        recorder.addMarker("Victory: " + winnerName, markerLoc);
    }

    @EventHandler(priority = EventPriority.MONITOR)
    public void onArenaRestart(ArenaRestartEvent event) {
        manager.stopRecording(event.getWorldName(), true, "竞技场重置");
    }

    @EventHandler(priority = EventPriority.MONITOR)
    public void onArenaDisable(ArenaDisableEvent event) {
        manager.stopRecording(event.getWorldName(), true, "竞技场停用");
    }

    @EventHandler(priority = EventPriority.MONITOR)
    public void onWorldUnload(WorldUnloadEvent event) {
        if (event.getWorld() != null) {
            manager.stopRecording(event.getWorld().getName(), true, "世界卸载");
        }
    }

    @EventHandler(priority = EventPriority.MONITOR)
    public void onChunkLoad(ChunkLoadEvent event) {
        if (event.getWorld() == null) {
            return;
        }
        ArenaReplayRecorder recorder = manager.getByWorldName(event.getWorld().getName());
        if (recorder != null) {
            recorder.onChunkLoaded(event.getChunk());
        }
    }

    @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
    public void onPlayerJoinArena(PlayerJoinArenaEvent event) {
        IArena arena = event.getArena();
        if (arena == null) {
            return;
        }
        ArenaReplayRecorder recorder = manager.getByWorldName(arena.getWorldName());
        if (recorder != null) {
            recorder.onPlayerEnteredArena(event.getPlayer(), event.isSpectator());
        }
    }

    @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
    public void onPlayerReJoin(PlayerReJoinEvent event) {
        IArena arena = event.getArena();
        if (arena == null) {
            return;
        }
        ArenaReplayRecorder recorder = manager.getByWorldName(arena.getWorldName());
        if (recorder != null) {
            recorder.onPlayerEnteredArena(event.getPlayer(), false);
        }
    }

    @EventHandler(priority = EventPriority.MONITOR)
    public void onPlayerReSpawn(PlayerReSpawnEvent event) {
        IArena arena = event.getArena();
        if (arena == null) {
            return;
        }
        ArenaReplayRecorder recorder = manager.getByWorldName(arena.getWorldName());
        if (recorder != null) {
            recorder.onPlayerEnteredArena(event.getPlayer(), false);
        }
    }

    @EventHandler(priority = EventPriority.MONITOR)
    public void onPlayerLeaveArena(PlayerLeaveArenaEvent event) {
        IArena arena = event.getArena();
        if (arena == null) {
            return;
        }
        ArenaReplayRecorder recorder = manager.getByWorldName(arena.getWorldName());
        if (recorder == null) {
            return;
        }
        recorder.onPlayerLeftArena(event.getPlayer());

        // 局末结算阶段清场完成后，延迟 2 tick 立即封口打包，避免录制空地图拖尾。
        if (recorder.isRestartingPhase()) {
            String worldName = arena.getWorldName();
            Bukkit.getScheduler().runTaskLater(plugin, () -> {
                ArenaReplayRecorder current = manager.getByWorldName(worldName);
                if (current != null && current.isRestartingPhase()
                        && arena.getPlayers().isEmpty()
                        && arena.getSpectators().isEmpty()) {
                    manager.stopRecording(worldName, true, "对局结算清场");
                }
            }, 2L);
        }
    }

    @EventHandler(priority = EventPriority.MONITOR)
    public void onPlayerQuit(PlayerQuitEvent event) {
        Player player = event.getPlayer();
        if (player == null) {
            return;
        }
        for (ArenaReplayRecorder recorder : manager.getActiveRecorders()) {
            recorder.onPlayerLeftArena(player);
        }
    }

    @EventHandler(priority = EventPriority.MONITOR)
    public void onBedBreak(PlayerBedBreakEvent event) {
        IArena arena = event.getArena();
        if (arena == null) {
            return;
        }
        ArenaReplayRecorder recorder = manager.getByWorldName(arena.getWorldName());
        if (recorder == null) {
            return;
        }
        ITeam victimTeam = event.getVictimTeam();
        String teamName = victimTeam != null ? victimTeam.getName() : "Unknown";
        String breaker = event.getPlayer() != null ? event.getPlayer().getName() : "Unknown";
        Location loc = victimTeam != null && victimTeam.getBed() != null
                ? victimTeam.getBed()
                : (event.getPlayer() != null ? event.getPlayer().getLocation() : arena.getSpectatorLocation());
        recorder.addMarker("Bed Destroyed: " + teamName + " (" + breaker + ")", loc);
    }

    @EventHandler(priority = EventPriority.MONITOR)
    public void onPlayerKill(PlayerKillEvent event) {
        if (!config.isRecordFinalKillMarkers() || event.getCause() == null || !event.getCause().isFinalKill()) {
            return;
        }
        IArena arena = event.getArena();
        if (arena == null) {
            return;
        }
        ArenaReplayRecorder recorder = manager.getByWorldName(arena.getWorldName());
        if (recorder == null) {
            return;
        }
        Player victim = event.getVictim();
        Player killer = event.getKiller();
        String victimName = victim != null ? victim.getName() : "Unknown";
        String title = killer != null
                ? "Final Kill: " + victimName + " by " + killer.getName()
                : "Final Kill: " + victimName;
        Location loc = victim != null ? victim.getLocation() : arena.getSpectatorLocation();
        recorder.addMarker(title, loc);
    }

    @EventHandler(priority = EventPriority.MONITOR)
    public void onTeamEliminated(TeamEliminatedEvent event) {
        IArena arena = event.getArena();
        if (arena == null) {
            return;
        }
        ArenaReplayRecorder recorder = manager.getByWorldName(arena.getWorldName());
        if (recorder == null) {
            return;
        }
        ITeam team = event.getTeam();
        String teamName = team != null ? team.getName() : "Unknown";
        Location loc = team != null && team.getSpawn() != null ? team.getSpawn() : arena.getSpectatorLocation();
        recorder.addMarker("Team Eliminated: " + teamName, loc);
    }

    @EventHandler(priority = EventPriority.MONITOR)
    public void onNextEventChange(NextEventChangeEvent event) {
        IArena arena = event.getArena();
        if (arena == null) {
            return;
        }
        ArenaReplayRecorder recorder = manager.getByWorldName(arena.getWorldName());
        if (recorder == null) {
            return;
        }
        // getOldEvent() 为刚刚发生的阶段事件。
        NextEvent happened = event.getOldEvent();
        if (happened == null) {
            return;
        }
        String label = formatMilestone(happened);
        if (label != null) {
            recorder.addMarker(label, arena.getSpectatorLocation());
        }
    }

    private static String formatMilestone(NextEvent event) {
        switch (event) {
            case DIAMOND_GENERATOR_TIER_II:
                return "Diamond Tier II";
            case DIAMOND_GENERATOR_TIER_III:
                return "Diamond Tier III";
            case EMERALD_GENERATOR_TIER_II:
                return "Emerald Tier II";
            case EMERALD_GENERATOR_TIER_III:
                return "Emerald Tier III";
            case BEDS_DESTROY:
                return "All Beds Destroyed";
            case ENDER_DRAGON:
                return "Sudden Death (Dragons)";
            default:
                return null;
        }
    }

    private static List<String> uuidsToStrings(List<UUID> uuids) {
        if (uuids == null || uuids.isEmpty()) {
            return new ArrayList<>();
        }
        List<String> list = new ArrayList<>(uuids.size());
        for (UUID u : uuids) {
            if (u != null) {
                list.add(u.toString());
            }
        }
        return list;
    }
}
