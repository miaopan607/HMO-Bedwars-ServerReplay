package com.andrei1058.bedwars.serverreplay.nms;

import com.mojang.authlib.GameProfile;
import net.minecraft.server.v1_8_R3.Entity;
import net.minecraft.server.v1_8_R3.EntityPlayer;
import net.minecraft.server.v1_8_R3.EnumProtocolDirection;
import net.minecraft.server.v1_8_R3.MinecraftServer;
import net.minecraft.server.v1_8_R3.NetworkManager;
import net.minecraft.server.v1_8_R3.Packet;
import net.minecraft.server.v1_8_R3.PlayerInteractManager;
import net.minecraft.server.v1_8_R3.WorldServer;

import java.util.function.Consumer;

/**
 * 轻量级虚拟旁观观察者实体（不注册到 PlayerList 与 World.players，仅用于接收全图 EntityTracker 广播包）。
 */
public final class ReplayCameraEntity extends EntityPlayer {

    private final WorldServer arenaWorld;
    private final EntityDestroyCallback destroyCallback;

    @FunctionalInterface
    public interface EntityDestroyCallback {
        /**
         * 当 EntityTrackerEntry 调用 dummy.d(entity) 时回调，用于区分真销毁与距离剔除。
         */
        void onTrackerRemove(Entity entity);
    }

    public ReplayCameraEntity(
            MinecraftServer server,
            WorldServer worldServer,
            GameProfile profile,
            Consumer<Packet<?>> packetSink,
            EntityDestroyCallback destroyCallback
    ) {
        super(server, worldServer, profile, new PlayerInteractManager(worldServer));
        this.arenaWorld = worldServer;
        this.destroyCallback = destroyCallback;
        this.abilities.canFly = true;
        this.abilities.isFlying = true;
        this.abilities.isInvulnerable = true;
        this.setInvisible(true);

        NetworkManager dummyNetwork = new NetworkManager(EnumProtocolDirection.SERVERBOUND);
        new ReplayPlayerConnection(server, dummyNetwork, this, packetSink);
    }

    @Override
    public void d(Entity entity) {
        // 不使用 EntityPlayer.removeQueue 延迟队列，由录制器即时判断是真销毁还是距离剔除。
        if (destroyCallback != null && entity != null) {
            destroyCallback.onTrackerRemove(entity);
        }
    }

    public WorldServer getArenaWorld() {
        return arenaWorld;
    }
}
