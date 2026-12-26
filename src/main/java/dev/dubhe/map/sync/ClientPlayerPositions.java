package dev.dubhe.map.sync;

import com.mojang.authlib.GameProfile;
import dev.dubhe.map.AleeveAtlas;
import dev.dubhe.map.AtlasSession;
import dev.dubhe.map.network.PlayerPositionPayload;
import dev.dubhe.map.network.TeamSightingsPayload;
import dev.dubhe.map.client.radar.VisibilityGate;
import dev.dubhe.map.team.TeamProviders;
import dev.dubhe.map.config.NonTeamVisibility;
import net.minecraft.client.Minecraft;
import net.minecraft.client.multiplayer.ClientLevel;
import net.minecraft.client.player.RemotePlayer;
import net.minecraft.core.registries.Registries;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.resources.ResourceKey;
import net.minecraft.world.level.Level;
import net.minecraft.world.phys.Vec3;
import net.neoforged.api.distmarker.Dist;
import net.neoforged.bus.api.SubscribeEvent;
import net.neoforged.fml.common.EventBusSubscriber;
import net.neoforged.neoforge.client.event.ClientPlayerNetworkEvent;
import net.neoforged.neoforge.client.event.ClientTickEvent;
import net.neoforged.neoforge.client.network.ClientPacketDistributor;
import net.neoforged.neoforge.network.handling.IPayloadContext;

import java.util.HashMap;
import java.util.HashSet;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;

/// 客户端远端玩家位置缓存与周期上报。
///
/// 按维度保留全部在线远端玩家位置，支持在世界地图中跨维度查看队友；
/// 实际加载的同名实体在当前维度渲染时仍优先，避免重复绘制。
@EventBusSubscriber(modid = AleeveAtlas.MOD_ID, value = Dist.CLIENT)
public final class ClientPlayerPositions {
    private static final int REPORT_INTERVAL_TICKS = 10;
    private static final PositionStore POSITION_STORE = new PositionStore();
    private static final Map<UUID, RemotePlayer> PROXY_PLAYERS = new HashMap<>();
    private static final TeamSightingsCache SIGHTINGS = new TeamSightingsCache();
    private static ClientLevel proxyLevel;
    private static int ticks;
    private static int nextProxyEntityId;

    private ClientPlayerPositions() {
    }

    record TrackedPosition(UUID playerId, String playerName, String dimensionId,
            double x, double y, double z) {
    }

    static final class PositionStore {
        private final Map<UUID, TrackedPosition> entries = new HashMap<>();

        boolean apply(PlayerPositionPayload payload) {
            if (payload.removal()) {
                TrackedPosition existing = this.entries.get(payload.playerId());
                if (existing != null && existing.dimensionId().equals(payload.dimensionId())) {
                    this.entries.remove(payload.playerId());
                    return true;
                }
                return false;
            }
            this.entries.put(payload.playerId(), new TrackedPosition(
                    payload.playerId(), payload.playerName(), payload.dimensionId(),
                    payload.x(), payload.y(), payload.z()));
            return false;
        }

        List<TrackedPosition> inDimension(String dimensionId) {
            List<TrackedPosition> result = new ArrayList<>();
            for (TrackedPosition tracked : this.entries.values()) {
                if (tracked.dimensionId().equals(dimensionId)) {
                    result.add(tracked);
                }
            }
            return result;
        }

        Set<String> dimensions() {
            Set<String> dims = new HashSet<>();
            for (TrackedPosition tracked : this.entries.values()) {
                dims.add(tracked.dimensionId());
            }
            return dims;
        }

        void clear() {
            this.entries.clear();
        }
    }

    /// 为远端占位玩家分配非零负实体 ID，避免 MC 26.4+ 中 getId()/equals()/hashCode() 抛异常，
    /// 并与服务端分配的正实体 ID 空间隔离。
    static int nextProxyEntityId(int current) {
        return current == Integer.MIN_VALUE ? -1 : current - 1;
    }

    private static int allocateProxyEntityId() {
        nextProxyEntityId = nextProxyEntityId(nextProxyEntityId);
        return nextProxyEntityId;
    }

    /// 接收服务端转发的位置；跨维度位置一并保留，移除包仅在维度匹配时清除。
    public static void handle(PlayerPositionPayload payload, IPayloadContext context) {
        boolean removed = POSITION_STORE.apply(payload);
        if (removed) {
            PROXY_PLAYERS.remove(payload.playerId());
            return;
        }
        if (payload.removal()) {
            return;
        }
        Minecraft minecraft = Minecraft.getInstance();
        if (minecraft.level != null) {
            proxyFor(minecraft.level, new TrackedPosition(payload.playerId(), payload.playerName(),
                    payload.dimensionId(), payload.x(), payload.y(), payload.z()));
        }
    }

    private static RemotePlayer proxyFor(ClientLevel level, TrackedPosition tracked) {
        if (proxyLevel != level) {
            PROXY_PLAYERS.clear();
            proxyLevel = level;
        }
        RemotePlayer remote = PROXY_PLAYERS.computeIfAbsent(tracked.playerId(), id -> {
            RemotePlayer created = new RemotePlayer(level,
                    new GameProfile(id, tracked.playerName()));
            created.setId(allocateProxyEntityId());
            return created;
        });
        remote.setPos(tracked.x(), tracked.y(), tracked.z());
        return remote;
    }

    /// 当前维度的远端玩家，供小地图雷达合并到实体列表。
    public static List<RemotePlayer> remotePlayers() {
        Minecraft minecraft = Minecraft.getInstance();
        if (minecraft.level == null) {
            return List.of();
        }
        return remotePlayersIn(minecraft.level.dimension());
    }

