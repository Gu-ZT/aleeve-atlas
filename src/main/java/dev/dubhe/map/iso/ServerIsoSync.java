package dev.dubhe.map.iso;

import dev.dubhe.map.AleeveAtlas;
import dev.dubhe.map.sync.BatchTracker;
import dev.dubhe.map.team.TeamProviders;
import net.minecraft.server.level.ServerPlayer;
import net.neoforged.neoforge.network.PacketDistributor;
import net.neoforged.neoforge.network.handling.IPayloadContext;

import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;

/// 服务端 2.5D 壳层同步转发器。
///
/// 与 {@link dev.dubhe.map.sync.ServerMapSync} 保持完全一致的无状态中继原则：
/// 服务端不加载任何区块、不读取世界存档、不持久化地图数据，仅聚合摘要并转发同队客户端差异。
public final class ServerIsoSync {
    private static final Map<Key, Aggregation> PENDING = new ConcurrentHashMap<>();
    private static final long AGGREGATION_TIMEOUT_MILLIS = 60_000L;

    private ServerIsoSync() {
    }

    public static void handleDigest(IsoSyncPayloads.IsoDigestPayload payload, IPayloadContext context) {
        if (!AleeveAtlas.CONFIG.sync.enabled) {
            return;
        }
        if (!(context.player() instanceof ServerPlayer sender)) {
            return;
        }
        Key key = new Key(sender.getUUID(), payload.dimensionId());
        long now = System.currentTimeMillis();
        List<IsoSyncPayloads.DigestEntry> completed;
        synchronized (PENDING) {
            PENDING.entrySet().removeIf(entry -> now - entry.getValue().lastUpdateMillis()
                    > AGGREGATION_TIMEOUT_MILLIS);
            Aggregation agg = PENDING.computeIfAbsent(key, ignored -> new Aggregation(payload.batchCount()));
            agg.add(payload.batchIndex(), payload.entries(), payload.batchCount(), now);
            if (!agg.complete()) {
                return;
            }
            PENDING.remove(key);
            completed = agg.entries();
        }

        for (ServerPlayer teammate : sender.level().getServer().getPlayerList().getPlayers()) {
            if (teammate == sender || !teammate.connection.hasChannel(IsoSyncPayloads.IsoDigestPayload.TYPE)
                    || !TeamProviders.active().sameTeam(sender.getUUID(), teammate.getUUID())) {
                continue;
            }
            for (IsoSyncPayloads.IsoDigestPayload packet : IsoSyncPayloads.IsoDigestPayload.split(
                    payload.dimensionId(), completed, sender.getUUID())) {
                PacketDistributor.sendToPlayer(teammate, packet);
            }
        }
    }

    public static void handleDelta(IsoSyncPayloads.IsoDeltaPayload payload, IPayloadContext context) {
        context.enqueueWork(() -> forwardDelta(payload, context));
    }

    private static void forwardDelta(IsoSyncPayloads.IsoDeltaPayload payload, IPayloadContext context) {
        if (!AleeveAtlas.CONFIG.sync.enabled) {
            return;
        }
        if (!(context.player() instanceof ServerPlayer sender)) {
            return;
        }
        UUID targetId = payload.targetPlayer();
        if (targetId == null) {
            return;
        }
        ServerPlayer target = sender.level().getServer().getPlayerList().getPlayer(targetId);
        if (target != null && target != sender
                && target.connection.hasChannel(IsoSyncPayloads.IsoDeltaPayload.TYPE)
                && TeamProviders.active().sameTeam(sender.getUUID(), target.getUUID())) {
            PacketDistributor.sendToPlayer(target, payload);
        }
    }

    public static void clear(UUID playerId) {
        PENDING.keySet().removeIf(key -> key.playerId().equals(playerId));
    }

    private record Key(UUID playerId, String dimensionId) {
    }

    private static final class Aggregation {
        private final BatchTracker tracker;
        private final Map<Integer, List<IsoSyncPayloads.DigestEntry>> batches = new ConcurrentHashMap<>();

        private Aggregation(int expectedBatches) {
            this.tracker = new BatchTracker(expectedBatches, System.currentTimeMillis());
        }

        private void add(int index, List<IsoSyncPayloads.DigestEntry> entries, int batchCount, long now) {
            this.batches.put(index, entries);
            this.tracker.add(index, batchCount, now);
        }

        private long lastUpdateMillis() {
            return this.tracker.lastUpdateMillis();
        }

        private boolean complete() {
            return this.tracker.complete();
        }

        private List<IsoSyncPayloads.DigestEntry> entries() {
            return this.batches.values().stream().flatMap(List::stream).toList();
        }
    }
}
