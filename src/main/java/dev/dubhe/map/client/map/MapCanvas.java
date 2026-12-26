package dev.dubhe.map.client.map;

import com.mojang.blaze3d.platform.NativeImage;
import com.mojang.blaze3d.systems.RenderSystem;
import com.mojang.renderpearl.api.GpuFormat;
import com.mojang.renderpearl.api.textures.FilterMode;
import com.mojang.renderpearl.api.textures.GpuTexture;
import dev.dubhe.map.cartography.ImportedMapStore;
import dev.dubhe.map.cartography.MapSnapshot;
import dev.dubhe.map.client.cartography.ClientCartography;
import dev.dubhe.map.client.profiling.AtlasProfiling;
import dev.dubhe.map.config.MapColorScheme;
import dev.dubhe.map.map.ChunkColorizer;
import dev.dubhe.map.map.ChunkMapData;
import dev.dubhe.map.map.MapDimensionCache;
import dev.dubhe.map.map.MapPalette;
import net.minecraft.client.Minecraft;
import net.minecraft.client.renderer.texture.ExternalTextureProvider;
import net.minecraft.client.renderer.texture.TextureResources;
import net.minecraft.core.BlockPos;
import net.minecraft.resources.Identifier;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.material.MapColor;
import org.jspecify.annotations.Nullable;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionException;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.atomic.AtomicBoolean;

/// 全屏世界地图的画布纹理。
///
/// 近景逐方块绘制，远景按视口降低采样密度，始终保持固定大小的纹理。
public final class MapCanvas {
    private static final Logger LOGGER = LoggerFactory.getLogger("aleeve_atlas/mapcanvas");
    /// 画布覆盖的区块数（每边）。
    ///
    /// 近景覆盖 1040 个方块；缩小时每个纹理像素覆盖更多方块。
    public static final int CHUNKS_PER_SIDE = 65;
    /// 画布边长（像素）。
    public static final int PIXELS = CHUNKS_PER_SIDE * ChunkMapData.SIZE;
    /// 触发画布重建的最小位移（区块）。
    ///
    /// 渲染端按画布原点与视野中心的差值补偿采样位置，因此允许画布滞后于视野；
    /// 取 2 区块（32 像素）可把拖拽期间的重建次数降低约一半。
    private static final int RECENTER_THRESHOLD_CHUNKS = 2;
    /// 未探索区域底色（全透明，透出世界地图的半透明暗色背景）。
    private static final int UNEXPLORED_BASE_COLOR = 0x00000000;
    /// 未探索区域网格线颜色（半透明细网格）。
    private static final int UNEXPLORED_GRID_COLOR = 0x553A3A3A;

    private @Nullable TextureResources resources;
    private final NativeImage image;
    private @Nullable GpuTexture scrollScratch;
    private @Nullable NativeImage stripScratch;
    private boolean waitingForRegion;
    private static final long BLEND_NS = 210_000_000L;
    private @Nullable TextureResources previous;
    private final Identifier previousId = dev.dubhe.map.AleeveAtlas.id("canvas_previous");
    private int previousX;
    private int previousZ;
    private int previousStride;
    private long blendStart;
    private final Identifier textureId;
    private int originChunkX;
    private int originChunkZ;
    private boolean initialized;
    /// 是否已按某个原点完成过一次定位；未定位时不能做像素搬移。
    private boolean positioned;
    private final Map<Long, Long> drawnVersions = new HashMap<>();
    private MapColorScheme colorScheme = MapColorScheme.VANILLA;
    private ImportedMapStore importedStore;
    private long importedRevision = -1;
    private List<MapSnapshot> importedMaps = List.of();
    private boolean showUnexploredGrid = true;
    private int blocksPerPixel = 1;
    private static final ExecutorService OVERVIEW_READER = Executors.newSingleThreadExecutor(task -> {
        Thread thread = new Thread(task, "atlas-map-overview");
        thread.setDaemon(true);
        return thread;
    });
    private OverviewView requestedOverview;
    private OverviewView pendingOverview;
    private CompletableFuture<OverviewBuild> overviewRead;
    private long drawnOverviewRevision = -1;
    private OverviewView drawnOverview;
    private MapDimensionCache displayedCache;
    private long syncedCacheRevision = -1L;
    private boolean caveView;
    private boolean depthShading;
    private String importedDimensionId;

    public void setCaveView(boolean caveView, boolean depthShading) {
        if (this.caveView == caveView && this.depthShading == depthShading) return;
        this.clearBlend();
        this.caveView = caveView;
        this.depthShading = depthShading;
        this.positioned = false;
        this.syncedCacheRevision = -1L;
        this.drawnOverview = null;
        this.drawnOverviewRevision = -1L;
        this.discardOverviewRead();
    }

    public void setImportedDimension(String dimensionId) {
        this.importedDimensionId = dimensionId;
    }

    private ImportedMapStore resolveImportedStore() {
        if (this.caveView) {
            return null;
        }
        return this.importedDimensionId == null
                ? ClientCartography.currentStore()
                : ClientCartography.store(this.importedDimensionId);
    }

    private record OverviewView(MapDimensionCache cache, int x, int z, int stride,
            MapColorScheme scheme, ImportedMapStore store, long importedRevision,
            boolean grid, boolean caveView, boolean depthShading) { }

    private static final class OverviewBuild {
        final OverviewView view;
        final long revision;
        final List<MapSnapshot> importedMaps;
        final Map<Long, Long> drawnVersions;
        final NativeImage image;
        private final AtomicBoolean closed = new AtomicBoolean();

