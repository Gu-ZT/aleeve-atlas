package dev.dubhe.map.client.map;

import dev.dubhe.map.AleeveAtlas;
import dev.dubhe.map.client.iso.IsoTileManager;
import dev.dubhe.map.config.AtlasClientConfigs;
import dev.dubhe.map.config.CaveMapMode;
import dev.dubhe.map.config.MapColorScheme;
import dev.dubhe.map.iso.IsoChunkShell;
import dev.dubhe.map.iso.IsoDimensionCache;
import dev.dubhe.map.iso.IsoProjection;
import dev.dubhe.map.map.CaveMode;
import dev.dubhe.map.map.MapSlice;
import dev.dubhe.map.map.ChunkMapData;
import dev.dubhe.map.map.ChunkMapSampler;
import dev.dubhe.map.map.DirtyChunks;
import dev.dubhe.map.map.MapDimensionCache;
import dev.dubhe.map.storage.AtlasPaths;
import dev.dubhe.map.storage.ServerKey;
import net.minecraft.client.Minecraft;
import net.minecraft.client.multiplayer.ClientLevel;
import net.minecraft.resources.ResourceKey;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.core.registries.Registries;
import net.minecraft.world.level.ChunkPos;
import net.minecraft.world.level.Level;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.atomic.AtomicBoolean;

/// 客户端地图数据管理器。
///
/// 负责：按「服务器标识 → 维度」隔离地图缓存、按 tick 限速采样玩家周围区块、
/// 把采样结果写入小地图纹理。采样仅在区块加载时进行，稳态跑图不重复采样。
public final class ClientMapManager {
    private static final Logger LOGGER = LoggerFactory.getLogger("aleeve_atlas/clientmap");
    /// 每 tick 最多采样的区块数，避免集中采样造成掉帧。
    private static final int SAMPLES_PER_TICK = 4;
    /// 每 tick 最多捕获的 2.5D 壳层区块数。
    private static final int ISO_SAMPLES_PER_TICK = 3;
    private static final int MAX_ISO_RADIUS = 12;
    private static final int[] RINGS = ringOffsets(MAX_ISO_RADIUS);

    /// 仅控制区块捕获的先后顺序，与世界地图的采样精度无关。每个坐标只走一次。
    static int[] ringOffsets(int radius) {
        int side = radius * 2 + 1;
        int[] result = new int[side * side];
        int i = 0;
        for (int r = 0; r <= radius; r++) {
            for (int dx = -r; dx <= r; dx++) {
                for (int dz = -r; dz <= r; dz++) {
                    if (Math.max(Math.abs(dx), Math.abs(dz)) == r) result[i++] = (dx << 16) | (dz & 0xffff);
                }
            }
        }
        return result;
    }

    /// 每 tick 采样与 2.5D 壳层捕获的软时间预算（纳秒），超出后推迟到下一 tick。
    private static final long TICK_SAMPLE_BUDGET_NS = 2_000_000L;
    /// 后台磁盘写盘单线程执行器，避免周期性 GZIP 压缩阻塞客户端渲染线程。
    private static final ExecutorService FLUSH_EXECUTOR = Executors.newSingleThreadExecutor(r -> {
        Thread t = new Thread(r, "aleeve-atlas-flush");
        t.setDaemon(true);
        return t;
    });
    /// 小地图采样半径，额外覆盖方形旋转所需的对角线范围。
    public static final int VIEW_CHUNK_RADIUS = 6;
    /// 待重新采样的区块：方块变更时由 {@code ClientLevelMixin} 标记。
    ///
    /// 以 {@link ChunkPos#pack()} 编码为键。标记与消费都在客户端主线程：
    /// 标记来自方块更新包处理，消费来自客户端 tick，无需并发容器。
    private static final DirtyChunks DIRTY_SURFACE_CHUNKS = new DirtyChunks();
    private static final DirtyChunks DIRTY_CAVE_CHUNKS = new DirtyChunks();
    private static final DirtyChunks DIRTY_ISO_CHUNKS = new DirtyChunks();
    private static final DirtyChunks ISO_LIGHT = new DirtyChunks();
    private static final DirtyChunks SURFACE_LIGHT = new DirtyChunks();
    private static final DirtyChunks CAVE_LIGHT = new DirtyChunks();
    private static ClientLevel lightingLevel;
    private static boolean mappingCaves;

