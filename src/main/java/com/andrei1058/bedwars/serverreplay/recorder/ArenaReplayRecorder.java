package com.andrei1058.bedwars.serverreplay.recorder;

import com.andrei1058.bedwars.api.arena.IArena;
import com.andrei1058.bedwars.api.arena.generator.IGenerator;
import com.andrei1058.bedwars.api.arena.team.ITeam;
import com.andrei1058.bedwars.serverreplay.config.ReplayPluginConfig;
import com.andrei1058.bedwars.serverreplay.io.McprAsyncWriter;
import com.andrei1058.bedwars.serverreplay.io.McprMetaData;
import com.andrei1058.bedwars.serverreplay.io.ReplayMarker;
import com.andrei1058.bedwars.serverreplay.nms.ArenaBroadcastTap;
import com.andrei1058.bedwars.serverreplay.nms.ArenaWorldAccess;
import com.andrei1058.bedwars.serverreplay.nms.EntityTrackerBridge;
import com.andrei1058.bedwars.serverreplay.nms.PacketSerializer18;
import com.andrei1058.bedwars.serverreplay.nms.ReplayCameraEntity;
import com.mojang.authlib.GameProfile;
import net.minecraft.server.v1_8_R3.BlockPosition;
import net.minecraft.server.v1_8_R3.Chunk;
import net.minecraft.server.v1_8_R3.Entity;
import net.minecraft.server.v1_8_R3.EntityArmorStand;
import net.minecraft.server.v1_8_R3.EntityPlayer;
import net.minecraft.server.v1_8_R3.EntityTrackerEntry;
import net.minecraft.server.v1_8_R3.EnumProtocol;
import net.minecraft.server.v1_8_R3.MinecraftServer;
import net.minecraft.server.v1_8_R3.Packet;
import net.minecraft.server.v1_8_R3.PacketLoginOutSuccess;
import net.minecraft.server.v1_8_R3.PacketPlayOutAbilities;
import net.minecraft.server.v1_8_R3.PacketPlayOutBlockBreakAnimation;
import net.minecraft.server.v1_8_R3.PacketPlayOutBlockChange;
import net.minecraft.server.v1_8_R3.PacketPlayOutEntityDestroy;
import net.minecraft.server.v1_8_R3.PacketPlayOutLogin;
import net.minecraft.server.v1_8_R3.PacketPlayOutMapChunk;
import net.minecraft.server.v1_8_R3.PacketPlayOutMultiBlockChange;
import net.minecraft.server.v1_8_R3.PacketPlayOutNamedSoundEffect;
import net.minecraft.server.v1_8_R3.PacketPlayOutPlayerInfo;
import net.minecraft.server.v1_8_R3.PacketPlayOutPosition;
import net.minecraft.server.v1_8_R3.PacketPlayOutServerDifficulty;
import net.minecraft.server.v1_8_R3.PacketPlayOutSpawnPosition;
import net.minecraft.server.v1_8_R3.PacketPlayOutUpdateTime;
import net.minecraft.server.v1_8_R3.PacketPlayOutWorldEvent;
import net.minecraft.server.v1_8_R3.PlayerAbilities;
import net.minecraft.server.v1_8_R3.TileEntity;
import net.minecraft.server.v1_8_R3.WorldServer;
import net.minecraft.server.v1_8_R3.WorldSettings;
import org.bukkit.Location;
import org.bukkit.World;
import org.bukkit.craftbukkit.v1_8_R3.CraftChunk;
import org.bukkit.craftbukkit.v1_8_R3.CraftWorld;
import org.bukkit.craftbukkit.v1_8_R3.entity.CraftPlayer;
import org.bukkit.entity.Player;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.time.LocalDateTime;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.HashSet;
import java.util.Iterator;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.logging.Level;
import java.util.logging.Logger;

/**
 * 单局 BedWars 全局旁观者视角录制器：模拟虚拟旁观观察者捕获整张地图区块、全图实体与广播事件并写入 .mcpr。
 */
public final class ArenaReplayRecorder implements ArenaWorldAccess.Callback {

    private static final DateTimeFormatter FILE_DATE_FMT = DateTimeFormatter.ofPattern("yyyy-MM-dd_HH-mm-ss");
    private static final GameProfile CAMERA_PROFILE = new GameProfile(
            UUID.nameUUIDFromBytes("HMO-Bedwars-ServerReplay-Camera".getBytes(StandardCharsets.UTF_8)),
            "ReplayCamera"
    );

