package dev.dubhe.map.client.radar;

import net.minecraft.network.chat.Component;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.entity.Mob;
import net.minecraft.world.entity.MobCategory;
import net.minecraft.world.entity.item.ItemEntity;
import net.minecraft.world.entity.monster.Enemy;
import net.minecraft.world.entity.player.Player;

import java.util.Locale;

/// 实体雷达分类。
public enum RadarCategory {
    PLAYER,
    HOSTILE,
    FRIENDLY,
    /// 极小型环境生物（蝙蝠等），可独立开关。
    AMBIENT,
    ITEM,
    MISC;

    /// 保留继承的配置值，仅在绘制时缩小其他实体的标记。
    public int dotDiameter(int configuredSize) {
        return this == MISC ? Math.max(2, Math.round(configuredSize * 0.6F)) : configuredSize;
    }

    /// 类别的玩家可见名称。
    public Component displayName() {
        return Component.translatable(
                "aleeve_atlas.radar.category." + name().toLowerCase(Locale.ROOT));
    }

    /// 判定一个实体属于哪一类雷达标记；不参与雷达的实体返回 {@code null}。
    public static RadarCategory classify(Entity entity) {
        if (entity instanceof Player) {
            return PLAYER;
        }
        if (entity instanceof ItemEntity) {
            return ITEM;
        }
        if (entity instanceof LivingEntity living) {
            MobCategory category = living.getType().getCategory();
            if (category == MobCategory.MONSTER || living instanceof Enemy) {
                return HOSTILE;
            }
            // 极小型环境生物独立分类，可由配置单独过滤。
            if (category == MobCategory.AMBIENT) {
                return AMBIENT;
            }
            // 村民、铁傀儡等生物也使用 MISC 生成分类；盔甲架是 LivingEntity，但不是 Mob。
            if (living instanceof Mob || category == MobCategory.CREATURE
                    || category == MobCategory.WATER_CREATURE
                    || category == MobCategory.WATER_AMBIENT
                    || category == MobCategory.UNDERGROUND_WATER_CREATURE) {
                return FRIENDLY;
            }
            return MISC;
        }
        return MISC;
    }
}