        OverviewBuild(OverviewView view, long revision, List<MapSnapshot> importedMaps,
                Map<Long, Long> drawnVersions, NativeImage image) {
            this.view = view;
            this.revision = revision;
            this.importedMaps = importedMaps;
            this.drawnVersions = drawnVersions;
            this.image = image;
        }

        void close() {
            if (this.closed.compareAndSet(false, true)) {
                this.image.close();
            }
        }
    }

    private void discardOverviewRead() {
        CompletableFuture<OverviewBuild> inFlight = this.overviewRead;
        this.overviewRead = null;
        this.pendingOverview = null;
        if (inFlight != null) {
            inFlight.whenComplete((build, error) -> {
                if (build != null) {
                    build.close();
                }
            });
        }
    }

    private boolean hasContent() {
        return this.positioned || this.drawnOverview != null;
    }

    public int blocksPerPixel() { return this.blocksPerPixel; }

    public int worldSize() { return PIXELS * this.blocksPerPixel; }

    static int resolutionFor(int width, int height, float zoom) {
        int stride = 1;
        double required = Math.max(width, height) / (double) zoom;
        while ((PIXELS - 64.0) * stride < required) stride *= 2;
        return stride;
    }

    static boolean coversViewport(int originChunkX, int originChunkZ, int blocksPerPixel,
            double centerX, double centerZ, int viewWidth, int viewHeight, float zoom) {
        if (blocksPerPixel <= 0 || zoom <= 0.0F || viewWidth <= 0 || viewHeight <= 0) {
            return false;
        }
        double halfWidth = viewWidth / (2.0 * zoom);
        double halfHeight = viewHeight / (2.0 * zoom);
        double canvasLeft = originChunkX * (double) ChunkMapData.SIZE;
        double canvasTop = originChunkZ * (double) ChunkMapData.SIZE;
        double worldSize = PIXELS * (double) blocksPerPixel;
        return centerX - halfWidth >= canvasLeft
                && centerX + halfWidth <= canvasLeft + worldSize
                && centerZ - halfHeight >= canvasTop
                && centerZ + halfHeight <= canvasTop + worldSize;
    }

    static boolean shouldApplyOverview(int currentStride, int builtStride, int requestedStride,
            boolean hasCompatibleContent) {
        if (builtStride == requestedStride) {
            return true;
        }
        if (!hasCompatibleContent) {
            return true;
        }
        if (currentStride < requestedStride) {
            return builtStride > currentStride && builtStride <= requestedStride;
        }
        if (currentStride > requestedStride) {
            return builtStride < currentStride && builtStride >= requestedStride;
        }
        return false;
    }

    private void requestOverview(MapDimensionCache cache, int centerChunkX, int centerChunkZ,
            int stride, MapColorScheme scheme, boolean grid) {
        int x = Math.floorDiv(centerChunkX - CHUNKS_PER_SIDE * stride / 2, stride) * stride;
        int z = Math.floorDiv(centerChunkZ - CHUNKS_PER_SIDE * stride / 2, stride) * stride;
        ImportedMapStore store = this.resolveImportedStore();
        this.requestedOverview = new OverviewView(cache, x, z, stride, scheme, store,
                store == null ? -1L : store.revision(), grid, this.caveView, this.depthShading);
    }

    /// 缩放期间优先复用已覆盖视口的画布，避免每帧在渲染线程上执行全量重绘与像素搬移。
    public void updateViewport(double centerX, double centerZ, MapDimensionCache cache,
            MapColorScheme scheme, int width, int height, float zoom,
            float targetZoom, double targetCenterX, double targetCenterZ, boolean animating) {
        if (this.displayedCache != cache) {
            this.waitingForRegion = false;
            this.clearBlend();
            this.positioned = false;
            this.drawnOverview = null;
            this.requestedOverview = null;
            this.discardOverviewRead();
            this.displayedCache = cache;
        }
        this.pollOverview();
        int centerChunkX = (int) Math.floor(centerX / ChunkMapData.SIZE);
        int centerChunkZ = (int) Math.floor(centerZ / ChunkMapData.SIZE);
        if (cache == null) {
            this.setCenter(centerChunkX, centerChunkZ, null, scheme, width, height, zoom);
            return;
        }
        ImportedMapStore nextStore = this.resolveImportedStore();
        long nextImportedRevision = nextStore == null ? -1L : nextStore.revision();
        boolean sameContext = this.displayedCache == cache && this.colorScheme == scheme
                && this.importedStore == nextStore && this.importedRevision == nextImportedRevision;
        boolean viewportCovered = this.hasContent() && coversViewport(this.originChunkX, this.originChunkZ,
                this.blocksPerPixel, centerX, centerZ, width, height, zoom);
        boolean covered = sameContext && viewportCovered;
        int currentStride = resolutionFor(width, height, zoom);
        boolean currentGrid = zoom >= 0.8F;
        if (animating) {
            int widestStride = resolutionFor(width, height, Math.min(zoom, targetZoom));
            if (widestStride > this.blocksPerPixel) {
                int targetChunkX = (int) Math.floor(targetCenterX / ChunkMapData.SIZE);
                int targetChunkZ = (int) Math.floor(targetCenterZ / ChunkMapData.SIZE);
                this.requestOverview(cache, targetChunkX, targetChunkZ, widestStride, scheme, targetZoom >= 0.8F);
                this.pollOverview();
                return;
            }
            if (currentStride < this.blocksPerPixel) {
                this.requestOverview(cache, centerChunkX, centerChunkZ, currentStride, scheme, currentGrid);
                this.pollOverview();
                return;
            }
            if (covered) {
                if (this.requestedOverview != null
                        && (this.requestedOverview.stride != this.blocksPerPixel
                                || this.requestedOverview.cache != cache
                                || this.requestedOverview.scheme != scheme
                                || this.requestedOverview.store != nextStore
                                || this.requestedOverview.importedRevision != nextImportedRevision
                                || this.requestedOverview.caveView != this.caveView
                                || this.requestedOverview.depthShading != this.depthShading)) {
                    this.requestedOverview = null;
                    this.discardOverviewRead();
                }
                if (this.blocksPerPixel == 1 && this.positioned) {
                    this.refreshChangedChunks(cache);
                }
                return;
            }
            if (currentStride > 1 || this.blocksPerPixel != 1 || !this.positioned) {
                this.requestOverview(cache, centerChunkX, centerChunkZ, currentStride, scheme, currentGrid);
                this.pollOverview();
                return;
            }
            this.requestedOverview = null;
            this.discardOverviewRead();
            this.updateCenter(centerChunkX, centerChunkZ, cache, scheme, width, height, zoom);
            return;
        }
        if (currentStride > 1) {
            this.requestOverview(cache, centerChunkX, centerChunkZ, currentStride, scheme, currentGrid);
            this.pollOverview();
            return;
        }
        boolean asyncFullRedraw = this.initialized && viewportCovered
                && (this.blocksPerPixel != 1 || this.showUnexploredGrid != currentGrid);
        if (asyncFullRedraw) {
            this.requestOverview(cache, centerChunkX, centerChunkZ, 1, scheme, currentGrid);
            this.pollOverview();
            return;
        }
        this.updateCenter(centerChunkX, centerChunkZ, cache, scheme, width, height, zoom);
    }

