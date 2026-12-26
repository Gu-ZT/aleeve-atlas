package dev.dubhe.map.client.iso;

import dev.dubhe.map.AtlasSession;
import dev.dubhe.map.client.map.AtlasClientMap;
import dev.dubhe.map.client.map.ClientMapManager;
import dev.dubhe.map.client.map.WorldMapScreen;
import dev.dubhe.map.iso.IsoChunkShell;
import dev.dubhe.map.iso.IsoDimensionCache;
import dev.dubhe.map.iso.IsoSyncPayloads;
import dev.dubhe.map.sync.BatchTracker;
import net.minecraft.client.Minecraft;
import net.minecraft.network.protocol.common.custom.CustomPacketPayload;
import net.minecraft.resources.ResourceKey;
import net.minecraft.world.level.ChunkPos;
import net.minecraft.world.level.Level;
import net.neoforged.neoforge.client.network.ClientPacketDistributor;
import net.neoforged.neoforge.network.handling.IPayloadContext;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.io.ByteArrayOutputStream;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Queue;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ArrayBlockingQueue;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ConcurrentLinkedQueue;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/// 客户端 2.5D 壳层同步：向队友上报 3D 摘要、按需压缩回传缺失壳层、接收分片并触发瓦片重烘焙。
public final class ClientIsoSync {
    private static final Logger LOGGER = LoggerFactory.getLogger("aleeve_atlas/isosync");
    private static final long PART_TIMEOUT_MS = 60_000L;
    private static final dev.dubhe.map.sync.SyncBudget BUDGET = new dev.dubhe.map.sync.SyncBudget();
    private static volatile Session session = new Session();

    private ClientIsoSync() {
    }

    private static final class Session {
        final ExecutorService worker = Executors.newSingleThreadExecutor(task -> {
            Thread t = new Thread(task, "Atlas iso map sync");
            t.setDaemon(true);
            return t;
        });
        final ArrayBlockingQueue<Outgoing> outgoing = new ArrayBlockingQueue<>(32);
        final Queue<PendingWrite> writes = new ConcurrentLinkedQueue<>();
        final Map<Key, DigestAssembly> digests = new HashMap<>();
        final Map<PartKey, PartAssembly> parts = new ConcurrentHashMap<>();
        final Set<Key> working = new HashSet<>();
    }

    private record Key(UUID player, String dimension) {
    }

    private record PartKey(String dimension, int chunkX, int chunkZ, long version) {
    }

    private record Outgoing(CustomPacketPayload packet, Key completed) {
    }

    private record PendingWrite(String dimension, IsoChunkShell shell) {
    }

    public static void reportLocalDigestFor(ResourceKey<Level> targetDimension) {
        if (!AtlasSession.synchronizedMode() || targetDimension == null) {
            return;
        }
        Minecraft minecraft = Minecraft.getInstance();
        if (minecraft.getConnection() == null
                || !minecraft.getConnection().hasChannel(IsoSyncPayloads.IsoDigestPayload.TYPE)) {
            return;
        }
        ClientMapManager manager = AtlasClientMap.manager();
        if (manager == null || minecraft.player == null || minecraft.level == null) {
            return;
        }
        String dimension = targetDimension.identifier().toString();
        IsoDimensionCache cache = manager.syncIsoCache(dimension);
        if (cache == null) {
            return;
        }
        Key key = new Key(minecraft.player.getUUID(), dimension);
        Session current = session;
        if (!current.working.add(key)) {
            return;
        }
        IsoDimensionCache.SyncSnapshot snapshot = cache.snapshotForSync();
        current.worker.execute(() -> {
            try {
                List<IsoSyncPayloads.DigestEntry> entries = snapshot.readAll().stream()
                        .map(s -> new IsoSyncPayloads.DigestEntry(s.chunkX(), s.chunkZ(), s.version()))
                        .toList();
                for (IsoSyncPayloads.IsoDigestPayload packet : IsoSyncPayloads.IsoDigestPayload.split(
                        dimension, entries, key.player())) {
                    current.outgoing.put(new Outgoing(packet, null));
                }
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
            } catch (Exception e) {
                LOGGER.warn("Failed to read 2.5D digest for {}", dimension, e);
            } finally {
                finish(current, key);
            }
        });
    }

