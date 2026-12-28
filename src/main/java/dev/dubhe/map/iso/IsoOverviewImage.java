package dev.dubhe.map.iso;

import dev.dubhe.map.map.MapDimensionCache;
import it.unimi.dsi.fastutil.longs.LongOpenHashSet;
import org.jspecify.annotations.Nullable;

import java.io.IOException;
import java.util.concurrent.CancellationException;
import java.util.function.BooleanSupplier;

/// 概览只索引有地表的投影瓦片。实际颜色由同一张近景纹理逐级缩小，不再对世界隔格发射射线。
public final class IsoOverviewImage {
    private IsoOverviewImage() {
    }

    public static LongOpenHashSet occupied(int minU, int minV, int maxU, int maxV,
            IsoDimensionCache.@Nullable SyncSnapshot iso, MapDimensionCache.SyncSnapshot flat,
            int minY, int maxY, BooleanSupplier cancelled) throws IOException {
        var result = new LongOpenHashSet();
        var surface = flat.index();
        var shells = iso == null ? null : iso.index();
        int minZ = ((int) Math.floor(IsoProjection.zAt(minV * 64.0, minY)) >> 4) - 1;
        int maxZ = ((int) Math.floor(IsoProjection.zAt((maxV + 1) * 64.0, maxY)) >> 4) + 2;
        // 一次只展开一个磁盘区域，避免远景持有整张地图的所有体素。
        for (int rx = minU >> 3; rx <= maxU >> 3; rx++) {
            for (int rz = minZ >> 5; rz <= (maxZ - 1) >> 5; rz++) {
                if (cancelled.getAsBoolean()) throw new CancellationException();
                int x = rx * 32;
                int z = rz * 32;
                if (shells != null) {
                    for (var shell : shells.readBounds(x, z, x + 32, z + 32)) {
                        if (!shell.isEmpty()) include(result, shell.chunkX(), shell.chunkZ(),
                                shell.floorY() & ~15, shell.maxY(), minU, minV, maxU, maxV);
                    }
                }
                for (var map : surface.readBounds(x, z, x + 32, z + 32)) {
                    var range = map.visibleHeights();
                    if (range.empty()) continue;
                    include(result, map.chunkX(), map.chunkZ(), range.bottom() - (map.slice().cave() ? 3 : 24),
                            range.top(), minU, minV, maxU, maxV);
                }
            }
        }
        return result;
    }

    private static void include(LongOpenHashSet result, int cx, int cz, int bottom, int top,
            int minU, int minV, int maxU, int maxV) {
        int u = cx >> 2;
        if (u < minU || u > maxU) return;
        int first = IsoProjection.tileV(IsoProjection.v(top + 1, cz * 16 - 1));
        int last = IsoProjection.tileV(IsoProjection.v(bottom, cz * 16 + 17));
        for (int v = Math.max(first, minV); v <= Math.min(last, maxV); v++) {
            result.add(IsoProjection.packTile(u, v));
        }
    }
}