    private void updateCenter(int centerChunkX, int centerChunkZ, MapDimensionCache cache,
            MapColorScheme scheme, int width, int height, float zoom) {
        boolean grid = zoom >= 0.8F;
        int stride = resolutionFor(width, height, zoom);
        if (stride == 1 && cache != null && this.initialized
                && (!this.positioned || this.displayedCache != cache || this.colorScheme != scheme || this.showUnexploredGrid != grid
                || Math.abs(centerChunkX - CHUNKS_PER_SIDE / 2 - this.originChunkX) >= CHUNKS_PER_SIDE
                || Math.abs(centerChunkZ - CHUNKS_PER_SIDE / 2 - this.originChunkZ) >= CHUNKS_PER_SIDE)) {
            this.requestOverview(cache, centerChunkX, centerChunkZ, stride, scheme, grid);
            this.pollOverview();
            return;
        }
        this.setCenter(centerChunkX, centerChunkZ, cache, scheme, width, height, zoom);
    }

    public void setCenter(int centerChunkX, int centerChunkZ, MapDimensionCache cache,
            MapColorScheme scheme, int width, int height, float zoom) {
        boolean grid = zoom >= 0.8F;
        if (grid != this.showUnexploredGrid) {
            this.showUnexploredGrid = grid;
            this.positioned = false;
            this.syncedCacheRevision = -1L;
        }
        int stride = resolutionFor(width, height, zoom);
        if (stride == 1 || cache == null) {
            this.requestedOverview = null;
            this.discardOverviewRead();
            if (this.blocksPerPixel != 1) {
                this.blocksPerPixel = 1;
                this.positioned = false;
                this.syncedCacheRevision = -1L;
            }
            this.drawnOverview = null;
            this.drawnOverviewRevision = -1L;
            this.setCenter(centerChunkX, centerChunkZ, cache, scheme);
            return;
        }
        this.requestOverview(cache, centerChunkX, centerChunkZ, stride, scheme, grid);
        this.pollOverview();
    }

    /// 后台读取区域快照并合成像素缓冲；纹理及其元数据始终一起在渲染线程替换。
    public void pollOverview() {
        if (this.waitingForRegion && this.positioned && this.displayedCache != null) {
            this.syncedCacheRevision = -1L;
            this.refreshChangedChunks(this.displayedCache);
        }
        if (this.previous != null && System.nanoTime() - this.blendStart >= BLEND_NS) this.clearBlend();
        if (this.overviewRead != null && this.overviewRead.isDone() && this.previous == null) {
            CompletableFuture<OverviewBuild> future = this.overviewRead;
            this.overviewRead = null;
            this.pendingOverview = null;
            try {
                OverviewBuild build = future.join();
                try {
                    if (this.shouldApplyOverview(build.view)) {
                        this.applyOverview(build);
                    }
                } finally {
                    build.close();
                }
            } catch (CompletionException e) {
                LOGGER.warn("Failed to read world map overview", e.getCause());
            }
        }
        OverviewView view = this.requestedOverview;
        if (view == null || this.overviewRead != null) return;
        if (view.stride > 1 && view.equals(this.drawnOverview)
                && view.cache.revision() == this.drawnOverviewRevision) return;
        if (view.stride == 1 && this.positioned && this.blocksPerPixel == 1
                && this.displayedCache == view.cache && this.colorScheme == view.scheme
                && this.showUnexploredGrid == view.grid && this.importedStore == view.store
                && this.importedRevision == view.importedRevision
                && Math.abs(view.x - this.originChunkX) < RECENTER_THRESHOLD_CHUNKS
                && Math.abs(view.z - this.originChunkZ) < RECENTER_THRESHOLD_CHUNKS
                && view.cache.revision() == this.syncedCacheRevision) return;
        Level level = currentLevel();
        if (view.scheme == MapColorScheme.BIOME_SHADE && level == null) return;
        this.pendingOverview = view;
        long revision = view.cache.revision();
        var snapshot = view.cache.snapshotForSync();
        int worldSpan = PIXELS * view.stride;
        List<MapSnapshot> imported = view.store == null ? List.of() : view.store.intersecting(
                view.x * 16, view.z * 16, view.x * 16 + worldSpan, view.z * 16 + worldSpan);
        this.overviewRead = CompletableFuture.supplyAsync(() -> {
            try {
                List<ChunkMapData> chunks = snapshot.readBounds(view.x, view.z,
                        view.x + CHUNKS_PER_SIDE * view.stride, view.z + CHUNKS_PER_SIDE * view.stride);
                Map<Long, Long> versions = view.stride == 1 ? new HashMap<>() : null;
                NativeImage staged = renderOverviewImage(view.x, view.z, view.stride, view.scheme,
                        view.grid, chunks, imported, level, versions);
                return new OverviewBuild(view, revision, imported, versions, staged);
            } catch (java.io.IOException e) {
                throw new CompletionException(e);
            }
        }, OVERVIEW_READER);
    }