    public record ViewCache(MapDimensionCache cache, MapSlice slice) {
        public boolean caveView() { return this.slice.cave(); }
    }

    private final MapTexture texture = new MapTexture(AleeveAtlas.id("minimap"));
    private final IsoTileManager isoTiles = new IsoTileManager();
    /// 跨维度世界地图专用的 2.5D 瓦片管理器，与当前维度小地图隔离，避免两个维度的瓦片混拼。
    private final IsoTileManager crossDimIsoTiles = new IsoTileManager();
    private final Map<String, MapDimensionCache> caches = new HashMap<>();
    private final Map<String, IsoDimensionCache> isoCaches = new HashMap<>();
    private final Map<String, MapDimensionCache> externalCaveCaches = new HashMap<>();
    private final Set<ResourceKey<Level>> knownDimensions = new LinkedHashSet<>();
    /// 洞穴分层缓存：与地表缓存并行存在，切回地表时立即恢复。
    private MapDimensionCache caveCache;
    // 楼梯、矮洞口经常跨越相邻的 16 格区间。保留刚离开的层，避免每次往返同步写盘再解压。
    private MapDimensionCache previousCaveCache;
    private String currentServerKey;
    private ResourceKey<Level> currentDimension;
    private MapColorScheme colorScheme = MapColorScheme.TERRAIN;
    private boolean textureRegistered;
    private boolean loggedFirstSample;
    private MapSlice displaySlice = MapSlice.SURFACE;
    private final CaveMode.Tracker caveTracker = new CaveMode.Tracker();
    private long mappingTicks;
    private boolean depthShading = true;
    private final AtomicBoolean flushInFlight = new AtomicBoolean();

    public MapSlice displaySlice() { return this.displaySlice; }

    /// 玩家选择投影，顶棚只决定使用哪一层数据。
    public boolean is25DActive() {
        return AtlasClientConfigs.CONFIG.map.enable25D;
    }

    public IsoTileManager isoTiles() {
        return this.isoTiles;
    }

    /// 返回指定维度对应的 2.5D 瓦片管理器：当前维度与小地图共享缓存，跨维度使用独立实例防止串维度拼图。
    public IsoTileManager isoTilesFor(ResourceKey<Level> dimension) {
        Minecraft minecraft = Minecraft.getInstance();
        if (dimension != null && minecraft.level != null && dimension.equals(minecraft.level.dimension())) {
            return this.isoTiles;
        }
        return this.crossDimIsoTiles;
    }

    public void invalidateIsoChunk(String dimensionId, int chunkX, int chunkZ, int minY, int maxY) {
        if (this.isoTiles.displaysSurface(dimensionId)) {
            this.isoTiles.invalidateChunk(chunkX, chunkZ, minY, maxY);
        }
        if (this.crossDimIsoTiles.displaysSurface(dimensionId)) {
            this.crossDimIsoTiles.invalidateChunk(chunkX, chunkZ, minY, maxY);
        }
    }

    /// 显示层与同步地表缓存分离，洞穴数据不能通过现有地表协议覆盖队友的地表图。
    public MapDimensionCache displayCache() {
        return this.displaySlice.cave() && this.caveCache != null ? this.caveCache : this.currentCache();
    }

    /// 返回指定维度用于世界地图显示的缓存；跨维度下界/洞穴优先使用已落盘的完整洞穴层。
    public ViewCache viewCacheFor(ResourceKey<Level> dimension) {
        Minecraft minecraft = Minecraft.getInstance();
        if (minecraft.level == null || dimension == null) {
            return new ViewCache(null, MapSlice.SURFACE);
        }
        if (dimension.equals(minecraft.level.dimension())) {
            return new ViewCache(this.displayCache(), this.displaySlice);
        }
        String serverKey = serverKey(minecraft);
        MapDimensionCache surface = this.cacheFor(minecraft, serverKey, dimension);
        Path dimDir = AtlasPaths.dimensionDir(gameDir(minecraft), serverKey, dimension.location());
        Path fullCaveDir = dimDir.resolve("caves").resolve(MapSlice.FULL_CAVE.cacheLayer());
        boolean hasFullCave = hasRegionFiles(fullCaveDir);
        boolean hasSurface = !surface.loadedChunks().isEmpty() || hasRegionFiles(dimDir);
        if (hasFullCave && ((Level.NETHER.equals(dimension)
                && AtlasClientConfigs.CONFIG.caves.ceilingDimensionMode == CaveMapMode.FULL)
                || !hasSurface)) {
            String key = serverKey + "/" + dimension.location() + "/full";
            return new ViewCache(this.externalCaveCaches.computeIfAbsent(key,
                    ignored -> new MapDimensionCache(fullCaveDir)), MapSlice.FULL_CAVE);
        }
        return new ViewCache(surface, MapSlice.SURFACE);
    }

