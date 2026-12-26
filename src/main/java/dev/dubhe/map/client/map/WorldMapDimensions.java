package dev.dubhe.map.client.map;

import net.minecraft.network.chat.Component;
import net.minecraft.resources.ResourceKey;
import net.minecraft.world.level.Level;

import java.util.ArrayList;
import java.util.Collection;
import java.util.Comparator;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;

/// 世界地图跨维度列表汇总、坐标换算与维度名称解析。
final class WorldMapDimensions {
    private WorldMapDimensions() {
    }

    /// 汇总可选维度并去重排序：主世界、下界、末地优先，其余按 ID 字典序排列。
    static List<ResourceKey<Level>> collect(ResourceKey<Level> current,
            Collection<ResourceKey<Level>> serverLevels,
            Collection<ResourceKey<Level>> teammateDims,
            Collection<ResourceKey<Level>> cachedDims,
            Collection<ResourceKey<Level>> waypointDims) {
        Set<ResourceKey<Level>> merged = new LinkedHashSet<>();
        if (current != null) {
            merged.add(current);
        }
        addAll(merged, serverLevels);
        addAll(merged, teammateDims);
        addAll(merged, cachedDims);
        addAll(merged, waypointDims);

        List<ResourceKey<Level>> ordered = new ArrayList<>();
        moveIfPresent(merged, ordered, Level.OVERWORLD);
        moveIfPresent(merged, ordered, Level.NETHER);
        moveIfPresent(merged, ordered, Level.END);

        List<ResourceKey<Level>> extras = new ArrayList<>(merged);
        extras.sort(Comparator.comparing(dim -> dim.identifier().toString()));
        ordered.addAll(extras);
        return ordered;
    }

    /// 主世界与下界之间按 8:1 换算中心点；其余跨维度切换返回 null。
    static double[] scaledCenter(ResourceKey<Level> from, ResourceKey<Level> to, double x, double z) {
        if (from == null || to == null) {
            return null;
        }
        if (from.equals(to)) {
            return new double[] { x, z };
        }
        if (Level.OVERWORLD.equals(from) && Level.NETHER.equals(to)) {
            return new double[] { x / 8.0, z / 8.0 };
        }
        if (Level.NETHER.equals(from) && Level.OVERWORLD.equals(to)) {
            return new double[] { x * 8.0, z * 8.0 };
        }
        return null;
    }

    static Component displayName(ResourceKey<Level> dimension) {
        if (Level.OVERWORLD.equals(dimension)) {
            return Component.translatable("aleeve_atlas.dimension.overworld");
        }
        if (Level.NETHER.equals(dimension)) {
            return Component.translatable("aleeve_atlas.dimension.the_nether");
        }
        if (Level.END.equals(dimension)) {
            return Component.translatable("aleeve_atlas.dimension.the_end");
        }
        String key = "dimension." + dimension.identifier().getNamespace()
                + "." + dimension.identifier().getPath();
        return Component.translatableWithFallback(key, dimension.identifier().toString());
    }

    private static void addAll(Set<ResourceKey<Level>> target, Collection<ResourceKey<Level>> source) {
        if (source == null) {
            return;
        }
        for (ResourceKey<Level> dimension : source) {
            if (dimension != null) {
                target.add(dimension);
            }
        }
    }

    private static void moveIfPresent(Set<ResourceKey<Level>> source,
            List<ResourceKey<Level>> target, ResourceKey<Level> dimension) {
        if (source.remove(dimension)) {
            target.add(dimension);
        }
    }
}
