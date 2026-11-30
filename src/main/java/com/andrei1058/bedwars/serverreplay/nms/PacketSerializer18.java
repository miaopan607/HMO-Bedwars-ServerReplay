package com.andrei1058.bedwars.serverreplay.nms;

import io.netty.buffer.ByteBuf;
import io.netty.buffer.Unpooled;
import net.minecraft.server.v1_8_R3.BlockPosition;
import net.minecraft.server.v1_8_R3.EnumProtocol;
import net.minecraft.server.v1_8_R3.EnumProtocolDirection;
import net.minecraft.server.v1_8_R3.Packet;
import net.minecraft.server.v1_8_R3.PacketDataSerializer;
import net.minecraft.server.v1_8_R3.PacketPlayOutCamera;
import net.minecraft.server.v1_8_R3.PacketPlayOutChat;
import net.minecraft.server.v1_8_R3.PacketPlayOutCloseWindow;
import net.minecraft.server.v1_8_R3.PacketPlayOutCombatEvent;
import net.minecraft.server.v1_8_R3.PacketPlayOutExperience;
import net.minecraft.server.v1_8_R3.PacketPlayOutExplosion;
import net.minecraft.server.v1_8_R3.PacketPlayOutHeldItemSlot;
import net.minecraft.server.v1_8_R3.PacketPlayOutKeepAlive;
import net.minecraft.server.v1_8_R3.PacketPlayOutOpenSignEditor;
import net.minecraft.server.v1_8_R3.PacketPlayOutOpenWindow;
import net.minecraft.server.v1_8_R3.PacketPlayOutSetSlot;
import net.minecraft.server.v1_8_R3.PacketPlayOutStatistic;
import net.minecraft.server.v1_8_R3.PacketPlayOutTabComplete;
import net.minecraft.server.v1_8_R3.PacketPlayOutTransaction;
import net.minecraft.server.v1_8_R3.PacketPlayOutUpdateHealth;
import net.minecraft.server.v1_8_R3.PacketPlayOutWindowData;
import net.minecraft.server.v1_8_R3.PacketPlayOutWindowItems;

import java.lang.reflect.Field;
import java.util.Collections;
import java.util.HashSet;
import java.util.List;
import java.util.Set;

/**
 * Minecraft 1.8.8（Protocol 47）原生数据包同步编码与过滤工具。
 */
public final class PacketSerializer18 {

    private static final Set<Class<?>> ALWAYS_IGNORED = new HashSet<>();

    private static Field explosionX;
    private static Field explosionY;
    private static Field explosionZ;
    private static Field explosionRadius;
    private static Field explosionRecords;
    private static Field chatTypeField;

    static {
        ALWAYS_IGNORED.add(PacketPlayOutKeepAlive.class);
        ALWAYS_IGNORED.add(PacketPlayOutOpenWindow.class);
        ALWAYS_IGNORED.add(PacketPlayOutCloseWindow.class);
        ALWAYS_IGNORED.add(PacketPlayOutSetSlot.class);
        ALWAYS_IGNORED.add(PacketPlayOutWindowItems.class);
        ALWAYS_IGNORED.add(PacketPlayOutWindowData.class);
        ALWAYS_IGNORED.add(PacketPlayOutTransaction.class);
        ALWAYS_IGNORED.add(PacketPlayOutOpenSignEditor.class);
        ALWAYS_IGNORED.add(PacketPlayOutStatistic.class);
        ALWAYS_IGNORED.add(PacketPlayOutExperience.class);
        ALWAYS_IGNORED.add(PacketPlayOutUpdateHealth.class);
        ALWAYS_IGNORED.add(PacketPlayOutCamera.class);
        ALWAYS_IGNORED.add(PacketPlayOutHeldItemSlot.class);
        ALWAYS_IGNORED.add(PacketPlayOutTabComplete.class);
        ALWAYS_IGNORED.add(PacketPlayOutCombatEvent.class);

        try {
            explosionX = accessible(PacketPlayOutExplosion.class, "a");
            explosionY = accessible(PacketPlayOutExplosion.class, "b");
            explosionZ = accessible(PacketPlayOutExplosion.class, "c");
            explosionRadius = accessible(PacketPlayOutExplosion.class, "d");
            explosionRecords = accessible(PacketPlayOutExplosion.class, "e");
            chatTypeField = accessible(PacketPlayOutChat.class, "b");
        } catch (ReflectiveOperationException e) {
            throw new IllegalStateException("初始化 1.8.8 数据包反射字段失败", e);
        }
    }

    private PacketSerializer18() {
    }

    private static Field accessible(Class<?> clazz, String name) throws NoSuchFieldException {
        Field f = clazz.getDeclaredField(name);
        f.setAccessible(true);
        return f;
    }

    public static boolean isAlwaysIgnored(Packet<?> packet) {
        return packet == null || ALWAYS_IGNORED.contains(packet.getClass());
    }

    /**
     * 将 NMS 客户端下行包同步编码为不可变字节数组（VarInt packetId + payload）。
     */
    public static byte[] encode(EnumProtocol protocol, Packet<?> packet) throws Exception {
        Integer id = protocol.a(EnumProtocolDirection.CLIENTBOUND, packet);
        if (id == null) {
            return null;
        }
        ByteBuf buf = Unpooled.buffer(64);
        try {
            PacketDataSerializer serializer = new PacketDataSerializer(buf);
            serializer.b(id);
            packet.b(serializer);
            byte[] out = new byte[buf.readableBytes()];
            buf.readBytes(out);
            return out;
        } finally {
            buf.release();
        }
    }

    /**
     * 清理爆炸包中的玩家击退速度，避免旁观者镜头抖动；可选置空受影响方块列表以减小体积。
     */
    @SuppressWarnings("unchecked")
    public static PacketPlayOutExplosion sanitizeExplosion(PacketPlayOutExplosion original, boolean stripBlocks) {
        try {
            double x = explosionX.getDouble(original);
            double y = explosionY.getDouble(original);
            double z = explosionZ.getDouble(original);
            float radius = explosionRadius.getFloat(original);
            List<BlockPosition> records = stripBlocks
                    ? Collections.emptyList()
                    : (List<BlockPosition>) explosionRecords.get(original);
            if (records == null) {
                records = Collections.emptyList();
            }
            return new PacketPlayOutExplosion(x, y, z, radius, records, null);
        } catch (IllegalAccessException e) {
            return original;
        }
    }

    /**
     * 读取 PacketPlayOutChat 类型：0=普通聊天，1=系统消息，2=ActionBar。
     */
    public static byte getChatType(PacketPlayOutChat packet) {
        try {
            return chatTypeField.getByte(packet);
        } catch (IllegalAccessException e) {
            return 0;
        }
    }
}