    private final Logger logger;
    private final ReplayPluginConfig config;
    private final String pluginVersion;
    private final IArena arena;
    private final World bukkitWorld;
    private final WorldServer worldServer;
    private final String arenaName;
    private final String worldName;

    private final McprAsyncWriter writer;
    private final ReplayCameraEntity cameraEntity;
    private final ArenaWorldAccess worldAccess;
    private final ArenaBroadcastTap broadcastTap;
    private final SpectatorScoreboardSynth scoreboardSynth;
    private final ArenaHologramFilter hologramFilter;

    private volatile long startTimeMillis;
    private final AtomicBoolean stopped = new AtomicBoolean(false);
    private volatile boolean restartingPhase = false;

    private final Set<Long> sentChunks = new HashSet<>();
    private final Set<Integer> spawnedEntityIds = new HashSet<>();
    private final Set<Integer> hiddenSpectatorEntityIds = new HashSet<>();
    private final Set<UUID> knownPlayerInfos = new HashSet<>();
    private final Set<Integer> pendingTrackEntityIds = new LinkedHashSet<>();
    private final Map<Long, Set<BlockPosition>> dirtyBlocksByChunk = new LinkedHashMap<>();

    private int tickCounter = 0;

    public ArenaReplayRecorder(
            Logger logger,
            ReplayPluginConfig config,
            String pluginVersion,
            IArena arena
    ) throws IOException {
        this.logger = logger;
        this.config = config;
        this.pluginVersion = pluginVersion;
        this.arena = arena;
        this.bukkitWorld = arena.getWorld();
        if (!(bukkitWorld instanceof CraftWorld)) {
            throw new IllegalStateException("竞技场世界非 CraftWorld: " + arena.getWorldName());
        }
        this.worldServer = ((CraftWorld) bukkitWorld).getHandle();
        this.arenaName = arena.getArenaName();
        this.worldName = arena.getWorldName();
        this.startTimeMillis = System.currentTimeMillis();

        String dateStr = LocalDateTime.now().format(FILE_DATE_FMT);
        String safeArena = sanitizeFileSegment(arenaName);
        String safeDisplay = sanitizeFileSegment(arena.getDisplayName());
        String safeGroup = sanitizeFileSegment(arena.getGroup());

        String baseName = config.getFileNamePattern()
                .replace("{date}", dateStr)
                .replace("{arena}", safeArena)
                .replace("{display}", safeDisplay)
                .replace("{group}", safeGroup);
        baseName = sanitizeFileSegment(baseName);

        String stagingId = dateStr + "_" + safeArena + "_" + UUID.randomUUID().toString().substring(0, 6);
        Path stagingDir = config.getStagingDir().resolve(stagingId);
        Path outputPath = config.getRecordingsDir().resolve(safeArena).resolve(baseName + ".mcpr");

        McprMetaData meta = new McprMetaData(
                config.getServerName(),
                config.getServerName() + " - " + arena.getDisplayName(),
                config.getMcVersion(),
                "HMO-Bedwars-ServerReplay v" + pluginVersion,
                startTimeMillis
        );

        Map<String, Object> extraMeta = new LinkedHashMap<>();
        extraMeta.put("arenaName", arenaName);
        extraMeta.put("displayName", arena.getDisplayName());
        extraMeta.put("worldName", worldName);
        extraMeta.put("group", arena.getGroup());
        extraMeta.put("startTimeMillis", startTimeMillis);
        extraMeta.put("pluginVersion", pluginVersion);

        this.writer = new McprAsyncWriter(logger, stagingDir, outputPath, meta, extraMeta);
        this.cameraEntity = new ReplayCameraEntity(
                MinecraftServer.getServer(),
                worldServer,
                CAMERA_PROFILE,
                this::recordPlayPacket,
                this::onTrackerRemoveEntity
        );
        this.worldAccess = new ArenaWorldAccess(worldServer, this);
        this.broadcastTap = new ArenaBroadcastTap(config, this::writeEncodedPayload);
        this.scoreboardSynth = new SpectatorScoreboardSynth(arena, config.isRecordSidebar(), this::recordPlayPacket);
        this.hologramFilter = new ArenaHologramFilter(arena, config);

        // 对齐录像起始时间为首帧写入瞬间，确保首包时间戳从 0ms 起步。
        this.startTimeMillis = System.currentTimeMillis();
        initializeRecording();
    }

