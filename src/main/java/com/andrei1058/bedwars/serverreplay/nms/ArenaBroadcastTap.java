package com.andrei1058.bedwars.serverreplay.nms;

import com.andrei1058.bedwars.serverreplay.config.ReplayPluginConfig;
import io.netty.channel.Channel;
import io.netty.channel.ChannelHandlerContext;
import io.netty.channel.ChannelOutboundHandlerAdapter;
import io.netty.channel.ChannelPipeline;
import io.netty.channel.ChannelPromise;
import net.minecraft.server.v1_8_R3.EntityPlayer;
import net.minecraft.server.v1_8_R3.EnumProtocol;
import net.minecraft.server.v1_8_R3.NetworkManager;
import net.minecraft.server.v1_8_R3.Packet;
import net.minecraft.server.v1_8_R3.PacketPlayOutBlockAction;
import net.minecraft.server.v1_8_R3.PacketPlayOutChat;
import net.minecraft.server.v1_8_R3.PacketPlayOutExplosion;
import net.minecraft.server.v1_8_R3.PacketPlayOutNamedSoundEffect;
import net.minecraft.server.v1_8_R3.PacketPlayOutTitle;
import net.minecraft.server.v1_8_R3.PacketPlayOutWorldParticles;
import org.bukkit.craftbukkit.v1_8_R3.entity.CraftPlayer;
import org.bukkit.entity.Player;

import java.util.Arrays;
import java.util.Iterator;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;

/**
 * 竞技场玩家 Netty 只读旁路监听器：仅白名单抓取爆炸、粒子、箱子动作、插件音效、聊天与标题并按内容窗口去重。
 */
public final class ArenaBroadcastTap {

    public static final String HANDLER_NAME = "hmo_bw_server_replay_tap";
    private static final long DEDUP_WINDOW_MS = 80L;
    private static final long BROADCAST_CHAT_WINDOW_MS = 180L;
    private static final int MAX_DEDUP_ENTRIES = 512;

    @FunctionalInterface
    public interface EncodedPacketConsumer {
        void accept(byte[] encodedPayload);
    }

    private final ReplayPluginConfig config;
    private final EncodedPacketConsumer consumer;

    private final Map<UUID, Channel> hookedChannels = new ConcurrentHashMap<>();
    private final Set<UUID> spectatorUuids = ConcurrentHashMap.newKeySet();
    private volatile UUID referencePlayerUuid;
    private volatile boolean active = true;

    // 线程安全的内容哈希去重缓存，避免同一广播包被多名玩家重复写入。
    private final Object dedupLock = new Object();
    private final LinkedHashMap<Long, Long> recentPacketHashes = new LinkedHashMap<Long, Long>(256, 0.75f, true) {
        @Override
        protected boolean removeEldestEntry(Map.Entry<Long, Long> eldest) {
            return size() > MAX_DEDUP_ENTRIES;
        }
    };
    private final LinkedHashMap<Long, ChatSighting> recentChatSightings = new LinkedHashMap<Long, ChatSighting>(128, 0.75f, true) {
        @Override
        protected boolean removeEldestEntry(Map.Entry<Long, ChatSighting> eldest) {
            return size() > 256;
        }
    };

    public ArenaBroadcastTap(ReplayPluginConfig config, EncodedPacketConsumer consumer) {
        this.config = config;
        this.consumer = consumer;
    }

    /**
     * 为局内玩家挂载只读出站拦截器。
     */
    public void attachPlayer(Player player, boolean isSpectator) {
        if (!active || player == null || !player.isOnline()) {
            return;
        }
        UUID uuid = player.getUniqueId();
        if (isSpectator) {
            spectatorUuids.add(uuid);
        } else {
            spectatorUuids.remove(uuid);
        }
        refreshReferencePlayer(uuid, isSpectator);

        Channel channel = getChannel(player);
        if (channel == null || !channel.isActive()) {
            return;
        }

        Channel existing = hookedChannels.put(uuid, channel);
        if (existing == channel && channel.pipeline().get(HANDLER_NAME) != null) {
            return;
        }

        ChannelPipeline pipeline = channel.pipeline();
        if (pipeline.get(HANDLER_NAME) != null) {
            try {
                pipeline.remove(HANDLER_NAME);
            } catch (Exception ignored) {
            }
        }
        // Netty 出站流向为 TAIL -> HEAD，须挂载在 packet_handler 之前（即 encoder 之后）才能拦截未编码的 Packet 对象。
        if (pipeline.get("packet_handler") != null) {
            try {
                pipeline.addBefore("packet_handler", HANDLER_NAME, new TapHandler(uuid));
            } catch (Exception ignored) {
                hookedChannels.remove(uuid);
            }
        } else if (pipeline.get("encoder") != null) {
            try {
                pipeline.addAfter("encoder", HANDLER_NAME, new TapHandler(uuid));
            } catch (Exception ignored) {
                hookedChannels.remove(uuid);
            }
        }
    }