    public Set<ResourceKey<Level>> cachedDimensions() {
        return Set.copyOf(this.knownDimensions);
    }

    private static boolean hasRegionFiles(Path dir) {
        if (!Files.isDirectory(dir)) {
            return false;
        }
        try (var paths = Files.newDirectoryStream(dir, "r.*.*.nbt")) {
            return paths.iterator().hasNext();
        } catch (IOException e) {
            return false;
        }
    }

    /// 注册纹理；资源重载后需重新注册。
    public void ensureRegistered() {
        if (!this.textureRegistered) {
            this.texture.register();
            this.isoTiles.ensureMinimapRegistered();
            this.textureRegistered = true;
        }
    }

    /// 资源重载后重置注册标志，使下次 tick 重新注册动态纹理。
    public void onResourceReload() {
        this.textureRegistered = false;
        this.isoTiles.onResourceReload();
        this.crossDimIsoTiles.onResourceReload();
    }

    /// 标记某区块需要重新采样。
    ///
    /// 由客户端方块变更监听调用，使地图反映破坏与放置的结果。
    public static void markChunkChanged(int chunkX, int chunkZ) {
        long key = ChunkPos.asLong(chunkX, chunkZ);
        DIRTY_SURFACE_CHUNKS.mark(key);
        DIRTY_CAVE_CHUNKS.mark(key);
        DIRTY_ISO_CHUNKS.mark(key);
    }

    // 首批光照包可能在地图第一次 tick 之前抵达，换维度时不能把这批更新清掉。
    private static void switchLightingLevel(ClientLevel level) {
        if (lightingLevel == level) return;
        lightingLevel = level;
        mappingCaves = false;
        ISO_LIGHT.clear();
        SURFACE_LIGHT.clear();
        CAVE_LIGHT.clear();
    }

    public static void markLightingChanged(ClientLevel level, int x, int z) {
        if (level.getChunkSource().getChunkNow(x, z) == null) return;
        switchLightingLevel(level);
        long key = ChunkPos.asLong(x, z);
        ISO_LIGHT.mark(key);
        SURFACE_LIGHT.mark(key);
        if (mappingCaves) CAVE_LIGHT.mark(key);
    }

    /// 重新加载时会有完整光照包，无需在客户端视距外累计光照标记。地形变更仍保留。
    public static void forgetLighting(ClientLevel level, ChunkPos pos) {
        if (lightingLevel != level) return;
        long key = pos.toLong();
        ISO_LIGHT.sampled(key);
        SURFACE_LIGHT.sampled(key);
        CAVE_LIGHT.sampled(key);
    }

    /// 当前会话积累的地表/洞穴更新标记数，供周期性能日志诊断。
    public static String dirtyChunkSummary() {
        return "dirty chunks: surface=%d cave=%d".formatted(
                DIRTY_SURFACE_CHUNKS.size(), DIRTY_CAVE_CHUNKS.size());
    }