    private boolean shouldApplyOverview(OverviewView built) {
        OverviewView requested = this.requestedOverview;
        if (requested == null) {
            return false;
        }
        if (built.cache != requested.cache || built.scheme != requested.scheme
                || built.caveView != this.caveView || built.depthShading != this.depthShading
                || built.store != requested.store || built.importedRevision != requested.importedRevision) {
            return false;
        }
        boolean hasCompatibleContent = this.hasContent() && this.displayedCache == built.cache
                && this.colorScheme == built.scheme && this.importedStore == built.store
                && this.importedRevision == built.importedRevision;
        return shouldApplyOverview(this.blocksPerPixel, built.stride, requested.stride, hasCompatibleContent);
    }

    /// 两张图共用同一视口、缩放和世界坐标。仅在整张新图就绪后开始混合。
    private void applyOverview(OverviewBuild build) {
        if (this.initialized && this.resources != null && this.hasContent()
                && this.displayedCache == build.view.cache
                && (this.blocksPerPixel != build.view.stride || this.showUnexploredGrid != build.view.grid)) {
            var device = RenderSystem.getDevice();
            var copy = device.createTexture("aleeve_atlas previous canvas",
                    GpuTexture.USAGE_COPY_DST | GpuTexture.USAGE_TEXTURE_BINDING,
                    GpuFormat.RGBA8_UNORM, PIXELS, PIXELS, 1, 1);
            device.createCommandEncoder().copyTextureToTexture(this.resources.texture(), copy,
                    0, 0, 0, 0, 0, PIXELS, PIXELS);
            this.previous = new TextureResources(copy, device.createTextureView(copy), this.resources.sampler());
            Minecraft.getInstance().getTextureManager().registerProvider(this.previousId,
                    new ExternalTextureProvider(this.previous));
            this.previousX = this.originChunkX;
            this.previousZ = this.originChunkZ;
            this.previousStride = this.blocksPerPixel;
            this.blendStart = System.nanoTime();
        }
        this.image.copyFrom(build.image);
        this.blocksPerPixel = build.view.stride;
        this.originChunkX = build.view.x;
        this.originChunkZ = build.view.z;
        this.colorScheme = build.view.scheme;
        this.displayedCache = build.view.cache;
        this.importedStore = build.view.store;
        this.importedRevision = build.view.importedRevision;
        this.importedMaps = build.importedMaps;
        this.showUnexploredGrid = build.view.grid;
        if (build.view.stride == 1) {
            this.drawnVersions.clear();
            if (build.drawnVersions != null) {
                this.drawnVersions.putAll(build.drawnVersions);
            }
            this.syncedCacheRevision = build.revision;
            this.positioned = true;
            this.drawnOverview = null;
            this.drawnOverviewRevision = -1L;
            if (this.requestedOverview != null && this.requestedOverview.stride == 1
                    && this.requestedOverview.grid == build.view.grid
                    && Math.abs(this.requestedOverview.x - build.view.x) < RECENTER_THRESHOLD_CHUNKS
                    && Math.abs(this.requestedOverview.z - build.view.z) < RECENTER_THRESHOLD_CHUNKS) {
                this.requestedOverview = null;
            }
            if (this.initialized) this.upload();
            if (build.view.cache.revision() != build.revision) {
                this.refreshChangedChunks(build.view.cache);
            }
        } else {
            this.drawnVersions.clear();
            this.syncedCacheRevision = -1L;
            this.positioned = false;
            this.drawnOverview = build.view;
            this.drawnOverviewRevision = build.revision;
            if (this.initialized) this.upload();
        }
    }

