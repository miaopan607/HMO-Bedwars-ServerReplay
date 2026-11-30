package com.andrei1058.bedwars.serverreplay.recorder;

import com.andrei1058.bedwars.api.arena.IArena;
import com.andrei1058.bedwars.api.arena.generator.IGenHolo;
import com.andrei1058.bedwars.api.arena.generator.IGenerator;
import com.andrei1058.bedwars.api.arena.shop.ShopHolo;
import com.andrei1058.bedwars.api.arena.team.ITeam;
import com.andrei1058.bedwars.api.language.Language;
import com.andrei1058.bedwars.serverreplay.config.ReplayPluginConfig;
import net.minecraft.server.v1_8_R3.Entity;
import net.minecraft.server.v1_8_R3.EntityArmorStand;
import org.bukkit.Bukkit;
import org.bukkit.Location;
import org.bukkit.entity.ArmorStand;
import org.bukkit.entity.Player;

import java.lang.reflect.Field;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;

/**
 * 竞技场多语言全息字过滤器：过滤非目标语言的商店/资源点全息字，以及各队床上方重复生成的队员全息字。
 */
public final class ArenaHologramFilter {

    private static final Field SHOP_HOLO_A1;
    private static final Field SHOP_HOLO_A2;
    private static final Map<Class<?>, Field[]> GEN_HOLO_FIELDS_CACHE = new ConcurrentHashMap<>();
    private static final Map<Class<?>, Field> TEAM_BEDS_FIELD_CACHE = new ConcurrentHashMap<>();
    private static final Map<Class<?>, Field> BED_HOLO_STAND_FIELD_CACHE = new ConcurrentHashMap<>();

    static {
        Field f1 = null;
        Field f2 = null;
        try {
            f1 = ShopHolo.class.getDeclaredField("a1");
            f1.setAccessible(true);
            f2 = ShopHolo.class.getDeclaredField("a2");
            f2.setAccessible(true);
        } catch (ReflectiveOperationException ignored) {
        }
        SHOP_HOLO_A1 = f1;
        SHOP_HOLO_A2 = f2;
    }

    private final IArena arena;
    private final ReplayPluginConfig config;
    private final Set<Integer> hiddenEntityIds = new HashSet<>();
    private final Set<Integer> protectedHolderIds = new HashSet<>();

    public ArenaHologramFilter(IArena arena, ReplayPluginConfig config) {
        this.arena = arena;
        this.config = config;
    }

    /**
     * 重新扫描竞技场内的 ShopHolo、IGenHolo 与 BedHolo，刷新需要隐藏的 ArmorStand 实体 ID 集合。
     */
    public void refresh() {
        hiddenEntityIds.clear();
        protectedHolderIds.clear();

        String targetLang = config.getHologramLanguage();
        boolean hideAllLang = "none".equalsIgnoreCase(targetLang);
        boolean keepAllLang = "all".equalsIgnoreCase(targetLang);

        collectProtectedGeneratorHolders();

        if (!keepAllLang) {
            filterShopHolograms(targetLang, hideAllLang);
            filterGeneratorHolograms(targetLang, hideAllLang);
        }
        filterBedHolograms(targetLang, hideAllLang || config.isHideBedHolograms());

        // 绝不误杀钻石/绿宝石资源点上方旋转方块的 ArmorStand。
        hiddenEntityIds.removeAll(protectedHolderIds);
    }

    public boolean isHiddenId(int entityId) {
        return hiddenEntityIds.contains(entityId);
    }

    /**
     * 判断指定 NMS 实体是否应被过滤（包含基于坐标的床全息字兜底判定）。
     */
    public boolean shouldHide(Entity entity) {
        if (!(entity instanceof EntityArmorStand)) {
            return false;
        }
        int id = entity.getId();
        if (protectedHolderIds.contains(id)) {
            return false;
        }
        if (hiddenEntityIds.contains(id)) {
            return true;
        }
        if ((config.isHideBedHolograms() || "none".equalsIgnoreCase(config.getHologramLanguage()))
                && isLikelyBedHologram((EntityArmorStand) entity)) {
            hiddenEntityIds.add(id);
            return true;
        }
        return false;
    }