    /**
     * 必须在主线程调用：写入 LOGIN->PLAY 初始化序列、全图区块快照、队伍配色与初始实体并挂载捕获钩子。
     */
    private void initializeRecording() {
        Location cameraLoc = resolveInitialCameraLocation();
        cameraEntity.setLocation(cameraLoc.getX(), cameraLoc.getY(), cameraLoc.getZ(), cameraLoc.getYaw(), cameraLoc.getPitch());

        // 1. ReplayMod fileFormatVersion=14 首包为 LOGIN 状态的 PacketLoginOutSuccess，随后切换为 PLAY。
        recordLoginPacket(new PacketLoginOutSuccess(CAMERA_PROFILE));

        // 2. PLAY 初始世界环境与全局旁观者定位。
        recordPlayPacket(new PacketPlayOutLogin(
                cameraEntity.getId(),
                WorldSettings.EnumGamemode.SPECTATOR,
                worldServer.getWorldData().isHardcore(),
                0,
                worldServer.getDifficulty(),
                MinecraftServer.getServer().getPlayerList().getMaxPlayers(),
                worldServer.getWorldData().getType(),
                false
        ));
        recordPlayPacket(new PacketPlayOutServerDifficulty(
                worldServer.getDifficulty(),
                worldServer.getWorldData().isDifficultyLocked()
        ));
        recordPlayPacket(new PacketPlayOutSpawnPosition(new BlockPosition(
                cameraLoc.getBlockX(), cameraLoc.getBlockY(), cameraLoc.getBlockZ()
        )));

        PlayerAbilities abilities = new PlayerAbilities();
        abilities.isInvulnerable = true;
        abilities.isFlying = true;
        abilities.canFly = true;
        abilities.canInstantlyBuild = false;
        PacketPlayOutAbilities abilitiesPacket = new PacketPlayOutAbilities(abilities);
        abilitiesPacket.a(0.05F);
        recordPlayPacket(abilitiesPacket);

        recordPlayPacket(new PacketPlayOutPosition(
                cameraLoc.getX(),
                cameraLoc.getY(),
                cameraLoc.getZ(),
                cameraLoc.getYaw(),
                cameraLoc.getPitch(),
                Collections.emptySet()
        ));

        sendWorldTime();

        // 3. 中立旁观者队伍着色与可选侧边栏。
        scoreboardSynth.initialize(0L);

        // 4. 登记所有当前局内玩家的 Tab / 皮肤信息。
        for (Player p : collectArenaPlayers()) {
            ensurePlayerInfoRecorded(p);
        }

        // 5. 计算并下发整张竞技场区块快照（永不发送卸载包，避免客户端闪烁或视距截断）。
        sendInitialArenaChunks(cameraLoc);

        // 6. 刷新多语言全息字过滤表，挂载全局 IWorldAccess，并对当前世界所有实体注入虚拟观察者并下发初始生成序列。
        hologramFilter.refresh();
        worldAccess.attach();
        for (EntityTrackerEntry entry : EntityTrackerBridge.snapshotEntries(worldServer)) {
            if (entry.tracker != null) {
                trackAndSpawnEntity(entry);
            }
        }

        // 7. 为当前在线玩家挂载只读去重 Netty 监听器。
        for (Player p : arena.getPlayers()) {
            broadcastTap.attachPlayer(p, false);
        }
        for (Player p : arena.getSpectators()) {
            broadcastTap.attachPlayer(p, true);
        }

        // 8. 写入开局书签。
        addMarker("Match Start", cameraLoc);
    }

    /**
     * 每 tick 由 ReplayManager 在主线程驱动：刷新脏方块、处理延迟追踪实体、同步旁观显隐与侧边栏。
     */
    public void tick() {
        if (stopped.get()) {
            return;
        }
        tickCounter++;

        // 处理延迟追踪的实体（包含延后 1 tick 以等待全息字注册完毕的 ArmorStand）。
        boolean refreshHolos = !pendingTrackEntityIds.isEmpty() || (tickCounter % 20 == 0);
        if (refreshHolos) {
            hologramFilter.refresh();
            pruneHiddenHolograms();
        }
        if (!pendingTrackEntityIds.isEmpty()) {
            Iterator<Integer> it = pendingTrackEntityIds.iterator();
            while (it.hasNext()) {
                int id = it.next();
                it.remove();
                EntityTrackerEntry entry = EntityTrackerBridge.getEntry(worldServer, id);
                if (entry != null) {
                    trackAndSpawnEntity(entry);
                }
            }
        }

        flushDirtyBlocks();

        if (config.isHideSpectators()) {
            syncSpectatorVisibility();
        }

        if (tickCounter % 20 == 0) {
            scoreboardSynth.tickSecond(getElapsedMillis());
            if (config.getFixedDaylightCycle() < 0) {
                sendWorldTime();
            }
        }
    }

