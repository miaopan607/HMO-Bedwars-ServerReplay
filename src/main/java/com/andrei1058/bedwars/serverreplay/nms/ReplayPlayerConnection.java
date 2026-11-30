package com.andrei1058.bedwars.serverreplay.nms;

import net.minecraft.server.v1_8_R3.EntityPlayer;
import net.minecraft.server.v1_8_R3.MinecraftServer;
import net.minecraft.server.v1_8_R3.NetworkManager;
import net.minecraft.server.v1_8_R3.Packet;
import net.minecraft.server.v1_8_R3.PlayerConnection;

import java.util.function.Consumer;

/**
 * 虚拟观察者的空壳连接，将所有发往观察者的 NMS 下行包直接转交录制器。
 */
public final class ReplayPlayerConnection extends PlayerConnection {

    private final Consumer<Packet<?>> packetSink;

    public ReplayPlayerConnection(
            MinecraftServer server,
            NetworkManager networkManager,
            EntityPlayer player,
            Consumer<Packet<?>> packetSink
    ) {
        super(server, networkManager, player);
        this.packetSink = packetSink;
    }

    @Override
    public void sendPacket(Packet packet) {
        if (packet != null && packetSink != null) {
            packetSink.accept(packet);
        }
    }

    @Override
    public void disconnect(String s) {
        // 虚拟连接忽略断开操作，避免影响主服流程。
    }
}