    static NativeImage renderOverviewImage(int originChunkX, int originChunkZ, int stride,
            MapColorScheme scheme, boolean grid, List<ChunkMapData> chunks,
            List<MapSnapshot> importedMaps, Level level, Map<Long, Long> drawnVersions) {
        NativeImage staged = new NativeImage(PIXELS, PIXELS, false);
        try {
            boolean hasImported = !importedMaps.isEmpty();
            for (int z = 0; z < PIXELS; z++) {
                boolean zLine = grid && (((z * stride) & 3) == 0);
                for (int x = 0; x < PIXELS; x++) {
                    int imported = hasImported ? importedColor(importedMaps, originChunkX, originChunkZ,
                            x * stride, z * stride) : 0;
                    boolean line = zLine || (grid && (((x * stride) & 3) == 0));
                    setPixel(staged, x, z, imported != 0 ? imported : line ? UNEXPLORED_GRID_COLOR : UNEXPLORED_BASE_COLOR);
                }
            }
            BlockPos.MutableBlockPos cursor = new BlockPos.MutableBlockPos();
            if (stride == 1) {
                for (ChunkMapData data : chunks) {
                    int dx = data.chunkX() - originChunkX;
                    int dz = data.chunkZ() - originChunkZ;
                    if (dx < 0 || dx >= CHUNKS_PER_SIDE || dz < 0 || dz >= CHUNKS_PER_SIDE) {
                        continue;
                    }
                    int baseX = dx * ChunkMapData.SIZE;
                    int baseZ = dz * ChunkMapData.SIZE;
                    int[] lighting = ChunkColorizer.lighting(data, scheme);
                    for (int localZ = 0; localZ < ChunkMapData.SIZE; localZ++) {
                        for (int localX = 0; localX < ChunkMapData.SIZE; localX++) {
                            int shadow = lighting == null ? 0 : lighting[localZ * ChunkMapData.SIZE + localX];
                            int color = ChunkColorizer.colorAt(data, localX, localZ, scheme, level, cursor, shadow);
                            if (color == 0 && hasImported) {
                                color = importedColor(importedMaps, originChunkX, originChunkZ,
                                        baseX + localX, baseZ + localZ);
                            }
                            setPixel(staged, baseX + localX, baseZ + localZ, color);
                        }
                    }
                    if (drawnVersions != null) {
                        long key = ((long) data.chunkX() << 32) | (data.chunkZ() & 0xFFFFFFFFL);
                        drawnVersions.put(key, data.version());
                    }
                }
            } else {
                int step = Math.min(16, stride);
                for (ChunkMapData data : chunks) {
                    int[] lighting = ChunkColorizer.lighting(data, scheme);
                    for (int z = 0; z < 16; z += step) {
                        for (int x = 0; x < 16; x += step) {
                            int sampleX = x + step / 2, sampleZ = z + step / 2;
                            int shadow = lighting == null ? 0 : lighting[sampleZ * 16 + sampleX];
                            int color = ChunkColorizer.colorAt(data, sampleX, sampleZ, scheme, level, cursor, shadow);
                            if (color != 0) {
                                setPixel(staged, ((data.chunkX() - originChunkX) * 16 + x) / stride,
                                        ((data.chunkZ() - originChunkZ) * 16 + z) / stride, color);
                            }
                        }
                    }
                }
            }
            return staged;
        } catch (Throwable t) {
            staged.close();
            throw t;
        }
    }

    public MapCanvas(Identifier textureId) {
        this.textureId = textureId;
        this.image = new NativeImage(PIXELS, PIXELS, false);
    }

    public void register() {
        if (this.resources == null) {
            var device = RenderSystem.getDevice();
            var texture = device.createTexture("aleeve_atlas world map",
                    GpuTexture.USAGE_COPY_SRC | GpuTexture.USAGE_COPY_DST | GpuTexture.USAGE_TEXTURE_BINDING,
                    GpuFormat.RGBA8_UNORM, PIXELS, PIXELS, 1, 1);
            this.resources = new TextureResources(texture, device.createTextureView(texture),
                    RenderSystem.getSamplerCache().getClampToEdge(FilterMode.NEAREST));
            this.image.writeToGpuTexture(device.createCommandEncoder(), texture);
        } else {
            this.image.writeToGpuTexture(
                    RenderSystem.getDevice().createCommandEncoder(),
                    this.resources.texture());
        }
        Minecraft.getInstance().getTextureManager()
                .registerProvider(this.textureId, new ExternalTextureProvider(this.resources));
        this.initialized = true;
    }

    private void upload() {
        if (this.initialized && this.resources != null) {
            this.image.writeToGpuTexture(
                    RenderSystem.getDevice().createCommandEncoder(),
                    this.resources.texture());
        }
    }

    interface Layer {
        void draw(Identifier texture, int originX, int originZ, int stride, int alpha);
    }

    void drawLayers(Layer layer) {
        if (!this.hasContent()) return;
        int alpha = 255;
        if (this.previous != null) {
            double t = Math.clamp((System.nanoTime() - this.blendStart) / (double) BLEND_NS, 0.0, 1.0);
            alpha = (int) Math.round(255 * t * t * (3 - 2 * t));
            if (alpha < 255) layer.draw(this.previousId, this.previousX, this.previousZ, this.previousStride, 255);
        }
        if (alpha > 0) layer.draw(this.textureId, this.originChunkX, this.originChunkZ, this.blocksPerPixel, alpha);
    }

    private void clearBlend() {
        if (this.previous == null) return;
        Minecraft.getInstance().getTextureManager().release(this.previousId);
        this.previous.close();
        this.previous = null;
    }

    public void onResourceReload() {
        this.clearBlend();
        this.requestedOverview = null;
        this.discardOverviewRead();
        this.drawnOverview = null;
        this.drawnOverviewRevision = -1L;
        this.syncedCacheRevision = -1L;
        this.initialized = false;
        this.positioned = false;
    }

    public Identifier textureId() {
        return this.textureId;
    }

    public boolean ready() {
        return this.initialized;
    }

    public int originChunkX() {
        return this.originChunkX;
    }

    public int originChunkZ() {
        return this.originChunkZ;
    }

    int pixelAt(int x, int z) {
        return readPixel(this.image, x, z);
    }

    int drawnVersionCount() {
        return this.drawnVersions.size();
    }

