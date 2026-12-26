package dev.dubhe.map.map;

import it.unimi.dsi.fastutil.longs.Long2ObjectOpenHashMap;
import net.minecraft.world.level.ChunkPos;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Collection;
import java.util.List;
import java.util.Map;
import java.util.function.Function;
import java.util.function.ToIntFunction;

/// 一次概览任务只扫描一次区域目录。内存快照（包括已清空的区域）优先于同名磁盘文件。
public final class RegionIndex<T> {
    private final Long2ObjectOpenHashMap<Path> regions = new Long2ObjectOpenHashMap<>();
    private final Map<Path, List<T>> resident;
    private final Function<Path, Collection<T>> reader;
    private final ToIntFunction<T> chunkX;
    private final ToIntFunction<T> chunkZ;

    public RegionIndex(Path directory, String suffix, Map<Path, List<T>> resident,
            Function<Path, Collection<T>> reader, ToIntFunction<T> chunkX, ToIntFunction<T> chunkZ) throws IOException {
        this.resident = resident;
        this.reader = reader;
        this.chunkX = chunkX;
        this.chunkZ = chunkZ;
        if (Files.isDirectory(directory)) {
            try (var paths = Files.newDirectoryStream(directory, "r.*.*." + suffix)) {
                for (Path path : paths) this.include(path);
            }
        }
        for (Path path : resident.keySet()) this.include(path);
    }

    private void include(Path path) {
        String[] parts = path.getFileName().toString().split("\\.");
        if (parts.length != 4) return;
        try {
            this.regions.put(ChunkPos.asLong(Integer.parseInt(parts[1]), Integer.parseInt(parts[2])), path);
        } catch (NumberFormatException ignored) {
            // 忽略不含合法坐标的文件。
        }
    }

    public List<T> readBounds(int minX, int minZ, int maxX, int maxZ) {
        List<T> result = new ArrayList<>();
        if (minX >= maxX || minZ >= maxZ) return result;
        for (int rx = minX >> 5; rx <= (maxX - 1) >> 5; rx++) {
            for (int rz = minZ >> 5; rz <= (maxZ - 1) >> 5; rz++) {
                Path path = this.regions.get(ChunkPos.asLong(rx, rz));
                if (path == null) continue;
                var entries = this.resident.get(path);
                for (T item : entries != null ? entries : this.reader.apply(path)) {
                    int x = this.chunkX.applyAsInt(item);
                    int z = this.chunkZ.applyAsInt(item);
                    if (x >= minX && x < maxX && z >= minZ && z < maxZ) result.add(item);
                }
            }
        }
        return result;
    }
}