    public boolean isOverLimits() {
        long maxDur = config.getMaxDurationMillis();
        if (maxDur > 0L && getElapsedMillis() >= maxDur) {
            return true;
        }
        long maxBytes = config.getMaxRawSizeBytes();
        return maxBytes > 0L && writer.getRawBytesWritten() >= maxBytes;
    }

    public String getLimitReason() {
        long maxDur = config.getMaxDurationMillis();
        if (maxDur > 0L && getElapsedMillis() >= maxDur) {
            return "达到最大录制时长上限";
        }
        long maxBytes = config.getMaxRawSizeBytes();
        if (maxBytes > 0L && writer.getRawBytesWritten() >= maxBytes) {
            return "达到最大原始体积上限";
        }
        return null;
    }

    /**
     * 当竞技场新加载区块时即时补发，覆盖玩家向地图外搭桥的情况。
     */
    public void onChunkLoaded(org.bukkit.Chunk bukkitChunk) {
        if (stopped.get() || !(bukkitChunk instanceof CraftChunk)) {
            return;
        }
        Chunk nmsChunk = ((CraftChunk) bukkitChunk).getHandle();
        sendChunkIfNeeded(nmsChunk);
    }

    public void onPlayerEnteredArena(Player player, boolean spectator) {
        if (stopped.get() || player == null) {
            return;
        }
        ensurePlayerInfoRecorded(player);
        broadcastTap.attachPlayer(player, spectator);
        scoreboardSynth.syncTeamMembers();
        if (config.isHideSpectators()) {
            syncSpectatorVisibility();
        }
    }

    public void onPlayerLeftArena(Player player) {
        if (stopped.get() || player == null) {
            return;
        }
        broadcastTap.detachPlayer(player);
        if (player instanceof CraftPlayer) {
            EntityPlayer ep = ((CraftPlayer) player).getHandle();
            if (ep != null && spawnedEntityIds.remove(ep.getId())) {
                EntityTrackerEntry entry = EntityTrackerBridge.getEntry(worldServer, ep.getId());
                if (entry != null) {
                    EntityTrackerBridge.removeViewer(entry, cameraEntity);
                }
                recordPlayPacket(new PacketPlayOutEntityDestroy(ep.getId()));
            }
            if (ep != null) {
                hiddenSpectatorEntityIds.remove(ep.getId());
            }
        }
    }

    public void markRestartingPhase() {
        this.restartingPhase = true;
    }

    public boolean isRestartingPhase() {
        return restartingPhase;
    }

    public void addMarker(String name, Location loc) {
        if (stopped.get() || !config.isRecordMarkers() || name == null || name.isEmpty()) {
            return;
        }
        Location target = (loc != null) ? loc : resolveInitialCameraLocation();
        writer.addMarker(new ReplayMarker(
                getElapsedMillisInt(),
                name,
                target.getX(),
                target.getY(),
                target.getZ(),
                target.getYaw(),
                target.getPitch()
        ));
    }

    public void putExtraMeta(String key, Object value) {
        if (!stopped.get()) {
            writer.putExtraMeta(key, value);
        }
    }

    /**
     * 必须在主线程调用：解除所有世界与玩家钩子并启动异步封口打包。
     */
    public CompletableFuture<McprAsyncWriter.CloseResult> stop(boolean save) {
        if (stopped.get()) {
            return CompletableFuture.completedFuture(McprAsyncWriter.CloseResult.alreadyClosed(writer.getOutputMcprPath()));
        }

        // 先在 stopped 置位前刷新最后一 tick 的脏方块，保证画面完整收尾。
        try {
            flushDirtyBlocks();
        } catch (Exception ignored) {
        }

        if (!stopped.compareAndSet(false, true)) {
            return CompletableFuture.completedFuture(McprAsyncWriter.CloseResult.alreadyClosed(writer.getOutputMcprPath()));
        }

        broadcastTap.detachAll();
        worldAccess.detach();
        EntityTrackerBridge.detachFromAll(worldServer, cameraEntity);

        dirtyBlocksByChunk.clear();
        pendingTrackEntityIds.clear();
        spawnedEntityIds.clear();
        hiddenSpectatorEntityIds.clear();

        return writer.close(getElapsedMillisInt(), save);
    }

