package com.andrei1058.bedwars.serverreplay.nms;

import net.minecraft.server.v1_8_R3.AttributeInstance;
import net.minecraft.server.v1_8_R3.AttributeMapServer;
import net.minecraft.server.v1_8_R3.BlockPosition;
import net.minecraft.server.v1_8_R3.Entity;
import net.minecraft.server.v1_8_R3.EntityHuman;
import net.minecraft.server.v1_8_R3.EntityInsentient;
import net.minecraft.server.v1_8_R3.EntityLiving;
import net.minecraft.server.v1_8_R3.EntityPlayer;
import net.minecraft.server.v1_8_R3.EntityTracker;
import net.minecraft.server.v1_8_R3.EntityTrackerEntry;
import net.minecraft.server.v1_8_R3.ItemStack;
import net.minecraft.server.v1_8_R3.MathHelper;
import net.minecraft.server.v1_8_R3.MobEffect;
import net.minecraft.server.v1_8_R3.Packet;
import net.minecraft.server.v1_8_R3.PacketPlayOutAttachEntity;
import net.minecraft.server.v1_8_R3.PacketPlayOutBed;
import net.minecraft.server.v1_8_R3.PacketPlayOutEntityEffect;
import net.minecraft.server.v1_8_R3.PacketPlayOutEntityEquipment;
import net.minecraft.server.v1_8_R3.PacketPlayOutEntityHeadRotation;
import net.minecraft.server.v1_8_R3.PacketPlayOutEntityMetadata;
import net.minecraft.server.v1_8_R3.PacketPlayOutEntityVelocity;
import net.minecraft.server.v1_8_R3.PacketPlayOutUpdateAttributes;
import net.minecraft.server.v1_8_R3.WorldServer;

import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.util.ArrayList;
import java.util.Collection;
import java.util.Collections;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.function.Consumer;

/**
 * 1.8.8 EntityTracker / EntityTrackerEntry 桥接工具，兼容原生 Spigot 与 PandaSpigot/Paper（trackedPlayerMap）。
 */
public final class EntityTrackerBridge {

    private static final Field TRACKER_ENTRIES_SET;
    private static final Field ENTRY_TRACKED_PLAYER_MAP;
    private static final Field ENTRY_SEND_VELOCITY;
    private static final Method ENTRY_CREATE_SPAWN_PACKET;

    static {
        try {
            TRACKER_ENTRIES_SET = EntityTracker.class.getDeclaredField("c");
            TRACKER_ENTRIES_SET.setAccessible(true);

            Field mapField = null;
            try {
                mapField = EntityTrackerEntry.class.getDeclaredField("trackedPlayerMap");
                mapField.setAccessible(true);
            } catch (NoSuchFieldException ignored) {
                // 原生 Spigot 1.8.8 不含 trackedPlayerMap，直接使用 trackedPlayers。
            }
            ENTRY_TRACKED_PLAYER_MAP = mapField;

            ENTRY_SEND_VELOCITY = EntityTrackerEntry.class.getDeclaredField("u");
            ENTRY_SEND_VELOCITY.setAccessible(true);

            ENTRY_CREATE_SPAWN_PACKET = EntityTrackerEntry.class.getDeclaredMethod("c");
            ENTRY_CREATE_SPAWN_PACKET.setAccessible(true);
        } catch (ReflectiveOperationException e) {
            throw new IllegalStateException("初始化 EntityTracker 反射桥接失败", e);
        }
    }

    private EntityTrackerBridge() {
    }

    @SuppressWarnings("unchecked")
    public static List<EntityTrackerEntry> snapshotEntries(WorldServer worldServer) {
        if (worldServer == null || worldServer.getTracker() == null) {
            return Collections.emptyList();
        }
        try {
            Set<EntityTrackerEntry> set = (Set<EntityTrackerEntry>) TRACKER_ENTRIES_SET.get(worldServer.getTracker());
            if (set == null || set.isEmpty()) {
                return Collections.emptyList();
            }
            return new ArrayList<>(set);
        } catch (IllegalAccessException e) {
            return Collections.emptyList();
        }
    }

    public static EntityTrackerEntry getEntry(WorldServer worldServer, int entityId) {
        if (worldServer == null || worldServer.getTracker() == null) {
            return null;
        }
        return worldServer.getTracker().trackedEntities.get(entityId);
    }