    /// 每个客户端 tick 调用：采样玩家周围缺失的区块。
    public void tick(ClientLevel level) {
        switchLightingLevel(level);
        this.ensureRegistered();
        Minecraft minecraft = Minecraft.getInstance();
        if (minecraft.player == null) {
            return;
        }
        String serverKey = serverKey(minecraft);
        MapColorScheme scheme = AtlasClientConfigs.CONFIG.map.colorScheme;
        boolean paletteChanged = scheme != this.colorScheme;
        boolean schemeChanged = paletteChanged || this.depthShading != AtlasClientConfigs.CONFIG.caves.depthShading;
        this.depthShading = AtlasClientConfigs.CONFIG.caves.depthShading;
        this.colorScheme = scheme;
        if (schemeChanged) {
            LOGGER.info("Map color scheme changed to {}", scheme);
            if (paletteChanged) this.texture.setColorScheme(scheme);
            else this.texture.recolor();
        }
        final MapDimensionCache cache = this.cacheFor(minecraft, serverKey, level.dimension());
        final IsoDimensionCache isoCache = this.isoCacheFor(minecraft, serverKey, level.dimension());
        if (!serverKey.equals(this.currentServerKey) || !level.dimension().equals(this.currentDimension)) {
            // 切换服务器或维度前先写入磁盘，避免未到周期写盘时丢失洞穴层数据。
            if (this.caveCache != null) {
                this.caveCache.flush();
            }
            if (this.previousCaveCache != null) {
                this.previousCaveCache.flush();
                this.previousCaveCache = null;
            }
            this.externalCaveCaches.remove(serverKey + "/" + level.dimension().location() + "/full");
            this.crossDimIsoTiles.clearAll();
            this.currentServerKey = serverKey;
            this.currentDimension = level.dimension();
            DIRTY_SURFACE_CHUNKS.clear();
            DIRTY_CAVE_CHUNKS.clear();
            DIRTY_ISO_CHUNKS.clear();
            this.caveCache = null;
            this.displaySlice = MapSlice.SURFACE;
            this.caveTracker.reset();
            this.texture.clearAll();
            this.isoTiles.clearAll();
        }

        final ChunkPos center = minecraft.player.chunkPosition();
        MapSlice nextSlice = this.caveTracker.update(CaveMode.detect(level,
                minecraft.player.blockPosition(), AtlasClientConfigs.CONFIG.caves), ++this.mappingTicks);
        boolean sliceChanged = !nextSlice.equals(this.displaySlice);
        boolean layerChanged = !nextSlice.sameLayer(this.displaySlice);
        if (layerChanged || nextSlice.cave() && this.caveCache == null) {
            MapDimensionCache next = nextSlice.cave()
                    ? this.caveCacheFor(minecraft, serverKey, level.dimension(), nextSlice) : null;
            if (this.previousCaveCache == next) this.previousCaveCache = null;
            if (this.caveCache != null) {
                if (this.previousCaveCache != null) this.previousCaveCache.flush();
                this.previousCaveCache = this.caveCache;
            }
            this.caveCache = next;
            this.texture.clearAll();
        }
        this.displaySlice = nextSlice;
        boolean caveMode = nextSlice.cave();
        mappingCaves = caveMode;
        if (layerChanged && caveMode) {
            // 重新进入旧层时刷新当前视距内的数据，避免复用在其它层活动期间已改变的地形。
            for (int dx = -VIEW_CHUNK_RADIUS; dx <= VIEW_CHUNK_RADIUS; dx++) {
                for (int dz = -VIEW_CHUNK_RADIUS; dz <= VIEW_CHUNK_RADIUS; dz++) {
                    DIRTY_CAVE_CHUNKS.mark(ChunkPos.asLong(center.x + dx, center.z + dz));
                }
            }
        }
        this.texture.setCaveMode(caveMode);
        boolean active25D = this.is25DActive();
        if (!active25D) {
            this.texture.setImportedStore(dev.dubhe.map.client.cartography.ClientCartography.currentStore());
            this.texture.centerOn(minecraft.player.getX(), minecraft.player.getZ());
        }
        MapDimensionCache activeCache = caveMode ? this.caveCache : cache;
        int focus = caveMode && (active25D || !nextSlice.fullCave()) ? minecraft.player.getBlockY() : Integer.MAX_VALUE;
        if (active25D) {
            this.isoTiles.switchLayer(serverKey + "/" + level.dimension().location(), nextSlice);
        }

        // 方块变更后保留受影响区块的旧图像，直到新的采样成功完成。
        // 主线程直接查询当前范围，避免每 tick 复制全部历史标记。
        DirtyChunks dirtyChunks = caveMode ? DIRTY_CAVE_CHUNKS : DIRTY_SURFACE_CHUNKS;
        DirtyChunks relight = caveMode ? CAVE_LIGHT : SURFACE_LIGHT;

        long sampleDeadline = System.nanoTime() + TICK_SAMPLE_BUDGET_NS;
        int sampled = 0;
        int radius = VIEW_CHUNK_RADIUS;
        int radiusSide = radius * 2 + 1;
        for (int i = 0; i < radiusSide * radiusSide && sampled < SAMPLES_PER_TICK; i++) {
            int chunkX = center.x + (RINGS[i] >> 16);
            int chunkZ = center.z + (short) RINGS[i];
            long chunkKey = ChunkPos.asLong(chunkX, chunkZ);
            if (!activeCache.prepare(chunkX, chunkZ)) continue;
            Optional<ChunkMapData> existing = activeCache.get(chunkX, chunkZ);
            boolean reuse = existing.isPresent() && existing.get().slice().equals(nextSlice)
                    && !existing.get().needsGrassResample()
                    && existing.get().caveFocus() == focus
                    && !dirtyChunks.contains(chunkKey);
            if (reuse && !relight.contains(chunkKey)) {
                dev.dubhe.map.client.structure.ClientStructures.sampled(chunkX, chunkZ);
                if (!active25D && System.nanoTime() < sampleDeadline) {
                    this.texture.putChunk(existing.get());
                }
                continue;
            }
            if (sampled > 0 && System.nanoTime() >= sampleDeadline) {
                continue;
            }
            if (reuse && level.getChunkSource().getChunkNow(chunkX, chunkZ) == null) continue;
            ChunkMapData sampledData = reuse ? existing.get().refreshLighting(level)
                    : ChunkMapSampler.sample(level, new ChunkPos(chunkX, chunkZ), nextSlice, focus);
            if (sampledData == null) {
                continue;
            }
            relight.sampled(chunkKey);
            if (reuse && sampledData == existing.get()) {
                if (!active25D) this.texture.putChunk(sampledData);
                sampled++;
                continue;
            }
            sampledData.setVersion(System.currentTimeMillis());
            // 分层数据写入独立缓存，不污染地表地图。
            if (caveMode) {
                this.caveCache.put(sampledData);
                // 先发布采样，再使空瓦片失效。未变的空列不触发重烘焙。
                if (existing.isEmpty() || !sampledData.sameCaveView(existing.get(), this.depthShading)) {
                    this.isoTiles.invalidateCave(sampledData, existing.orElse(null));
                }
            } else {
                cache.put(sampledData);
            }
            dirtyChunks.sampled(chunkKey);
            if (!active25D) {
                this.texture.putChunk(sampledData);
            }
            dev.dubhe.map.client.structure.ClientStructures.sampled(chunkX, chunkZ);
            sampled++;
        }

        // 2.5D 地表壳层捕获：无论本地当前是否开启 2.5D 渲染，地表探索始终采集 3D 壳层，
        // 覆盖客户端当前已加载的视距范围（上限 12 区块），确保远处建筑与树冠也能获得真实 3D 壳层。
        if (!caveMode) {
            int isoRadius = Math.min(MAX_ISO_RADIUS, Math.max(radius, minecraft.options.getEffectiveRenderDistance()));
            int isoSampled = 0;
            int isoRadiusSide = isoRadius * 2 + 1;
            for (int i = 0; i < isoRadiusSide * isoRadiusSide && isoSampled < ISO_SAMPLES_PER_TICK; i++) {
                int chunkX = center.x + (RINGS[i] >> 16);
                int chunkZ = center.z + (short) RINGS[i];
                long chunkKey = ChunkPos.asLong(chunkX, chunkZ);
                if (!isoCache.prepare(chunkX, chunkZ)) continue;
                IsoChunkShell old = isoCache.get(chunkX, chunkZ).orElse(null);
                boolean reuse = old != null && !DIRTY_ISO_CHUNKS.contains(chunkKey);
                if (reuse && !ISO_LIGHT.contains(chunkKey)) {
                    continue;
                }
                if (isoSampled > 0 && System.nanoTime() >= sampleDeadline) {
                    break;
                }
                var chunk = level.getChunkSource().getChunkNow(chunkX, chunkZ);
                if (chunk == null) continue;
                IsoChunkShell shell = reuse ? old.refreshLighting(level, chunk)
                        : IsoChunkShell.capture(level, new ChunkPos(chunkX, chunkZ));
                if (shell == null) {
                    continue;
                }
                ISO_LIGHT.sampled(chunkKey);
                isoSampled++;
                if (shell == old) continue;
                isoCache.put(shell);
                DIRTY_ISO_CHUNKS.sampled(chunkKey);
                if (old != null && !reuse && shell.sameContents(old)) continue;
                if (reuse) {
                    this.isoTiles.invalidateLight(chunkX, chunkZ, shell.floorY(), shell.maxY());
                } else {
                    this.isoTiles.invalidateChunk(chunkX, chunkZ, level.getMinBuildHeight(), level.getMaxBuildHeight(),
                            shell.floorY() & ~15, shell.maxY());
                }
            }
        }
        if (active25D) {
            this.isoTiles.updateMinimap(
                    IsoProjection.u(minecraft.player.getX()),
                    IsoProjection.v(minecraft.player.getY(), minecraft.player.getZ()),
                    caveMode ? null : isoCache, activeCache, level);
        }

        // 合并本 tick 的像素改动，只上传一次纹理。
        if (!active25D) {
            this.texture.flushDirty();
        }
        if (sampled > 0 || schemeChanged || sliceChanged) {
            WorldMapScreen.onMapDataChanged();
        }
        if (sampled > 0 && !this.loggedFirstSample) {
            this.loggedFirstSample = true;
            LOGGER.info("First map sample written: {} chunk(s) around {},{}, cache dir {}",
                    sampled, center.x, center.z, cache.dimensionDir());
        }
    }