    public Set<Integer> getHiddenEntityIds() {
        return hiddenEntityIds;
    }

    private void collectProtectedGeneratorHolders() {
        if (arena.getOreGenerators() != null) {
            for (IGenerator gen : arena.getOreGenerators()) {
                if (gen != null && gen.getHologramHolder() != null) {
                    protectedHolderIds.add(gen.getHologramHolder().getEntityId());
                }
            }
        }
        for (ITeam team : arena.getTeams()) {
            if (team.getGenerators() == null) {
                continue;
            }
            for (IGenerator gen : team.getGenerators()) {
                if (gen != null && gen.getHologramHolder() != null) {
                    protectedHolderIds.add(gen.getHologramHolder().getEntityId());
                }
            }
        }
    }

    private void filterShopHolograms(String targetLang, boolean hideAll) {
        List<ShopHolo> arenaHolos = new ArrayList<>();
        boolean hasTargetLang = false;
        for (ShopHolo sh : new ArrayList<>(ShopHolo.getShopHolo())) {
            if (sh == null || sh.getA() != arena) {
                continue;
            }
            arenaHolos.add(sh);
            if (!hideAll && targetLang.equalsIgnoreCase(sh.getIso())) {
                hasTargetLang = true;
            }
        }
        if (arenaHolos.isEmpty()) {
            return;
        }

        // 若目标语言在当前服务器不存在，则回退保留第一种可用语言，避免全部商店文字消失。
        String effectiveLang = hideAll ? null : (hasTargetLang ? targetLang : arenaHolos.get(0).getIso());
        for (ShopHolo sh : arenaHolos) {
            if (effectiveLang != null && effectiveLang.equalsIgnoreCase(sh.getIso())) {
                continue;
            }
            addArmorStandField(sh, SHOP_HOLO_A1);
            addArmorStandField(sh, SHOP_HOLO_A2);
        }
    }

    private void filterGeneratorHolograms(String targetLang, boolean hideAll) {
        List<IGenerator> generators = new ArrayList<>();
        if (arena.getOreGenerators() != null) {
            generators.addAll(arena.getOreGenerators());
        }
        for (ITeam team : arena.getTeams()) {
            if (team.getGenerators() != null) {
                generators.addAll(team.getGenerators());
            }
        }

        for (IGenerator gen : generators) {
            if (gen == null) {
                continue;
            }
            HashMap<String, IGenHolo> holoMap = gen.getLanguageHolograms();
            if (holoMap == null || holoMap.isEmpty()) {
                continue;
            }
            String effectiveLang = null;
            if (!hideAll) {
                for (String iso : holoMap.keySet()) {
                    if (targetLang.equalsIgnoreCase(iso)) {
                        effectiveLang = iso;
                        break;
                    }
                }
                if (effectiveLang == null) {
                    effectiveLang = holoMap.keySet().iterator().next();
                }
            }

            for (Map.Entry<String, IGenHolo> entry : holoMap.entrySet()) {
                if (effectiveLang != null && effectiveLang.equalsIgnoreCase(entry.getKey())) {
                    continue;
                }
                IGenHolo holo = entry.getValue();
                if (holo == null) {
                    continue;
                }
                for (Field f : getGenHoloArmorStandFields(holo.getClass())) {
                    addArmorStandField(holo, f);
                }
            }
        }
    }