    // ==================== ArenaWorldAccess.Callback ====================

    @Override
    public void onBlockChanged(BlockPosition pos) {
        if (stopped.get()) {
            return;
        }
        long chunkKey = chunkKey(pos.getX() >> 4, pos.getZ() >> 4);
        dirtyBlocksByChunk.computeIfAbsent(chunkKey, k -> new LinkedHashSet<>()).add(pos);
    }

    @Override
    public void onEntityAdded(Entity entity) {
        if (stopped.get() || entity == cameraEntity) {
            return;
        }
        if (entity instanceof EntityArmorStand) {
            // BedWars 会先 spawnEntity 再写入 ShopHolo/IGenHolo/BedHolo 并设置隐身与标题，延后到 tick 末统一判定可避免非目标语言闪帧。
            pendingTrackEntityIds.add(entity.getId());
            return;
        }
        EntityTrackerEntry entry = EntityTrackerBridge.getEntry(worldServer, entity.getId());
        if (entry != null) {
            trackAndSpawnEntity(entry);
        } else {
            pendingTrackEntityIds.add(entity.getId());
        }
    }

    @Override
    public void onEntityRemoved(Entity entity) {
        if (stopped.get() || entity == null || entity == cameraEntity) {
            return;
        }
        int id = entity.getId();
        pendingTrackEntityIds.remove(id);
        hiddenSpectatorEntityIds.remove(id);
        if (spawnedEntityIds.remove(id)) {
            recordPlayPacket(new PacketPlayOutEntityDestroy(id));
        }
    }

    @Override
    public void onBlockBreakProgress(PacketPlayOutBlockBreakAnimation packet) {
        recordPlayPacket(packet);
    }

    @Override
    public void onWorldEvent(PacketPlayOutWorldEvent packet) {
        recordPlayPacket(packet);
    }

    @Override
    public void onWorldSound(PacketPlayOutNamedSoundEffect packet) {
        broadcastTap.recordDedupedSound(packet);
    }

    // ==================== 内部核心逻辑 ====================

    private void onTrackerRemoveEntity(Entity entity) {
        if (stopped.get() || entity == null) {
            return;
        }
        int id = entity.getId();
        EntityTrackerEntry entry = EntityTrackerBridge.getEntry(worldServer, id);
        if (entry == null) {
            // EntityTracker.untrackEntity 会先从 trackedEntities 移除再调 entry.a()，说明实体已真正销毁。
            hiddenSpectatorEntityIds.remove(id);
            if (spawnedEntityIds.remove(id)) {
                recordPlayPacket(new PacketPlayOutEntityDestroy(id));
            }
            return;
        }
        // 条目仍在 trackedEntities 中，说明只是 updatePlayer 触发的距离剔除，立即重新挂回以维持全图视野。
        if (!hiddenSpectatorEntityIds.contains(id) && !hologramFilter.isHiddenId(id)) {
            EntityTrackerBridge.addViewer(entry, cameraEntity);
        }
    }

    private void trackAndSpawnEntity(EntityTrackerEntry entry) {
        Entity entity = entry.tracker;
        if (entity == null || entity.dead || entity == cameraEntity) {
            return;
        }
        int id = entity.getId();
        if (hologramFilter.shouldHide(entity)) {
            EntityTrackerBridge.removeViewer(entry, cameraEntity);
            if (spawnedEntityIds.remove(id)) {
                recordPlayPacket(new PacketPlayOutEntityDestroy(id));
            }
            return;
        }
        if (entity instanceof EntityPlayer) {
            EntityPlayer ep = (EntityPlayer) entity;
            Player bukkitPlayer = ep.getBukkitEntity();
            ensurePlayerInfoRecorded(bukkitPlayer);
            if (shouldHideSpectator(bukkitPlayer)) {
                hiddenSpectatorEntityIds.add(id);
                EntityTrackerBridge.removeViewer(entry, cameraEntity);
                if (spawnedEntityIds.remove(id)) {
                    recordPlayPacket(new PacketPlayOutEntityDestroy(id));
                }
                return;
            }
            hiddenSpectatorEntityIds.remove(id);
        }

        EntityTrackerBridge.addViewer(entry, cameraEntity);
        if (spawnedEntityIds.add(id)) {
            EntityTrackerBridge.emitInitialSpawnPackets(entry, this::recordPlayPacket);
        }
    }

