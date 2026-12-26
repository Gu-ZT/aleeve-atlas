package dev.dubhe.map.iso;

import dev.dubhe.map.map.RegionIndex;
import dev.dubhe.map.map.RegionReads;
import it.unimi.dsi.fastutil.ints.Int2ObjectOpenHashMap;
import it.unimi.dsi.fastutil.longs.Long2ObjectLinkedOpenHashMap;
import it.unimi.dsi.fastutil.longs.Long2ObjectOpenHashMap;
import net.minecraft.world.level.ChunkPos;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.io.BufferedInputStream;
import java.io.BufferedOutputStream;
import java.io.DataInputStream;
import java.io.DataOutputStream;
import java.io.IOException;
import java.nio.file.AtomicMoveNotSupportedException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.Iterator;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.locks.LockSupport;
import java.util.zip.GZIPInputStream;
import java.util.zip.GZIPOutputStream;

/// 单维度的 2.5D 区块壳层缓存，按 32×32 区块区域文件持久化至 `iso_chunks/r.<rx>.<rz>.dat`。
public final class IsoDimensionCache {
    private static final Logger LOGGER = LoggerFactory.getLogger("aleeve_atlas/isocache");
    private static final int REGION_SHIFT = 5;
    private static final int REGION_SIZE = 1 << REGION_SHIFT;
    private static final int MAX_LOADED_REGIONS = 24;
    private static final int REGION_MAGIC = 0x4149534F; // "AISO"
    private static final int REGION_FORMAT = 2;

    private final Path isoDir;
    private final Object ioLock = new Object();
    private final Long2ObjectOpenHashMap<IsoChunkShell> chunks = new Long2ObjectOpenHashMap<>();
    private final RegionReads<RegionFile> reads = new RegionReads<>();
    private final Long2ObjectLinkedOpenHashMap<RegionFile> loadedRegions = new Long2ObjectLinkedOpenHashMap<>();
    private long revision;

    public IsoDimensionCache(Path dimensionDir) {
        this.isoDir = dimensionDir.resolve("iso_chunks");
    }

    public Path isoDir() {
        return this.isoDir;
    }

    public synchronized long revision() {
        return this.revision;
    }

    /// 仅对已就绪的区域执行采样或合并，读取中的区域不能被当作未探索区域。
    public synchronized boolean prepare(int chunkX, int chunkZ) {
        int rx = chunkX >> REGION_SHIFT;
        int rz = chunkZ >> REGION_SHIFT;
        long key = ChunkPos.asLong(rx, rz);
        if (this.loadedRegions.containsKey(key)) return true;
        var future = this.reads.request(key, () -> this.readRegion(rx, rz));
        if (future == null || !future.isDone()) return false;
        this.regionFor(rx, rz);
        return true;
    }

    /// 渲染线程查询，可在后续帧重试。
    public synchronized Optional<IsoChunkShell> peek(int x, int z) {
        return this.prepare(x, z) ? this.get(x, z) : Optional.empty();
    }

    /// 烘焙线程在缓存锁外等待，避免解压大区域时阻塞主线程。
    public Optional<IsoChunkShell> forBake(int x, int z) {
        int rx = x >> REGION_SHIFT;
        int rz = z >> REGION_SHIFT;
        long key = ChunkPos.asLong(rx, rz);
        while (true) {
            CompletableFuture<RegionFile> future;
            synchronized (this) {
                if (this.loadedRegions.containsKey(key)) return this.get(x, z);
                future = this.reads.request(key, () -> this.readRegion(rx, rz));
                if (future != null && future.isDone()) return this.get(x, z);
            }
            if (future != null) future.join();
            else LockSupport.parkNanos(1_000_000L);
        }
    }

    public synchronized Optional<IsoChunkShell> get(int chunkX, int chunkZ) {
        long key = ChunkPos.asLong(chunkX, chunkZ);
        IsoChunkShell cached = this.chunks.get(key);
        if (cached != null) {
            this.loadedRegions.getAndMoveToLast(ChunkPos.asLong(chunkX >> REGION_SHIFT, chunkZ >> REGION_SHIFT));
            return Optional.of(cached);
        }
        RegionFile region = this.regionFor(chunkX >> REGION_SHIFT, chunkZ >> REGION_SHIFT);
        IsoChunkShell loaded = region.get(chunkX & (REGION_SIZE - 1), chunkZ & (REGION_SIZE - 1));
        if (loaded != null) {
            this.chunks.put(key, loaded);
            return Optional.of(loaded);
        }
        return Optional.empty();
    }