    /// 以给定区块为中心的视野重建画布；视野未变化时直接返回。
    ///
    /// 原点小幅平移时复用已有像素并只补绘新进入边界的条带，
    /// 避免拖拽过程中每次都遍历全部区块。
    public void setCenter(int centerChunkX, int centerChunkZ, MapDimensionCache cache,
            MapColorScheme scheme) {
        if (this.blocksPerPixel != 1) {
            this.requestedOverview = null;
            this.discardOverviewRead();
            this.blocksPerPixel = 1;
            this.drawnOverview = null;
            this.drawnOverviewRevision = -1L;
            this.positioned = false;
            this.syncedCacheRevision = -1L;
        }
        if (this.displayedCache != cache) {
            this.displayedCache = cache;
            this.positioned = false;
            this.syncedCacheRevision = -1L;
        }
        int targetX = centerChunkX - CHUNKS_PER_SIDE / 2;
        int targetZ = centerChunkZ - CHUNKS_PER_SIDE / 2;
        ImportedMapStore nextStore = this.resolveImportedStore();
        if (nextStore != this.importedStore || (nextStore != null && nextStore.revision() != this.importedRevision)) {
            this.importedStore = nextStore;
            this.importedRevision = nextStore == null ? -1 : nextStore.revision();
            this.positioned = false;
            this.syncedCacheRevision = -1L;
        }
        if (scheme != this.colorScheme) {
            this.colorScheme = scheme;
            this.positioned = false;
            this.syncedCacheRevision = -1L;
        }
        if (this.positioned && targetX == this.originChunkX && targetZ == this.originChunkZ) {
            this.refreshChangedChunks(cache);
            return;
        }
        if (this.positioned
                && Math.abs(targetX - this.originChunkX) < RECENTER_THRESHOLD_CHUNKS
                && Math.abs(targetZ - this.originChunkZ) < RECENTER_THRESHOLD_CHUNKS) {
            this.refreshChangedChunks(cache);
            return;
        }
        long startedAt = System.nanoTime();
        // 仅当已有画布内容且位移在覆盖范围内时才复用像素，首次定位与大幅跳转走全量重绘。
        boolean scrolled = this.positioned
                && Math.abs(targetX - this.originChunkX) < CHUNKS_PER_SIDE
                && Math.abs(targetZ - this.originChunkZ) < CHUNKS_PER_SIDE
                && (targetX != this.originChunkX || targetZ != this.originChunkZ);
        if (scrolled) {
            long scrollStartedAt = System.nanoTime();
            this.shiftOrigin(targetX, targetZ, cache);
            AtlasProfiling.recordCanvasScroll(System.nanoTime() - scrollStartedAt);
            this.refreshChangedChunks(cache);
        } else {
            this.originChunkX = targetX;
            this.originChunkZ = targetZ;
            this.redraw(cache);
            this.positioned = true;
        }
        AtlasProfiling.recordCanvas(System.nanoTime() - startedAt);
    }

    /// 仅重绘缓存版本发生变化的槽位，探索时无需重建整张画布。
    private void refreshChangedChunks(MapDimensionCache cache) {
        if (cache == null || cache.revision() == this.syncedCacheRevision) {
            return;
        }
        this.waitingForRegion = false;
        long revision = cache.revision();
        Level level = currentLevel();
        boolean changed = false;
        for (int dx = 0; dx < CHUNKS_PER_SIDE; dx++) {
            for (int dz = 0; dz < CHUNKS_PER_SIDE; dz++) {
                int chunkX = this.originChunkX + dx;
                int chunkZ = this.originChunkZ + dz;
                long key = ((long) chunkX << 32) | (chunkZ & 0xFFFFFFFFL);
                Long drawn = this.drawnVersions.get(key);
                if (!cache.prepare(chunkX, chunkZ)) {
                    this.waitingForRegion = true;
                    continue;
                }
                ChunkMapData data = cache.get(chunkX, chunkZ).orElse(null);
                if (data == null && drawn == null) {
                    continue;
                }
                if (data != null && drawn != null && drawn == data.version()) {
                    continue;
                }
                this.redrawChunk(dx, dz, cache, level);
                changed = true;
            }
        }
        this.syncedCacheRevision = revision;
        if (changed && this.initialized) {
            this.upload();
        }
    }

    /// 平移到新原点：先把重叠区域按区块粒度搬移，再补绘边缘条带。
    private void shiftOrigin(int targetX, int targetZ, MapDimensionCache cache) {
        int shiftChunksX = targetX - this.originChunkX;
        int shiftChunksZ = targetZ - this.originChunkZ;
        int originShiftPixelsX = shiftChunksX * ChunkMapData.SIZE;
        int originShiftPixelsZ = shiftChunksZ * ChunkMapData.SIZE;
        movePixels(this.image, originShiftPixelsX, originShiftPixelsZ);
        this.originChunkX = targetX;
        this.originChunkZ = targetZ;
        this.updateImportedMapsForOrigin(targetX, targetZ);
        this.drawnVersions.keySet().removeIf(this::outsideCanvas);
        this.drawEdgeStrips(cache, shiftChunksX, shiftChunksZ);
        if (this.initialized && this.resources != null) this.scrollTexture(originShiftPixelsX, originShiftPixelsZ);
    }

    private void updateImportedMapsForOrigin(int originX, int originZ) {
        if (this.importedStore != null) {
            this.importedMaps = this.importedStore.intersecting(
                    originX * 16 - 32, originZ * 16 - 32,
                    (originX + CHUNKS_PER_SIDE) * 16 + 32,
                    (originZ + CHUNKS_PER_SIDE) * 16 + 32);
        } else {
            this.importedMaps = List.of();
        }
    }