    private void pruneHiddenHolograms() {
        if (hologramFilter.getHiddenEntityIds().isEmpty() || spawnedEntityIds.isEmpty()) {
            return;
        }
        for (int hiddenId : hologramFilter.getHiddenEntityIds()) {
            if (spawnedEntityIds.remove(hiddenId)) {
                EntityTrackerEntry entry = EntityTrackerBridge.getEntry(worldServer, hiddenId);
                if (entry != null) {
                    EntityTrackerBridge.removeViewer(entry, cameraEntity);
                }
                recordPlayPacket(new PacketPlayOutEntityDestroy(hiddenId));
            }
        }
    }

    private void syncSpectatorVisibility() {
        for (Player p : collectArenaPlayers()) {
            if (!(p instanceof CraftPlayer)) {
                continue;
            }
            EntityPlayer ep = ((CraftPlayer) p).getHandle();
            if (ep == null || ep.world != worldServer) {
                continue;
            }
            int id = ep.getId();
            boolean hide = shouldHideSpectator(p);
            broadcastTap.updateSpectatorFlag(p.getUniqueId(), hide);

            if (hide) {
                if (hiddenSpectatorEntityIds.add(id)) {
                    EntityTrackerEntry entry = EntityTrackerBridge.getEntry(worldServer, id);
                    if (entry != null) {
                        EntityTrackerBridge.removeViewer(entry, cameraEntity);
                    }
                    if (spawnedEntityIds.remove(id)) {
                        recordPlayPacket(new PacketPlayOutEntityDestroy(id));
                    }
                }
            } else if (hiddenSpectatorEntityIds.remove(id) || !spawnedEntityIds.contains(id)) {
                EntityTrackerEntry entry = EntityTrackerBridge.getEntry(worldServer, id);
                if (entry != null) {
                    trackAndSpawnEntity(entry);
                }
            }
        }
    }

    private boolean shouldHideSpectator(Player player) {
        if (!config.isHideSpectators() || player == null) {
            return false;
        }
        return arena.isSpectator(player) || arena.isReSpawning(player);
    }

    private void ensurePlayerInfoRecorded(Player player) {
        if (!(player instanceof CraftPlayer)) {
            return;
        }
        EntityPlayer ep = ((CraftPlayer) player).getHandle();
        if (ep == null) {
            return;
        }
        UUID uuid = player.getUniqueId();
        writer.addPlayerUuid(uuid);
        if (knownPlayerInfos.add(uuid)) {
            recordPlayPacket(new PacketPlayOutPlayerInfo(PacketPlayOutPlayerInfo.EnumPlayerInfoAction.ADD_PLAYER, ep));
        }
    }

    private void flushDirtyBlocks() {
        if (dirtyBlocksByChunk.isEmpty()) {
            return;
        }
        for (Map.Entry<Long, Set<BlockPosition>> entry : dirtyBlocksByChunk.entrySet()) {
            long key = entry.getKey();
            int cx = (int) (key >> 32);
            int cz = (int) key;
            if (!bukkitWorld.isChunkLoaded(cx, cz)) {
                continue;
            }
            Chunk nmsChunk = worldServer.getChunkAt(cx, cz);
            if (!sentChunks.contains(key)) {
                // 尚未发送过该区块，直接发送完整区块快照即可包含最新方块。
                sendChunkIfNeeded(nmsChunk);
                continue;
            }

            Set<BlockPosition> positions = entry.getValue();
            if (positions.size() == 1) {
                BlockPosition pos = positions.iterator().next();
                recordPlayPacket(new PacketPlayOutBlockChange(worldServer, pos));
                emitTileEntityUpdateIfPresent(pos);
            } else if (positions.size() > 1) {
                short[] packed = new short[positions.size()];
                int i = 0;
                for (BlockPosition pos : positions) {
                    packed[i++] = (short) (((pos.getX() & 15) << 12) | ((pos.getZ() & 15) << 8) | (pos.getY() & 255));
                }
                recordPlayPacket(new PacketPlayOutMultiBlockChange(packed.length, packed, nmsChunk));
                for (BlockPosition pos : positions) {
                    emitTileEntityUpdateIfPresent(pos);
                }
            }
        }
        dirtyBlocksByChunk.clear();
    }