    public synchronized void put(IsoChunkShell shell) {
        this.revision++;
        long key = ChunkPos.asLong(shell.chunkX(), shell.chunkZ());
        this.chunks.put(key, shell);
        RegionFile region = this.regionFor(shell.chunkX() >> REGION_SHIFT, shell.chunkZ() >> REGION_SHIFT);
        region.put(shell.chunkX() & (REGION_SIZE - 1), shell.chunkZ() & (REGION_SIZE - 1), shell);
        region.dirty = true;
    }

    public synchronized void invalidate(int chunkX, int chunkZ) {
        this.revision++;
        this.chunks.remove(ChunkPos.asLong(chunkX, chunkZ));
        this.regionFor(chunkX >> REGION_SHIFT, chunkZ >> REGION_SHIFT)
                .remove(chunkX & (REGION_SIZE - 1), chunkZ & (REGION_SIZE - 1));
    }

    private record DirtyRegionSnapshot(Path path, List<IsoChunkShell> entries) {
    }

    public void flush() {
        List<DirtyRegionSnapshot> snapshots;
        synchronized (this) {
            snapshots = new ArrayList<>();
            for (RegionFile region : this.loadedRegions.values()) {
                if (region.dirty) {
                    snapshots.add(new DirtyRegionSnapshot(region.path, List.copyOf(region.entries.values())));
                    region.dirty = false;
                }
            }
        }
        if (snapshots.isEmpty()) {
            return;
        }
        synchronized (this.ioLock) {
            for (DirtyRegionSnapshot snapshot : snapshots) {
                RegionFile.writeSnapshot(snapshot.path(), snapshot.entries());
            }
        }
    }

    public synchronized SyncSnapshot snapshotForSync() {
        Map<Path, List<IsoChunkShell>> regions = new HashMap<>();
        for (RegionFile region : this.loadedRegions.values()) {
            regions.put(region.path, List.copyOf(region.entries.values()));
        }
        return new SyncSnapshot(this.isoDir, Map.copyOf(regions));
    }

    public static final class SyncSnapshot {
        private final Path isoDir;
        private final Map<Path, List<IsoChunkShell>> loadedRegions;

        SyncSnapshot(Path isoDir, Map<Path, List<IsoChunkShell>> loadedRegions) {
            this.isoDir = isoDir;
            this.loadedRegions = loadedRegions;
        }

        public RegionIndex<IsoChunkShell> index() throws IOException {
            return new RegionIndex<>(this.isoDir, "dat", this.loadedRegions, path -> {
                RegionFile region = new RegionFile(path);
                region.load();
                return region.entries.values();
            }, IsoChunkShell::chunkX, IsoChunkShell::chunkZ);
        }

        public List<IsoChunkShell> readAll() {
            List<IsoChunkShell> all = new ArrayList<>();
            for (List<IsoChunkShell> list : this.loadedRegions.values()) {
                all.addAll(list);
            }
            if (!Files.isDirectory(this.isoDir)) {
                return all;
            }
            try (var stream = Files.newDirectoryStream(this.isoDir, "r.*.*.dat")) {
                for (Path file : stream) {
                    if (this.loadedRegions.containsKey(file)) {
                        continue;
                    }
                    RegionFile region = new RegionFile(file);
                    region.load();
                    all.addAll(region.entries.values());
                }
            } catch (IOException e) {
                LOGGER.warn("Failed to scan 2.5D iso chunk regions in {}", this.isoDir, e);
            }
            return all;
        }
    }

    private RegionFile readRegion(int regionX, int regionZ) {
        Path path = this.isoDir.resolve("r." + regionX + "." + regionZ + ".dat");
        RegionFile region = new RegionFile(path);
        region.load();
        return region;
    }