    private boolean outsideCanvas(long key) {
        int chunkX = (int) (key >> 32);
        int chunkZ = (int) key;
        return chunkX < this.originChunkX || chunkX >= this.originChunkX + CHUNKS_PER_SIDE
                || chunkZ < this.originChunkZ || chunkZ >= this.originChunkZ + CHUNKS_PER_SIDE;
    }

    /// 原点移动后，同一世界坐标的像素必须保留在新的局部坐标处。
    static void movePixels(NativeImage image, int originShiftPixelsX, int originShiftPixelsZ) {
        int width = image.getWidth();
        int height = image.getHeight();
        int bytes = (width - Math.abs(originShiftPixelsX)) * 4;
        int rows = height - Math.abs(originShiftPixelsZ);
        if (bytes <= 0 || rows <= 0) return;
        int sourceX = Math.max(0, originShiftPixelsX);
        int destX = Math.max(0, -originShiftPixelsX);
        var buffer = image.getPixelBytes();
        // ByteBuffer.put 的绝对索引重载允许源和目标重叠。行间仍需按移动方向搬移。
        for (int j = 0; j < rows; j++) {
            int y = originShiftPixelsZ < 0 ? height - 1 - j : j;
            buffer.put((y * width + destX) * 4, buffer,
                    ((y + originShiftPixelsZ) * width + sourceX) * 4, bytes);
        }
    }

    /// 同一张纹理不能重叠复制。用中转纹理保留重叠区，CPU 只提交新露出的两条边。
    private void scrollTexture(int dx, int dz) {
        int w = PIXELS - Math.abs(dx);
        int h = PIXELS - Math.abs(dz);
        if (w * h < PIXELS * PIXELS / 2) {
            this.upload();
            return;
        }
        var device = RenderSystem.getDevice();
        if (this.scrollScratch == null) {
            this.scrollScratch = device.createTexture("aleeve_atlas scroll",
                    GpuTexture.USAGE_COPY_SRC | GpuTexture.USAGE_COPY_DST | GpuTexture.USAGE_TEXTURE_BINDING,
                    GpuFormat.RGBA8_UNORM, PIXELS, PIXELS, 1, 1);
        }
        var commands = device.createCommandEncoder();
        var texture = this.resources.texture();
        commands.copyTextureToTexture(texture, this.scrollScratch, 0, 0, 0, Math.max(dx, 0), Math.max(dz, 0), w, h);
        commands.copyTextureToTexture(this.scrollScratch, texture, 0, Math.max(-dx, 0), Math.max(-dz, 0), 0, 0, w, h);
        if (dz != 0) {
            int y = dz > 0 ? h : 0;
            commands.writeToTexture(texture, this.image.getPixelBytes().slice(y * PIXELS * 4, Math.abs(dz) * PIXELS * 4),
                    0, 0, 0, y, PIXELS, Math.abs(dz));
        }
        if (dx != 0) {
            int x = dx > 0 ? w : 0;
            int y = Math.max(-dz, 0);
            int bytes = Math.abs(dx) * 4;
            if (this.stripScratch == null || this.stripScratch.getWidth() < Math.abs(dx)) {
                if (this.stripScratch != null) this.stripScratch.close();
                this.stripScratch = new NativeImage(Math.max(64, Math.abs(dx)), PIXELS, false);
            }
            var src = this.image.getPixelBytes();
            var dst = this.stripScratch.getPixelBytes();
            for (int row = 0; row < h; row++) {
                dst.put(row * bytes, src, ((row + y) * PIXELS + x) * 4, bytes);
            }
            commands.writeToTexture(texture, dst.limit(h * bytes), 0, 0, x, y, Math.abs(dx), h);
        }
    }

    private void drawEdgeStrips(MapDimensionCache cache, int shiftChunksX, int shiftChunksZ) {
        if (cache == null) {
            return;
        }
        Level level = currentLevel();
        // 横向条带：左或右边缘的若干列。
        if (shiftChunksX != 0) {
            int firstDx = shiftChunksX > 0 ? CHUNKS_PER_SIDE - shiftChunksX : 0;
            int count = Math.abs(shiftChunksX);
            for (int i = 0; i < count; i++) {
                int dx = firstDx + i;
                for (int dz = 0; dz < CHUNKS_PER_SIDE; dz++) {
                    this.redrawChunk(dx, dz, cache, level);
                }
            }
        }
        // 纵向条带：上或下边缘的若干行，跳过已由横向条带覆盖的角落。
        if (shiftChunksZ != 0) {
            int firstDz = shiftChunksZ > 0 ? CHUNKS_PER_SIDE - shiftChunksZ : 0;
            int count = Math.abs(shiftChunksZ);
            for (int i = 0; i < count; i++) {
                int dz = firstDz + i;
                for (int dx = 0; dx < CHUNKS_PER_SIDE; dx++) {
                    if (shiftChunksX != 0) {
                        int firstDx = shiftChunksX > 0 ? CHUNKS_PER_SIDE - shiftChunksX : 0;
                        if (dx >= firstDx && dx < firstDx + Math.abs(shiftChunksX)) {
                            continue;
                        }
                    }
                    this.redrawChunk(dx, dz, cache, level);
                }
            }
        }
    }