    /// 指定维度的远端玩家列表（供世界地图跨维度查看使用）。
    public static List<RemotePlayer> remotePlayersIn(ResourceKey<Level> dimension) {
        Minecraft minecraft = Minecraft.getInstance();
        if (minecraft.level == null || dimension == null) {
            return List.of();
        }
        String dimensionId = dimension.location().toString();
        List<RemotePlayer> result = new ArrayList<>();
        for (TrackedPosition tracked : POSITION_STORE.inDimension(dimensionId)) {
            result.add(proxyFor(minecraft.level, tracked));
        }
        return result;
    }

    /// 共享视野只接受当前队友的快照；跨维度保存以便世界地图切换维度时查看。
    public static void handleSightings(TeamSightingsPayload payload, IPayloadContext context) {
        Minecraft minecraft = Minecraft.getInstance();
        if (minecraft.player == null
                || !TeamProviders.active().sameTeam(minecraft.player.getUUID(), payload.observerId())) {
            return;
        }
        SIGHTINGS.updateAll(payload, System.currentTimeMillis());
        for (PlayerPositionPayload sighting : payload.sightings()) {
            handle(sighting, context);
        }
    }

    public static boolean sharedVisible(UUID target) {
        Minecraft minecraft = Minecraft.getInstance();
        return minecraft.level != null && sharedVisible(target, minecraft.level.dimension());
    }

    public static boolean sharedVisible(UUID target, ResourceKey<Level> dimension) {
        Minecraft minecraft = Minecraft.getInstance();
        return minecraft.player != null && dimension != null
                && AtlasSession.nonTeamVisibility() != NonTeamVisibility.NEVER
                && SIGHTINGS.visibleIn(target, dimension.location().toString(),
                        observer -> TeamProviders.active().sameTeam(minecraft.player.getUUID(), observer),
                        System.currentTimeMillis());
    }

    public static List<ResourceKey<Level>> knownDimensions() {
        List<ResourceKey<Level>> result = new ArrayList<>();
        for (String raw : POSITION_STORE.dimensions()) {
            ResourceLocation id = ResourceLocation.tryParse(raw);
            if (id != null) {
                result.add(ResourceKey.create(Registries.DIMENSION, id));
            }
        }
        return result;
    }

    public static int teammateCountIn(ResourceKey<Level> dimension) {
        Minecraft minecraft = Minecraft.getInstance();
        if (minecraft.player == null || dimension == null) {
            return 0;
        }
        UUID self = minecraft.player.getUUID();
        int count = 0;
        for (TrackedPosition tracked : POSITION_STORE.inDimension(dimension.location().toString())) {
            if (!tracked.playerId().equals(self)
                    && TeamProviders.active().sameTeam(self, tracked.playerId())) {
                count++;
            }
        }
        return count;
    }

    public static Vec3 firstTeammatePositionIn(ResourceKey<Level> dimension) {
        Minecraft minecraft = Minecraft.getInstance();
        if (minecraft.player == null || dimension == null) {
            return null;
        }
        UUID self = minecraft.player.getUUID();
        for (TrackedPosition tracked : POSITION_STORE.inDimension(dimension.location().toString())) {
            if (!tracked.playerId().equals(self)
                    && TeamProviders.active().sameTeam(self, tracked.playerId())) {
                return new Vec3(tracked.x(), tracked.y(), tracked.z());
            }
        }
        return null;
    }

    @SubscribeEvent
    public static void onClientTick(ClientTickEvent.Post event) {
        if (!AtlasSession.synchronizedMode()) {
            return;
        }
        Minecraft minecraft = Minecraft.getInstance();
        if (minecraft.player == null || minecraft.level == null) {
            return;
        }
        if (++ticks < REPORT_INTERVAL_TICKS) {
            return;
        }
        ticks = 0;
        var connection = minecraft.getConnection();
        if (connection == null || !connection.hasChannel(PlayerPositionPayload.TYPE)) {
            return;
        }
        String currentDimension = minecraft.level.dimension().location().toString();
        ClientPacketDistributor.sendToServer(new PlayerPositionPayload(
                minecraft.player.getUUID(), minecraft.player.getGameProfile().getName(),
                currentDimension,
                minecraft.player.getX(), minecraft.player.getY(), minecraft.player.getZ(), false));
        if (connection.hasChannel(TeamSightingsPayload.TYPE)) {
            List<PlayerPositionPayload> sightings = new ArrayList<>();
            for (var target : minecraft.level.players()) {
                if (target == minecraft.player || TeamProviders.active()
                        .sameTeam(target.getUUID(), minecraft.player.getUUID())) {
                    continue;
                }
                // 只上报本机实际观察结果，不能把队友共享的视野再次转发形成回路。
                if (VisibilityGate.localOpacity(minecraft.level, minecraft.player, target) > 0.0F) {
                    sightings.add(new PlayerPositionPayload(target.getUUID(), target.getGameProfile().getName(),
                            currentDimension, target.getX(), target.getY(), target.getZ(), false));
                    if (sightings.size() == TeamSightingsPayload.MAX_SIGHTINGS) {
                        break;
                    }
                }
            }
            ClientPacketDistributor.sendToServer(new TeamSightingsPayload(minecraft.player.getUUID(), sightings));
        }
    }

    @SubscribeEvent
    public static void onLoggingOut(ClientPlayerNetworkEvent.LoggingOut event) {
        POSITION_STORE.clear();
        PROXY_PLAYERS.clear();
        SIGHTINGS.clear();
        proxyLevel = null;
        ticks = 0;
        nextProxyEntityId = 0;
    }
}