    private void emitTileEntityUpdateIfPresent(BlockPosition pos) {
        TileEntity tile = worldServer.getTileEntity(pos);
        if (tile != null) {
            Packet<?> updatePacket = tile.getUpdatePacket();
            if (updatePacket != null) {
                recordPlayPacket(updatePacket);
            }
        }
    }

    private void sendInitialArenaChunks(Location cameraLoc) {
        int minCx = Integer.MAX_VALUE;
        int maxCx = Integer.MIN_VALUE;
        int minCz = Integer.MAX_VALUE;
        int maxCz = Integer.MIN_VALUE;

        List<Location> points = collectArenaKeyLocations(cameraLoc);
        for (Location loc : points) {
            if (loc == null) {
                continue;
            }
            int cx = loc.getBlockX() >> 4;
            int cz = loc.getBlockZ() >> 4;
            if (cx < minCx) minCx = cx;
            if (cx > maxCx) maxCx = cx;
            if (cz < minCz) minCz = cz;
            if (cz > maxCz) maxCz = cz;
        }

        int centerCx = cameraLoc.getBlockX() >> 4;
        int centerCz = cameraLoc.getBlockZ() >> 4;
        if (minCx > maxCx) {
            minCx = maxCx = centerCx;
            minCz = maxCz = centerCz;
        } else {
            centerCx = (minCx + maxCx) / 2;
            centerCz = (minCz + maxCz) / 2;
        }

        int pad = config.getChunkPadding();
        int maxRad = config.getMaxChunkRadius();
        minCx = Math.max(centerCx - maxRad, minCx - pad);
        maxCx = Math.min(centerCx + maxRad, maxCx + pad);
        minCz = Math.max(centerCz - maxRad, minCz - pad);
        maxCz = Math.min(centerCz + maxRad, maxCz + pad);

        // 先发送所有已加载区块，再补齐包围盒内未加载区块，确保整张竞技场零缺块。
        for (org.bukkit.Chunk loaded : bukkitWorld.getLoadedChunks()) {
            int cx = loaded.getX();
            int cz = loaded.getZ();
            if (Math.abs(cx - centerCx) <= maxRad && Math.abs(cz - centerCz) <= maxRad && loaded instanceof CraftChunk) {
                sendChunkIfNeeded(((CraftChunk) loaded).getHandle());
            }
        }

        for (int cx = minCx; cx <= maxCx; cx++) {
            for (int cz = minCz; cz <= maxCz; cz++) {
                long key = chunkKey(cx, cz);
                if (sentChunks.contains(key)) {
                    continue;
                }
                Chunk nmsChunk = worldServer.getChunkAt(cx, cz);
                sendChunkIfNeeded(nmsChunk);
            }
        }
    }

    private void sendChunkIfNeeded(Chunk nmsChunk) {
        if (nmsChunk == null || !hasNonEmptySection(nmsChunk)) {
            // 1.8.8 中 groundUp=true 且 bitmask=0 会被客户端当成卸载区块；纯虚空区块延后至首次出现方块时再发送。
            return;
        }
        long key = chunkKey(nmsChunk.locX, nmsChunk.locZ);
        if (!sentChunks.add(key)) {
            return;
        }
        recordPlayPacket(new PacketPlayOutMapChunk(nmsChunk, true, 65535));
        if (nmsChunk.tileEntities != null && !nmsChunk.tileEntities.isEmpty()) {
            for (TileEntity tile : nmsChunk.tileEntities.values()) {
                if (tile != null) {
                    Packet<?> updatePacket = tile.getUpdatePacket();
                    if (updatePacket != null) {
                        recordPlayPacket(updatePacket);
                    }
                }
            }
        }
    }

    private static boolean hasNonEmptySection(Chunk nmsChunk) {
        net.minecraft.server.v1_8_R3.ChunkSection[] sections = nmsChunk.getSections();
        if (sections == null) {
            return false;
        }
        for (net.minecraft.server.v1_8_R3.ChunkSection section : sections) {
            if (section != null && !section.a()) {
                return true;
            }
        }
        return false;
    }