    public void updateSpectatorFlag(UUID uuid, boolean isSpectator) {
        if (uuid == null) {
            return;
        }
        if (isSpectator) {
            spectatorUuids.add(uuid);
        } else {
            spectatorUuids.remove(uuid);
        }
        if (isSpectator && hookedChannels.containsKey(uuid)) {
            referencePlayerUuid = uuid;
        }
    }

    public void detachPlayer(Player player) {
        if (player != null) {
            detachPlayer(player.getUniqueId());
        }
    }

    public void detachPlayer(UUID uuid) {
        if (uuid == null) {
            return;
        }
        spectatorUuids.remove(uuid);
        Channel channel = hookedChannels.remove(uuid);
        removeHandlerSafe(channel);
        if (uuid.equals(referencePlayerUuid)) {
            electNewReferencePlayer();
        }
    }

    public void detachAll() {
        active = false;
        referencePlayerUuid = null;
        spectatorUuids.clear();
        Iterator<Map.Entry<UUID, Channel>> it = hookedChannels.entrySet().iterator();
        while (it.hasNext()) {
            Map.Entry<UUID, Channel> entry = it.next();
            it.remove();
            removeHandlerSafe(entry.getValue());
        }
    }

    /**
     * 供 ArenaWorldAccess 共用的音效去重入口：若该音效已在短窗口内录制则跳过。
     */
    public boolean recordDedupedSound(PacketPlayOutNamedSoundEffect packet) {
        if (!active || config.isIgnoreSoundPackets() || packet == null) {
            return false;
        }
        try {
            byte[] encoded = PacketSerializer18.encode(EnumProtocol.PLAY, packet);
            if (encoded == null) {
                return false;
            }
            if (markIfFresh(encoded, DEDUP_WINDOW_MS)) {
                consumer.accept(encoded);
                return true;
            }
        } catch (Exception ignored) {
        }
        return false;
    }

    private void refreshReferencePlayer(UUID candidate, boolean isSpectator) {
        UUID current = referencePlayerUuid;
        if (current == null || !hookedChannels.containsKey(current)) {
            referencePlayerUuid = candidate;
            return;
        }
        // 优先选择局内真实旁观者作为参考源，获得最中立的聊天与标题播报。
        if (isSpectator && !spectatorUuids.contains(current)) {
            referencePlayerUuid = candidate;
        }
    }

    private void electNewReferencePlayer() {
        for (UUID spec : spectatorUuids) {
            if (hookedChannels.containsKey(spec)) {
                referencePlayerUuid = spec;
                return;
            }
        }
        for (UUID any : hookedChannels.keySet()) {
            referencePlayerUuid = any;
            return;
        }
        referencePlayerUuid = null;
    }

    private void handleOutboundPacket(UUID playerUuid, Packet<?> packet) {
        if (!active || packet == null) {
            return;
        }
        try {
            if (packet instanceof PacketPlayOutExplosion) {
                PacketPlayOutExplosion clean = PacketSerializer18.sanitizeExplosion(
                        (PacketPlayOutExplosion) packet,
                        config.isOptimizeExplosionPackets()
                );
                encodeAndEmitDeduped(clean, DEDUP_WINDOW_MS);
            } else if (packet instanceof PacketPlayOutWorldParticles) {
                if (!config.isIgnoreParticlePackets()) {
                    encodeAndEmitDeduped(packet, DEDUP_WINDOW_MS);
                }
            } else if (packet instanceof PacketPlayOutBlockAction) {
                encodeAndEmitDeduped(packet, DEDUP_WINDOW_MS);
            } else if (packet instanceof PacketPlayOutNamedSoundEffect) {
                if (!config.isIgnoreSoundPackets()) {
                    encodeAndEmitDeduped(packet, DEDUP_WINDOW_MS);
                }
            } else if (packet instanceof PacketPlayOutChat) {
                handleChatOrTitle(playerUuid, packet, true);
            } else if (packet instanceof PacketPlayOutTitle) {
                handleChatOrTitle(playerUuid, packet, false);
            }
        } catch (Exception ignored) {
        }
    }