    public static void handleDigest(IsoSyncPayloads.IsoDigestPayload payload, IPayloadContext context) {
        if (!AtlasSession.synchronizedMode() || payload.senderId() == null) {
            return;
        }
        Session current = session;
        long now = System.currentTimeMillis();
        current.digests.values().removeIf(v -> v.expired(now));
        Key key = new Key(payload.senderId(), payload.dimensionId());
        List<IsoSyncPayloads.DigestEntry> entries = current.digests
                .computeIfAbsent(key, ignored -> new DigestAssembly()).add(payload, now);
        if (entries == null) {
            return;
        }
        current.digests.remove(key);
        ClientMapManager manager = AtlasClientMap.manager();
        IsoDimensionCache cache = manager == null ? null : manager.syncIsoCache(payload.dimensionId());
        if (cache == null || !current.working.add(key)) {
            return;
        }
        IsoDimensionCache.SyncSnapshot snapshot = cache.snapshotForSync();
        current.worker.execute(() -> {
            try {
                Map<Long, Long> theirVersions = new HashMap<>();
                for (IsoSyncPayloads.DigestEntry entry : entries) {
                    theirVersions.merge(ChunkPos.asLong(entry.chunkX(), entry.chunkZ()), entry.version(), Math::max);
                }
                for (IsoChunkShell shell : snapshot.readAll()) {
                    if (Thread.currentThread().isInterrupted()) {
                        return;
                    }
                    Long their = theirVersions.get(ChunkPos.asLong(shell.chunkX(), shell.chunkZ()));
                    if (their != null && their >= shell.version()) {
                        continue;
                    }
                    byte[] compressed = shell.compress();
                    if (compressed.length > IsoSyncPayloads.MAX_PART_BYTES * IsoSyncPayloads.MAX_PARTS) {
                        continue;
                    }
                    for (IsoSyncPayloads.IsoDeltaPayload packet : IsoSyncPayloads.IsoDeltaPayload.split(
                            key.dimension(), shell.chunkX(), shell.chunkZ(), shell.version(),
                            compressed, key.player())) {
                        current.outgoing.put(new Outgoing(packet, null));
                    }
                }
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
            } catch (Exception e) {
                LOGGER.warn("Failed to prepare 2.5D transfer to {}", key, e);
            } finally {
                finish(current, key);
            }
        });
    }

    /// 网络线程接收 3D 壳层分片，拼齐后解压并排入主线程写入队列。
    public static void handleDelta(IsoSyncPayloads.IsoDeltaPayload payload, IPayloadContext context) {
        if (!AtlasSession.synchronizedMode()) {
            return;
        }
        Session current = session;
        byte[] full;
        if (payload.partCount() == 1) {
            full = payload.data();
        } else {
            long now = System.currentTimeMillis();
            current.parts.values().removeIf(p -> p.expired(now));
            PartKey pk = new PartKey(payload.dimensionId(), payload.chunkX(), payload.chunkZ(), payload.version());
            PartAssembly assembly = current.parts.computeIfAbsent(pk, ignored -> new PartAssembly(payload.partCount()));
            full = assembly.add(payload.partIndex(), payload.data(), now);
            if (full == null) {
                return;
            }
            current.parts.remove(pk);
        }
        try {
            IsoChunkShell shell = IsoChunkShell.decompress(full);
            shell.setVersion(payload.version());
            current.writes.add(new PendingWrite(payload.dimensionId(), shell));
        } catch (Exception e) {
            LOGGER.warn("Failed to decompress 2.5D chunk {},{}", payload.chunkX(), payload.chunkZ(), e);
        }
    }