    /**
     * 将虚拟观察者加入指定 EntityTrackerEntry（突破视距与追踪距离限制）。
     */
    @SuppressWarnings("unchecked")
    public static boolean addViewer(EntityTrackerEntry entry, EntityPlayer viewer) {
        if (entry == null || viewer == null || entry.tracker == viewer) {
            return false;
        }
        if (ENTRY_TRACKED_PLAYER_MAP != null) {
            try {
                Map<EntityPlayer, Boolean> map = (Map<EntityPlayer, Boolean>) ENTRY_TRACKED_PLAYER_MAP.get(entry);
                if (map != null) {
                    return map.put(viewer, Boolean.TRUE) == null;
                }
            } catch (IllegalAccessException ignored) {
            }
        }
        return entry.trackedPlayers.add(viewer);
    }

    /**
     * 将虚拟观察者从指定 EntityTrackerEntry 移除。
     */
    @SuppressWarnings("unchecked")
    public static void removeViewer(EntityTrackerEntry entry, EntityPlayer viewer) {
        if (entry == null || viewer == null) {
            return;
        }
        if (ENTRY_TRACKED_PLAYER_MAP != null) {
            try {
                Map<EntityPlayer, Boolean> map = (Map<EntityPlayer, Boolean>) ENTRY_TRACKED_PLAYER_MAP.get(entry);
                if (map != null) {
                    map.remove(viewer);
                    return;
                }
            } catch (IllegalAccessException ignored) {
            }
        }
        entry.trackedPlayers.remove(viewer);
    }

    public static void detachFromAll(WorldServer worldServer, EntityPlayer viewer) {
        for (EntityTrackerEntry entry : snapshotEntries(worldServer)) {
            removeViewer(entry, viewer);
        }
    }

    /**
     * 发出一个实体的完整初始同步包序列（与 NMS EntityTrackerEntry.updatePlayer 一致）。
     */
    public static boolean emitInitialSpawnPackets(EntityTrackerEntry entry, Consumer<Packet<?>> sink) {
        if (entry == null || entry.tracker == null || entry.tracker.dead) {
            return false;
        }
        Entity entity = entry.tracker;
        Packet<?> spawnPacket;
        try {
            spawnPacket = (Packet<?>) ENTRY_CREATE_SPAWN_PACKET.invoke(entry);
        } catch (ReflectiveOperationException e) {
            return false;
        }
        if (spawnPacket == null) {
            return false;
        }

        sink.accept(spawnPacket);

        if (!entity.getDataWatcher().d()) {
            sink.accept(new PacketPlayOutEntityMetadata(entity.getId(), entity.getDataWatcher(), true));
        }

        if (entity instanceof EntityLiving) {
            EntityLiving living = (EntityLiving) entity;
            AttributeMapServer attrMap = (AttributeMapServer) living.getAttributeMap();
            Collection<AttributeInstance> trackedAttrs = attrMap.c();
            if (!trackedAttrs.isEmpty()) {
                sink.accept(new PacketPlayOutUpdateAttributes(entity.getId(), trackedAttrs));
            }
        }

        boolean sendVelocity = false;
        try {
            sendVelocity = ENTRY_SEND_VELOCITY.getBoolean(entry);
        } catch (IllegalAccessException ignored) {
        }
        if (sendVelocity && !(spawnPacket instanceof net.minecraft.server.v1_8_R3.PacketPlayOutSpawnEntityLiving)) {
            sink.accept(new PacketPlayOutEntityVelocity(entity.getId(), entity.motX, entity.motY, entity.motZ));
        }

        if (entity.vehicle != null) {
            sink.accept(new PacketPlayOutAttachEntity(0, entity, entity.vehicle));
        }

        if (entity instanceof EntityInsentient) {
            Entity leashHolder = ((EntityInsentient) entity).getLeashHolder();
            if (leashHolder != null) {
                sink.accept(new PacketPlayOutAttachEntity(1, entity, leashHolder));
            }
        }

        if (entity instanceof EntityLiving) {
            EntityLiving living = (EntityLiving) entity;
            for (int slot = 0; slot < 5; slot++) {
                ItemStack item = living.getEquipment(slot);
                if (item != null) {
                    sink.accept(new PacketPlayOutEntityEquipment(entity.getId(), slot, item));
                }
            }
        }

        if (entity instanceof EntityHuman) {
            EntityHuman human = (EntityHuman) entity;
            if (human.isSleeping()) {
                sink.accept(new PacketPlayOutBed(human, new BlockPosition(entity)));
            }
        }

        byte headYaw = (byte) MathHelper.d(entity.getHeadRotation() * 256.0F / 360.0F);
        sink.accept(new PacketPlayOutEntityHeadRotation(entity, headYaw));

        if (entity instanceof EntityLiving) {
            EntityLiving living = (EntityLiving) entity;
            for (MobEffect effect : living.getEffects()) {
                sink.accept(new PacketPlayOutEntityEffect(entity.getId(), effect));
            }
        }

        return true;
    }
}