    /// 释放小地图动态纹理（断开连接时调用，避免 GPU 纹理泄漏）。
    public void releaseTexture() {
        this.texture.close();
        this.isoTiles.close();
        this.crossDimIsoTiles.close();
    }

    public MapTexture texture() {
        return this.texture;
    }

    /// 维度缓存；调用前需保证在客户端主线程。
    public MapDimensionCache currentCache() {
        Minecraft minecraft = Minecraft.getInstance();
        if (minecraft.level == null) {
            return null;
        }
        return this.cacheFor(minecraft, serverKey(minecraft), minecraft.level.dimension());
    }

    /// 当前维度的 2.5D 壳层缓存。
    public IsoDimensionCache currentIsoCache() {
        Minecraft minecraft = Minecraft.getInstance();
        if (minecraft.level == null) {
            return null;
        }
        return this.isoCacheFor(minecraft, serverKey(minecraft), minecraft.level.dimension());
    }

    /// 指定维度的 2.5D 壳层缓存（供世界地图跨维度查看使用）。
    public IsoDimensionCache isoCacheFor(ResourceKey<Level> dimension) {
        Minecraft minecraft = Minecraft.getInstance();
        if (minecraft.level == null || dimension == null) {
            return null;
        }
        return this.isoCacheFor(minecraft, serverKey(minecraft), dimension);
    }