    @SuppressWarnings("unchecked")
    private void filterBedHolograms(String targetLang, boolean hideAllBedHolos) {
        for (ITeam team : arena.getTeams()) {
            Field bedsField = getTeamBedsField(team.getClass());
            if (bedsField == null) {
                continue;
            }
            Map<UUID, ?> beds;
            try {
                beds = (Map<UUID, ?>) bedsField.get(team);
            } catch (IllegalAccessException e) {
                continue;
            }
            if (beds == null || beds.isEmpty()) {
                continue;
            }

            UUID keepOwner = null;
            if (!hideAllBedHolos) {
                // 不隐藏床全息字时，每张床最多保留 1 份（优先保留目标语言玩家的），避免多人叠字。
                for (UUID owner : beds.keySet()) {
                    Player p = Bukkit.getPlayer(owner);
                    if (p != null) {
                        Language lang = Language.getPlayerLanguage(p);
                        if (lang != null && targetLang.equalsIgnoreCase(lang.getIso())) {
                            keepOwner = owner;
                            break;
                        }
                    }
                }
                if (keepOwner == null) {
                    keepOwner = beds.keySet().iterator().next();
                }
            }

            for (Map.Entry<UUID, ?> entry : beds.entrySet()) {
                if (keepOwner != null && keepOwner.equals(entry.getKey())) {
                    continue;
                }
                Object bedHolo = entry.getValue();
                if (bedHolo == null) {
                    continue;
                }
                Field standField = getBedHoloStandField(bedHolo.getClass());
                addArmorStandField(bedHolo, standField);
            }
        }
    }

    private boolean isLikelyBedHologram(EntityArmorStand stand) {
        if (!stand.isInvisible() || !stand.s()) {
            // BedHolo 固定为不可见且 marker=true（NMS 1.8.8 中 EntityArmorStand.s() 即 isMarker()），且无头盔装备。
            return false;
        }
        if (stand.getEquipment(4) != null) {
            return false;
        }
        for (ITeam team : arena.getTeams()) {
            Location bed = team.getBed();
            if (bed == null) {
                continue;
            }
            double bx = bed.getBlockX() + 0.5;
            double by = bed.getBlockY() + 1.0;
            double bz = bed.getBlockZ() + 0.5;
            double dx = stand.locX - bx;
            double dz = stand.locZ - bz;
            if (dx * dx + dz * dz <= 0.16 && Math.abs(stand.locY - by) <= 0.5) {
                return true;
            }
        }
        return false;
    }

    private void addArmorStandField(Object instance, Field field) {
        if (instance == null || field == null) {
            return;
        }
        try {
            Object val = field.get(instance);
            if (val instanceof ArmorStand) {
                hiddenEntityIds.add(((ArmorStand) val).getEntityId());
            }
        } catch (IllegalAccessException ignored) {
        }
    }

    private static Field[] getGenHoloArmorStandFields(Class<?> clazz) {
        return GEN_HOLO_FIELDS_CACHE.computeIfAbsent(clazz, c -> {
            List<Field> found = new ArrayList<>(3);
            for (Field f : c.getDeclaredFields()) {
                if (ArmorStand.class.isAssignableFrom(f.getType())) {
                    f.setAccessible(true);
                    found.add(f);
                }
            }
            return found.toArray(new Field[0]);
        });
    }

    private static Field getTeamBedsField(Class<?> clazz) {
        if (TEAM_BEDS_FIELD_CACHE.containsKey(clazz)) {
            return TEAM_BEDS_FIELD_CACHE.get(clazz);
        }
        Field found = null;
        for (Class<?> cur = clazz; cur != null && cur != Object.class; cur = cur.getSuperclass()) {
            try {
                found = cur.getDeclaredField("beds");
                found.setAccessible(true);
                break;
            } catch (NoSuchFieldException ignored) {
            }
        }
        if (found != null) {
            TEAM_BEDS_FIELD_CACHE.put(clazz, found);
        }
        return found;
    }

    private static Field getBedHoloStandField(Class<?> clazz) {
        if (BED_HOLO_STAND_FIELD_CACHE.containsKey(clazz)) {
            return BED_HOLO_STAND_FIELD_CACHE.get(clazz);
        }
        Field found = null;
        for (Field f : clazz.getDeclaredFields()) {
            if (ArmorStand.class.isAssignableFrom(f.getType())) {
                f.setAccessible(true);
                found = f;
                break;
            }
        }
        if (found != null) {
            BED_HOLO_STAND_FIELD_CACHE.put(clazz, found);
        }
        return found;
    }
}