    /// 按画布局部坐标重绘单个区块槽位。
    private void redrawChunk(int dx, int dz, MapDimensionCache cache, Level level) {
        int chunkX = this.originChunkX + dx;
        int chunkZ = this.originChunkZ + dz;
        int baseX = dx * ChunkMapData.SIZE;
        int baseZ = dz * ChunkMapData.SIZE;
        long key = ((long) chunkX << 32) | (chunkZ & 0xFFFFFFFFL);
        ChunkMapData data = null;
        if (cache.prepare(chunkX, chunkZ)) data = cache.get(chunkX, chunkZ).orElse(null);
        else this.waitingForRegion = true;
        if (data != null) {
            this.drawChunk(data, baseX, baseZ, level);
            this.drawnVersions.put(key, data.version());
        } else {
            // 未探索且未被队友同步的区块绘制网格底纹。
            this.drawUnexplored(baseX, baseZ);
            this.drawnVersions.remove(key);
        }
    }

    private void redraw(MapDimensionCache cache) {
        this.drawnVersions.clear();
        if (cache == null) {
            this.syncedCacheRevision = -1L;
            this.fill(MapPalette.TRANSPARENT);
        } else {
            long revision = cache.revision();
            this.updateImportedMapsForOrigin(this.originChunkX, this.originChunkZ);
            Level level = currentLevel();
            for (int dx = 0; dx < CHUNKS_PER_SIDE; dx++) {
                for (int dz = 0; dz < CHUNKS_PER_SIDE; dz++) {
                    this.redrawChunk(dx, dz, cache, level);
                }
            }
            this.syncedCacheRevision = revision;
        }
        if (this.initialized) {
            this.upload();
        }
    }

    /// 未探索区块底纹：深色底加每 4 像素的网格线，与已探索地形形成明确区分。
    private void drawUnexplored(int baseX, int baseZ) {
        boolean hasImported = !this.importedMaps.isEmpty();
        for (int localZ = 0; localZ < ChunkMapData.SIZE; localZ++) {
            boolean zLine = this.showUnexploredGrid && (localZ & 3) == 0;
            for (int localX = 0; localX < ChunkMapData.SIZE; localX++) {
                boolean line = zLine || (this.showUnexploredGrid && (localX & 3) == 0);
                int imported = hasImported ? this.importedColor(baseX + localX, baseZ + localZ) : 0;
                this.setPixel(baseX + localX, baseZ + localZ,
                        imported != 0 ? imported : line ? UNEXPLORED_GRID_COLOR : UNEXPLORED_BASE_COLOR);
            }
        }
    }

    private void drawChunk(ChunkMapData data, int baseX, int baseZ, Level level) {
        BlockPos.MutableBlockPos cursor = new BlockPos.MutableBlockPos();
        int[] lighting = ChunkColorizer.lighting(data, this.colorScheme);
        boolean hasImported = !this.importedMaps.isEmpty();
        for (int localZ = 0; localZ < ChunkMapData.SIZE; localZ++) {
            for (int localX = 0; localX < ChunkMapData.SIZE; localX++) {
                int shadow = lighting == null ? 0 : lighting[localZ * ChunkMapData.SIZE + localX];
                int color = ChunkColorizer.colorAt(data, localX, localZ, this.colorScheme,
                        level, cursor, shadow);
                if (color == 0 && hasImported) color = this.importedColor(baseX + localX, baseZ + localZ);
                this.setPixel(baseX + localX, baseZ + localZ, color);
            }
        }
    }

    private void fill(int argb) {
        for (int y = 0; y < PIXELS; y++) {
            for (int x = 0; x < PIXELS; x++) {
                this.setPixel(x, y, argb);
            }
        }
    }

    private int importedColor(int x, int z) {
        return importedColor(this.importedMaps, this.originChunkX, this.originChunkZ, x, z);
    }

    private static int importedColor(List<MapSnapshot> maps, int originChunkX, int originChunkZ,
            int x, int z) {
        return MapColor.getColorFromPackedId(ImportedMapStore.pixelAt(maps,
                originChunkX * 16 + x, originChunkZ * 16 + z));
    }

    private static Level currentLevel() {
        Minecraft minecraft = Minecraft.getInstance();
        return minecraft == null ? null : minecraft.level;
    }

    static int readPixel(NativeImage image, int x, int z) {
        return image.getPixel(x, z);
    }

    /// 写入原生纹理坐标，X 向右、Y 向下，与原版地图纹理一致。
    private void setPixel(int x, int y, int argb) {
        setPixel(this.image, x, y, argb);
    }

    private static void setPixel(NativeImage target, int x, int y, int argb) {
        if (x < 0 || x >= PIXELS || y < 0 || y >= PIXELS) {
            return;
        }
        target.setPixel(x, y, argb);
    }

    /// 释放纹理：从纹理管理器注销并关闭，避免注册表残留已关闭对象。
    public void close() {
        this.clearBlend();
        this.requestedOverview = null;
        this.discardOverviewRead();
        this.drawnOverview = null;
        this.drawnOverviewRevision = -1L;
        this.syncedCacheRevision = -1L;
        try {
            if (this.initialized) {
                Minecraft.getInstance().getTextureManager().release(this.textureId);
            }
        } catch (Exception e) {
            LOGGER.warn("Failed to release world map canvas", e);
        } finally {
            this.initialized = false;
            if (this.scrollScratch != null) this.scrollScratch.close();
            if (this.stripScratch != null) this.stripScratch.close();
            this.scrollScratch = null;
            this.stripScratch = null;
            // 关闭后画布内容失效，重新打开时必须走全量重绘。
            this.positioned = false;
            if (this.resources != null) {
                this.resources.close();
                this.resources = null;
            }
        }
    }
}