    public static void tick() {
        if (!AtlasSession.synchronizedMode()) {
            return;
        }
        Session current = session;
        BUDGET.beginTick();
        Outgoing next;
        while ((next = current.outgoing.peek()) != null) {
            if (next.completed != null) {
                current.working.remove(next.completed);
                current.outgoing.poll();
                continue;
            }
            int bytes = estimate(next.packet);
            if (!BUDGET.canSend(bytes)) {
                break;
            }
            ClientPacketDistributor.sendToServer(next.packet);
            current.outgoing.poll();
            BUDGET.record(bytes);
        }

        ClientMapManager manager = AtlasClientMap.manager();
        Minecraft minecraft = Minecraft.getInstance();
        if (manager == null || minecraft.level == null) {
            return;
        }
        String currentDim = minecraft.level.dimension().identifier().toString();
        boolean updated = false;
        for (int i = 0; i < 8; i++) {
            PendingWrite write = current.writes.poll();
            if (write == null) {
                break;
            }
            IsoDimensionCache cache = manager.syncIsoCache(write.dimension);
            if (cache == null) {
                continue;
            }
            if (!cache.prepare(write.shell.chunkX(), write.shell.chunkZ())) {
                current.writes.add(write);
                continue;
            }
            var existing = cache.get(write.shell.chunkX(), write.shell.chunkZ());
            if (existing.isPresent() && existing.get().version() >= write.shell.version()) {
                continue;
            }
            cache.put(write.shell);
            if (existing.isPresent() && write.shell.sameContents(existing.get())) continue;
            manager.invalidateIsoChunk(write.dimension, write.shell.chunkX(), write.shell.chunkZ(),
                    minecraft.level.getMinY(), minecraft.level.getMaxY());
            updated = true;
        }
        if (updated) {
            WorldMapScreen.onMapDataChanged();
        }
    }

    public static void clear() {
        Session old = session;
        session = new Session();
        old.worker.shutdownNow();
        BUDGET.reset();
    }

    private static int estimate(CustomPacketPayload packet) {
        if (packet instanceof IsoSyncPayloads.IsoDigestPayload digest) {
            return 320 + digest.entries().size() * 18;
        }
        if (packet instanceof IsoSyncPayloads.IsoDeltaPayload delta) {
            return 320 + delta.data().length;
        }
        return 320;
    }

    private static void finish(Session current, Key key) {
        try {
            current.outgoing.put(new Outgoing(null, key));
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        }
    }

    private static final class DigestAssembly {
        private BatchTracker tracker;
        private final Map<Integer, List<IsoSyncPayloads.DigestEntry>> batches = new HashMap<>();

        List<IsoSyncPayloads.DigestEntry> add(IsoSyncPayloads.IsoDigestPayload payload, long now) {
            if (this.tracker == null) {
                this.tracker = new BatchTracker(payload.batchCount(), now);
            }
            this.batches.put(payload.batchIndex(), payload.entries());
            this.tracker.add(payload.batchIndex(), payload.batchCount(), now);
            if (!this.tracker.complete()) {
                return null;
            }
            return this.batches.values().stream().flatMap(List::stream).toList();
        }

        boolean expired(long now) {
            return this.tracker != null && now - this.tracker.lastUpdateMillis() > PART_TIMEOUT_MS;
        }
    }

    private static final class PartAssembly {
        private final byte[][] parts;
        private int received;
        private long lastUpdate = System.currentTimeMillis();

        PartAssembly(int count) {
            this.parts = new byte[count][];
        }

        synchronized byte[] add(int index, byte[] data, long now) {
            this.lastUpdate = now;
            if (this.parts[index] == null) {
                this.parts[index] = data;
                this.received++;
            }
            if (this.received < this.parts.length) {
                return null;
            }
            ByteArrayOutputStream out = new ByteArrayOutputStream();
            for (byte[] p : this.parts) {
                out.writeBytes(p);
            }
            return out.toByteArray();
        }

        boolean expired(long now) {
            return now - this.lastUpdate > PART_TIMEOUT_MS;
        }
    }
}