    /// 同步可访问其他维度的地表缓存，不能把远端维度写入当前地图。
    public MapDimensionCache syncCache(String dimensionId) {
        Minecraft minecraft = Minecraft.getInstance();
        ResourceLocation id = ResourceLocation.tryParse(dimensionId);
        if (minecraft.level == null || id == null) {
            return null;
        }
        return this.cacheFor(minecraft, serverKey(minecraft), ResourceKey.create(Registries.DIMENSION, id));
    }

    /// 同步可访问其他维度的 2.5D 壳层缓存。
    public IsoDimensionCache syncIsoCache(String dimensionId) {
        Minecraft minecraft = Minecraft.getInstance();
        ResourceLocation id = ResourceLocation.tryParse(dimensionId);
        if (minecraft.level == null || id == null) {
            return null;
        }
        return this.isoCacheFor(minecraft, serverKey(minecraft), ResourceKey.create(Registries.DIMENSION, id));
    }

    public boolean hasSampledChunk(int chunkX, int chunkZ) {
        MapDimensionCache surface = this.currentCache();
        Minecraft minecraft = Minecraft.getInstance();
        boolean sameWorld = minecraft.level != null && minecraft.level.dimension().equals(this.currentDimension)
                && serverKey(minecraft).equals(this.currentServerKey);
        return (surface != null && surface.peek(chunkX, chunkZ).isPresent())
                || (sameWorld && this.caveCache != null && this.caveCache.peek(chunkX, chunkZ).isPresent());
    }