    private void handleChatOrTitle(UUID playerUuid, Packet<?> packet, boolean isChat) throws Exception {
        ReplayPluginConfig.ChatCaptureMode mode = config.getChatCaptureMode();
        if (mode == ReplayPluginConfig.ChatCaptureMode.NONE) {
            return;
        }
        if (isChat) {
            byte chatType = PacketSerializer18.getChatType((PacketPlayOutChat) packet);
            if (chatType == 2) {
                if (config.isIgnoreActionBarPackets()) {
                    return;
                }
            } else {
                if (config.isIgnoreChatPackets()) {
                    return;
                }
            }
        } else if (config.isIgnoreTitlePackets()) {
            return;
        }

        if (mode == ReplayPluginConfig.ChatCaptureMode.REFERENCE) {
            UUID ref = referencePlayerUuid;
            if (ref == null || !ref.equals(playerUuid)) {
                return;
            }
            byte[] encoded = PacketSerializer18.encode(EnumProtocol.PLAY, packet);
            if (encoded != null) {
                consumer.accept(encoded);
            }
            return;
        }

        // BROADCAST 模式：局内人数 >= 2 时仅在至少 2 名不同玩家都收到相同内容时录制。
        byte[] encoded = PacketSerializer18.encode(EnumProtocol.PLAY, packet);
        if (encoded == null) {
            return;
        }
        if (hookedChannels.size() <= 1) {
            if (markIfFresh(encoded, DEDUP_WINDOW_MS)) {
                consumer.accept(encoded);
            }
            return;
        }

        long hash = contentHash(encoded);
        long now = System.currentTimeMillis();
        boolean emit = false;
        synchronized (dedupLock) {
            ChatSighting sighting = recentChatSightings.get(hash);
            if (sighting == null || now - sighting.firstSeenMs > BROADCAST_CHAT_WINDOW_MS) {
                recentChatSightings.put(hash, new ChatSighting(playerUuid, now));
            } else if (!sighting.emitted && !sighting.firstPlayer.equals(playerUuid)) {
                sighting.emitted = true;
                emit = true;
            }
        }
        if (emit) {
            consumer.accept(encoded);
        }
    }

    private void encodeAndEmitDeduped(Packet<?> packet, long windowMs) throws Exception {
        byte[] encoded = PacketSerializer18.encode(EnumProtocol.PLAY, packet);
        if (encoded != null && markIfFresh(encoded, windowMs)) {
            consumer.accept(encoded);
        }
    }

    private boolean markIfFresh(byte[] payload, long windowMs) {
        long hash = contentHash(payload);
        long now = System.currentTimeMillis();
        synchronized (dedupLock) {
            Long prev = recentPacketHashes.get(hash);
            if (prev != null && now - prev <= windowMs) {
                return false;
            }
            recentPacketHashes.put(hash, now);
            return true;
        }
    }

    private static long contentHash(byte[] data) {
        // 64 位 FNV-1a 哈希与长度组合，极低碰撞率且零额外内存分配。
        long h = 0xcbf29ce484222325L;
        for (byte b : data) {
            h ^= (b & 0xffL);
            h *= 0x100000001b3L;
        }
        return h ^ ((long) Arrays.hashCode(data) << 32) ^ data.length;
    }

    private static Channel getChannel(Player player) {
        if (!(player instanceof CraftPlayer)) {
            return null;
        }
        EntityPlayer handle = ((CraftPlayer) player).getHandle();
        if (handle == null || handle.playerConnection == null) {
            return null;
        }
        NetworkManager nm = handle.playerConnection.networkManager;
        return nm != null ? nm.channel : null;
    }

    private static void removeHandlerSafe(Channel channel) {
        if (channel == null) {
            return;
        }
        try {
            ChannelPipeline pipeline = channel.pipeline();
            if (pipeline.get(HANDLER_NAME) != null) {
                pipeline.remove(HANDLER_NAME);
            }
        } catch (Exception ignored) {
        }
    }

    private final class TapHandler extends ChannelOutboundHandlerAdapter {
        private final UUID playerUuid;

        TapHandler(UUID playerUuid) {
            this.playerUuid = playerUuid;
        }

        @Override
        public void write(ChannelHandlerContext ctx, Object msg, ChannelPromise promise) throws Exception {
            if (msg instanceof Packet<?>) {
                handleOutboundPacket(playerUuid, (Packet<?>) msg);
            }
            super.write(ctx, msg, promise);
        }
    }

    private static final class ChatSighting {
        final UUID firstPlayer;
        final long firstSeenMs;
        boolean emitted;

        ChatSighting(UUID firstPlayer, long firstSeenMs) {
            this.firstPlayer = firstPlayer;
            this.firstSeenMs = firstSeenMs;
        }
    }
}
