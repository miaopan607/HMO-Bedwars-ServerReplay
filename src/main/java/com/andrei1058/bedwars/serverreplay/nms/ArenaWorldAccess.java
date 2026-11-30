package com.andrei1058.bedwars.serverreplay.nms;

import net.minecraft.server.v1_8_R3.BlockPosition;
import net.minecraft.server.v1_8_R3.Entity;
import net.minecraft.server.v1_8_R3.EntityHuman;
import net.minecraft.server.v1_8_R3.IWorldAccess;
import net.minecraft.server.v1_8_R3.PacketPlayOutBlockBreakAnimation;
import net.minecraft.server.v1_8_R3.PacketPlayOutNamedSoundEffect;
import net.minecraft.server.v1_8_R3.PacketPlayOutWorldEvent;
import net.minecraft.server.v1_8_R3.World;
import net.minecraft.server.v1_8_R3.WorldServer;

import java.lang.reflect.Field;
import java.util.List;

/**
 * 挂载于竞技场 WorldServer 的全局 IWorldAccess 监听器：无视距离捕获方块变动、破坏进度、实体进出、世界事件与原版音效。
 */
public final class ArenaWorldAccess implements IWorldAccess {

    private static final Field WORLD_ACCESS_LIST_FIELD;

    static {
        try {
            WORLD_ACCESS_LIST_FIELD = World.class.getDeclaredField("u");
            WORLD_ACCESS_LIST_FIELD.setAccessible(true);
        } catch (NoSuchFieldException e) {
            throw new IllegalStateException("找不到 World.u (IWorldAccess 列表) 字段", e);
        }
    }

    public interface Callback {
        void onBlockChanged(BlockPosition pos);

        void onEntityAdded(Entity entity);

        void onEntityRemoved(Entity entity);

        void onBlockBreakProgress(PacketPlayOutBlockBreakAnimation packet);

        void onWorldEvent(PacketPlayOutWorldEvent packet);

        void onWorldSound(PacketPlayOutNamedSoundEffect packet);
    }

    private final WorldServer worldServer;
    private final Callback callback;
    private boolean attached;

    public ArenaWorldAccess(WorldServer worldServer, Callback callback) {
        this.worldServer = worldServer;
        this.callback = callback;
    }

    public void attach() {
        if (!attached) {
            worldServer.addIWorldAccess(this);
            attached = true;
        }
    }

    @SuppressWarnings("unchecked")
    public void detach() {
        if (!attached) {
            return;
        }
        attached = false;
        try {
            List<IWorldAccess> list = (List<IWorldAccess>) WORLD_ACCESS_LIST_FIELD.get(worldServer);
            if (list != null) {
                list.remove(this);
            }
        } catch (IllegalAccessException ignored) {
        }
    }

    @Override
    public void a(BlockPosition pos) {
        if (pos != null) {
            callback.onBlockChanged(pos);
        }
    }

    @Override
    public void b(BlockPosition pos) {
        // 光照更新由客户端自行计算，无需录制。
    }

    @Override
    public void a(int x1, int y1, int z1, int x2, int y2, int z2) {
        // 客户端渲染刷新回调，服务端忽略。
    }

    @Override
    public void a(String sound, double x, double y, double z, float volume, float pitch) {
        callback.onWorldSound(new PacketPlayOutNamedSoundEffect(sound, x, y, z, volume, pitch));
    }

    @Override
    public void a(EntityHuman human, String sound, double x, double y, double z, float volume, float pitch) {
        callback.onWorldSound(new PacketPlayOutNamedSoundEffect(sound, x, y, z, volume, pitch));
    }

    @Override
    public void a(int particleId, boolean ignoreRange, double x, double y, double z, double ox, double oy, double oz, int... data) {
        // 粒子统一通过 ArenaBroadcastTap 捕获完整的 PacketPlayOutWorldParticles。
    }

    @Override
    public void a(Entity entity) {
        if (entity != null) {
            callback.onEntityAdded(entity);
        }
    }

    @Override
    public void b(Entity entity) {
        if (entity != null) {
            callback.onEntityRemoved(entity);
        }
    }

    @Override
    public void a(String recordName, BlockPosition pos) {
        // 唱片机回调忽略。
    }

    @Override
    public void a(int effectId, BlockPosition pos, int data) {
        callback.onWorldEvent(new PacketPlayOutWorldEvent(effectId, pos, data, true));
    }

    @Override
    public void a(EntityHuman human, int effectId, BlockPosition pos, int data) {
        callback.onWorldEvent(new PacketPlayOutWorldEvent(effectId, pos, data, false));
    }

    @Override
    public void b(int breakerId, BlockPosition pos, int progress) {
        callback.onBlockBreakProgress(new PacketPlayOutBlockBreakAnimation(breakerId, pos, progress));
    }
}