    /// 异步写入脏区域文件；若已有后台写盘在进行中则跳过本次调度，避免任务堆积。
    public void flushAsync() {
        if (!this.flushInFlight.compareAndSet(false, true)) {
            return;
        }
        List<MapDimensionCache> mapCaches = new ArrayList<>(this.caches.values());
        mapCaches.addAll(this.externalCaveCaches.values());
        if (this.previousCaveCache != null) mapCaches.add(this.previousCaveCache);
        if (this.caveCache != null) {
            mapCaches.add(this.caveCache);
        }
        List<IsoDimensionCache> isoSnapshots = new ArrayList<>(this.isoCaches.values());
        FLUSH_EXECUTOR.execute(() -> {
            try {
                for (MapDimensionCache cache : mapCaches) {
                    cache.flush();
                }
                for (IsoDimensionCache isoCache : isoSnapshots) {
                    isoCache.flush();
                }
            } catch (Exception e) {
                LOGGER.warn("Background map cache flush failed", e);
            } finally {
                this.flushInFlight.set(false);
            }
        });
    }

    public void flush() {
        if (this.previousCaveCache != null) this.previousCaveCache.flush();
        for (MapDimensionCache cache : this.caches.values()) {
            cache.flush();
        }
        for (IsoDimensionCache isoCache : this.isoCaches.values()) {
            isoCache.flush();
        }
        for (MapDimensionCache cache : this.externalCaveCaches.values()) {
            cache.flush();
        }
        // 洞穴分层缓存独立于地表缓存，必须一并写入磁盘。
        if (this.caveCache != null) {
            this.caveCache.flush();
        }
    }

    public void clear() {
        if (this.previousCaveCache != null) {
            this.previousCaveCache.flush();
            this.previousCaveCache = null;
        }
        if (this.caveCache != null) {
            this.caveCache.flush();
            this.caveCache = null;
        }
        for (IsoDimensionCache isoCache : this.isoCaches.values()) {
            isoCache.flush();
        }
        for (MapDimensionCache cache : this.externalCaveCaches.values()) {
            cache.flush();
        }
        this.externalCaveCaches.clear();
        this.knownDimensions.clear();
        this.caches.clear();
        this.isoCaches.clear();
        this.caveTracker.reset();
        this.displaySlice = MapSlice.SURFACE;
        this.currentServerKey = null;
        this.currentDimension = null;
        switchLightingLevel(null);
        // 脏标记属会话级状态：切换服务器后旧坐标不应触发新会话的缓存失效。
        DIRTY_SURFACE_CHUNKS.clear();
        DIRTY_CAVE_CHUNKS.clear();
        DIRTY_ISO_CHUNKS.clear();
        this.texture.clearAll();
        this.isoTiles.clearAll();
        this.crossDimIsoTiles.clearAll();
    }

    private MapDimensionCache cacheFor(Minecraft minecraft, String serverKey, ResourceKey<Level> dimension) {
        this.knownDimensions.add(dimension);
        String key = serverKey + "/" + dimension.location();
        return this.caches.computeIfAbsent(key, ignored -> {
            Path base = AtlasPaths.dimensionDir(gameDir(minecraft), serverKey, dimension.location());
            return new MapDimensionCache(base);
        });
    }

    private IsoDimensionCache isoCacheFor(Minecraft minecraft, String serverKey, ResourceKey<Level> dimension) {
        this.knownDimensions.add(dimension);
        String key = serverKey + "/" + dimension.location();
        return this.isoCaches.computeIfAbsent(key, ignored -> {
            Path base = AtlasPaths.dimensionDir(gameDir(minecraft), serverKey, dimension.location());
            return new IsoDimensionCache(base);
        });
    }

    /// 地表、完整洞穴和 16 格分层独立持久化。
    private MapDimensionCache caveCacheFor(Minecraft minecraft, String serverKey,
            ResourceKey<Level> dimension, MapSlice slice) {
        Path base = AtlasPaths.dimensionDir(gameDir(minecraft), serverKey, dimension.location());
        Path caveBase = base.resolve("caves").resolve(slice.cacheLayer());
        if (this.previousCaveCache != null && caveBase.equals(this.previousCaveCache.dimensionDir())) {
            return this.previousCaveCache;
        }
        return new MapDimensionCache(caveBase);
    }

    private static Path gameDir(Minecraft minecraft) {
        return minecraft.gameDirectory.toPath();
    }

    /// 服务器/存档标识。
    private static String serverKey(Minecraft minecraft) {
        return ServerKey.resolveMapCache(minecraft);
    }
}