    private List<Location> collectArenaKeyLocations(Location fallback) {
        List<Location> list = new ArrayList<>();
        if (fallback != null) {
            list.add(fallback);
        }
        for (ITeam team : arena.getTeams()) {
            list.add(team.getSpawn());
            list.add(team.getBed());
            list.add(team.getShop());
            list.add(team.getTeamUpgrades());
            if (team.getGenerators() != null) {
                for (IGenerator gen : team.getGenerators()) {
                    if (gen != null) {
                        list.add(gen.getLocation());
                    }
                }
            }
        }
        if (arena.getOreGenerators() != null) {
            for (IGenerator gen : arena.getOreGenerators()) {
                if (gen != null) {
                    list.add(gen.getLocation());
                }
            }
        }
        for (Player p : collectArenaPlayers()) {
            list.add(p.getLocation());
        }
        return list;
    }

    private List<Player> collectArenaPlayers() {
        List<Player> all = new ArrayList<>(arena.getPlayers().size() + arena.getSpectators().size());
        all.addAll(arena.getPlayers());
        all.addAll(arena.getSpectators());
        return all;
    }

    private Location resolveInitialCameraLocation() {
        Location spec = arena.getSpectatorLocation();
        if (spec != null) {
            return spec.clone();
        }
        Location waiting = arena.getWaitingLocation();
        if (waiting != null) {
            return waiting.clone();
        }
        return bukkitWorld.getSpawnLocation().clone().add(0.0, 20.0, 0.0);
    }

    private void sendWorldTime() {
        long fixed = config.getFixedDaylightCycle();
        if (fixed >= 0L) {
            recordPlayPacket(new PacketPlayOutUpdateTime(worldServer.getTime(), fixed, false));
        } else {
            boolean daylight = worldServer.getGameRules().getBoolean("doDaylightCycle");
            recordPlayPacket(new PacketPlayOutUpdateTime(worldServer.getTime(), worldServer.getDayTime(), daylight));
        }
    }

    private void recordLoginPacket(Packet<?> packet) {
        if (stopped.get() || packet == null) {
            return;
        }
        try {
            byte[] encoded = PacketSerializer18.encode(EnumProtocol.LOGIN, packet);
            writeEncodedPayload(encoded);
        } catch (Exception e) {
            logger.log(Level.WARNING, "编码 LOGIN 数据包失败: " + packet.getClass().getSimpleName(), e);
        }
    }

    public void recordPlayPacket(Packet<?> packet) {
        if (stopped.get() || PacketSerializer18.isAlwaysIgnored(packet)) {
            return;
        }
        try {
            byte[] encoded = PacketSerializer18.encode(EnumProtocol.PLAY, packet);
            writeEncodedPayload(encoded);
        } catch (Exception e) {
            logger.log(Level.FINE, "编码 PLAY 数据包失败: " + packet.getClass().getSimpleName(), e);
        }
    }

    private void writeEncodedPayload(byte[] payload) {
        if (stopped.get() || payload == null || payload.length == 0) {
            return;
        }
        writer.writeFrame(getElapsedMillisInt(), payload);
    }

    private static long chunkKey(int cx, int cz) {
        return (((long) cx) << 32) | (cz & 0xffffffffL);
    }

    private static String sanitizeFileSegment(String input) {
        if (input == null || input.trim().isEmpty()) {
            return "arena";
        }
        String cleaned = input.trim().replaceAll("[^a-zA-Z0-9._\\-\\u4e00-\\u9fa5]+", "_");
        return cleaned.isEmpty() ? "arena" : cleaned;
    }

    // ==================== 状态查询 ====================

    public IArena getArena() {
        return arena;
    }

    public String getArenaName() {
        return arenaName;
    }

    public String getWorldName() {
        return worldName;
    }

    public long getElapsedMillis() {
        return Math.max(0L, System.currentTimeMillis() - startTimeMillis);
    }

    public int getElapsedMillisInt() {
        long ms = getElapsedMillis();
        return ms > Integer.MAX_VALUE ? Integer.MAX_VALUE : (int) ms;
    }

    public long getRawBytesWritten() {
        return writer.getRawBytesWritten();
    }

    public long getFramesWritten() {
        return writer.getFramesWritten();
    }

    public int getMarkerCount() {
        return writer.getMarkerCount();
    }

    public int getSentChunkCount() {
        return sentChunks.size();
    }

    public Path getOutputPath() {
        return writer.getOutputMcprPath();
    }

    public boolean isStopped() {
        return stopped.get();
    }
}