    private RegionFile regionFor(int regionX, int regionZ) {
        long regionKey = ChunkPos.asLong(regionX, regionZ);
        RegionFile existing = this.loadedRegions.getAndMoveToLast(regionKey);
        if (existing != null) {
            return existing;
        }
        RegionFile region = this.reads.take(regionKey, () -> this.readRegion(regionX, regionZ));
        this.loadedRegions.put(regionKey, region);
        this.evictIfNeeded();
        return region;
    }

    private void evictIfNeeded() {
        if (this.loadedRegions.size() <= MAX_LOADED_REGIONS) {
            return;
        }
        Iterator<Map.Entry<Long, RegionFile>> it = this.loadedRegions.entrySet().iterator();
        while (this.loadedRegions.size() > MAX_LOADED_REGIONS && it.hasNext()) {
            Map.Entry<Long, RegionFile> entry = it.next();
            RegionFile region = entry.getValue();
            if (region.dirty) {
                region.save();
            }
            for (IsoChunkShell shell : region.entries.values()) {
                this.chunks.remove(ChunkPos.asLong(shell.chunkX(), shell.chunkZ()));
            }
            it.remove();
        }
    }

    private static final class RegionFile {
        private final Path path;
        private final Int2ObjectOpenHashMap<IsoChunkShell> entries = new Int2ObjectOpenHashMap<>();
        private boolean dirty;

        private RegionFile(Path path) {
            this.path = path;
        }

        private IsoChunkShell get(int localX, int localZ) {
            return this.entries.get((localZ << REGION_SHIFT) | localX);
        }

        private void put(int localX, int localZ, IsoChunkShell shell) {
            this.entries.put((localZ << REGION_SHIFT) | localX, shell);
        }

        private void remove(int localX, int localZ) {
            if (this.entries.remove((localZ << REGION_SHIFT) | localX) != null) {
                this.dirty = true;
            }
        }

        private void load() {
            if (!Files.exists(this.path)) {
                return;
            }
            try (DataInputStream in = new DataInputStream(
                    new BufferedInputStream(new GZIPInputStream(Files.newInputStream(this.path))))) {
                int magic = in.readInt();
                int format = in.readInt();
                if (magic != REGION_MAGIC || format != REGION_FORMAT) {
                    throw new IOException("Invalid iso region header");
                }
                int count = in.readInt();
                for (int i = 0; i < count; i++) {
                    IsoChunkShell shell = IsoChunkShell.readFrom(in);
                    int key = ((shell.chunkZ() & (REGION_SIZE - 1)) << REGION_SHIFT)
                            | (shell.chunkX() & (REGION_SIZE - 1));
                    this.entries.put(key, shell);
                }
            } catch (Exception e) {
                LOGGER.warn("Corrupt 2.5D region file {}, quarantining: {}", this.path, e.toString());
                this.entries.clear();
                quarantine(this.path);
            }
        }

        private void save() {
            if (writeSnapshot(this.path, List.copyOf(this.entries.values()))) {
                this.dirty = false;
            }
        }

        private static boolean writeSnapshot(Path path, List<IsoChunkShell> shells) {
            try {
                Files.createDirectories(path.getParent());
                Path temp = path.resolveSibling(path.getFileName() + ".tmp");
                try (DataOutputStream out = new DataOutputStream(
                        new BufferedOutputStream(new GZIPOutputStream(Files.newOutputStream(temp)), 16384))) {
                    out.writeInt(REGION_MAGIC);
                    out.writeInt(REGION_FORMAT);
                    out.writeInt(shells.size());
                    for (IsoChunkShell shell : shells) {
                        shell.writeTo(out);
                    }
                }
                try {
                    Files.move(temp, path, StandardCopyOption.REPLACE_EXISTING,
                            StandardCopyOption.ATOMIC_MOVE);
                } catch (AtomicMoveNotSupportedException e) {
                    Files.move(temp, path, StandardCopyOption.REPLACE_EXISTING);
                }
                return true;
            } catch (IOException e) {
                LOGGER.warn("Failed to save 2.5D region file {}", path, e);
                return false;
            }
        }

        private static void quarantine(Path file) {
            try {
                Files.move(file, file.resolveSibling(file.getFileName() + ".corrupt"),
                        StandardCopyOption.REPLACE_EXISTING);
            } catch (IOException ignored) {
                // 诊断备份失败不影响后续重新采样。
            }
        }
    }
}
