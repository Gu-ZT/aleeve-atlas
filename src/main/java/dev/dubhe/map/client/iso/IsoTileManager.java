package dev.dubhe.map.client.iso;

import com.mojang.blaze3d.platform.NativeImage;
import com.mojang.blaze3d.systems.RenderSystem;
import com.mojang.renderpearl.api.GpuFormat;
import com.mojang.renderpearl.api.textures.FilterMode;
import com.mojang.renderpearl.api.textures.GpuTexture;
import dev.dubhe.map.AleeveAtlas;
import dev.dubhe.map.config.AtlasClientConfigs;
import dev.dubhe.map.config.IsoMapStyle;
import dev.dubhe.map.iso.IsoBlockLooks;
import dev.dubhe.map.iso.IsoDimensionCache;
import dev.dubhe.map.iso.IsoLightScene;
import dev.dubhe.map.iso.IsoProjection;
import dev.dubhe.map.iso.IsoTileBaker;
import dev.dubhe.map.iso.IsoTileImage;
import dev.dubhe.map.map.ChunkMapData;
import dev.dubhe.map.map.MapDimensionCache;
import dev.dubhe.map.map.MapSlice;
import it.unimi.dsi.fastutil.longs.Long2LongOpenHashMap;
import it.unimi.dsi.fastutil.longs.Long2ObjectLinkedOpenHashMap;
import it.unimi.dsi.fastutil.longs.Long2ObjectOpenHashMap;
import it.unimi.dsi.fastutil.longs.LongLinkedOpenHashSet;
import it.unimi.dsi.fastutil.longs.LongOpenHashSet;
import net.minecraft.client.Minecraft;
import net.minecraft.client.renderer.texture.ExternalTextureProvider;
import net.minecraft.client.renderer.texture.TextureResources;
import net.minecraft.resources.Identifier;
import net.minecraft.world.level.Level;
import org.jspecify.annotations.Nullable;
import org.lwjgl.system.MemoryUtil;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.nio.ByteOrder;
import java.util.concurrent.ArrayBlockingQueue;
import java.util.concurrent.ConcurrentLinkedQueue;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.atomic.AtomicInteger;

/// 客户端 2.5D 瓦片管理器：负责后台异步烘焙、LRU 瓦片缓存、GPU 纹理上传与表面高度拾取。
public final class IsoTileManager {
    private static final Logger LOGGER = LoggerFactory.getLogger("aleeve_atlas/isotiles");
    // 4K 下每格约 2 个物理像素时，整屏会占用约 500 块精细瓦片。容量按纹理字节数计算。
    private static final int DETAIL_BUDGET = 192 * 1024 * 1024;
    private static final int MINIMAP_RESERVE = 32;
    private static final int BASE_CAPACITY = 256;
    private static final int MAX_IN_FLIGHT = 8;
    private static final long MERGE_NANOS = 100_000_000L;
    private static final long SUBMIT_BUDGET_NANOS = 850_000L;
    private static final AtomicInteger THREAD_ID = new AtomicInteger();

    private static final ExecutorService BAKER_POOL = Executors.newFixedThreadPool(2, task -> {
        Thread thread = new Thread(task, "atlas-iso-baker-" + THREAD_ID.incrementAndGet());
        thread.setDaemon(true);
        thread.setPriority(Thread.NORM_PRIORITY - 1);
        return thread;
    });

    public record SurfaceHit(int blockX, int blockY, int blockZ) {
    }

    private record CompletedBake(String dimKey, long tileKey, long generation, @Nullable IsoTileImage image,
            @Nullable IsoLightScene scene) {
    }

    private static final class GpuTile {
        final Identifier textureId;
        @Nullable TextureResources resources;
        boolean registered;

        GpuTile(Identifier textureId) {
            this.textureId = textureId;
        }

        void upload(IsoTileImage tile, NativeImage staging) {
            var buffer = staging.getPixelBytes().order(ByteOrder.LITTLE_ENDIAN).asIntBuffer();
            buffer.put(tile.pixels());
            // 电影级预览只含两层，不能把上一块瓦片的间接光当作本块的材质标记。
            if (buffer.hasRemaining()) MemoryUtil.memSet(buffer, 0);
            if (this.resources == null) {
                var device = RenderSystem.getDevice();
                var texture = device.createTexture("aleeve_atlas iso tile",
                        GpuTexture.USAGE_TEXTURE_BINDING | GpuTexture.USAGE_COPY_SRC | GpuTexture.USAGE_COPY_DST,
                        GpuFormat.RGBA8_UNORM, staging.getWidth(), staging.getHeight(), 1, 1);
                this.resources = new TextureResources(texture, device.createTextureView(texture),
                        RenderSystem.getSamplerCache().getClampToEdge(FilterMode.NEAREST));
            }
            staging.writeToGpuTexture(RenderSystem.getDevice().createCommandEncoder(), this.resources.texture());
            if (!this.registered) {
                Minecraft.getInstance().getTextureManager()
                        .registerProvider(this.textureId, new ExternalTextureProvider(this.resources));
                this.registered = true;
            }
        }

        void reregister() {
            if (this.resources != null) {
                Minecraft.getInstance().getTextureManager()
                        .registerProvider(this.textureId, new ExternalTextureProvider(this.resources));
                this.registered = true;
            }
        }

        void close() {
            if (this.registered) {
                Minecraft.getInstance().getTextureManager().release(this.textureId);
                this.registered = false;
            }
            if (this.resources != null) {
                this.resources.close();
                this.resources = null;
            }
        }
    }

    private int capacity = BASE_CAPACITY;
    private String activeDimensionKey = "";
    private MapSlice activeSlice = MapSlice.SURFACE;
    private boolean depthShading;
    private @Nullable IsoMinimapTexture previous;
    private long transitionStart;
    private boolean previousCave;
    private IsoMapStyle activeStyle = IsoMapStyle.SMOOTH;
    private volatile long generation;
    private final Long2ObjectLinkedOpenHashMap<IsoTileImage> tiles = new Long2ObjectLinkedOpenHashMap<>();
    private final IsoOverview overview = new IsoOverview(this);
    private final IsoCompute compute = new IsoCompute();
    private final ArrayBlockingQueue<IsoLightScene> scenes = new ArrayBlockingQueue<>(MAX_IN_FLIGHT);
    private final Long2LongOpenHashMap dirtySince = new Long2LongOpenHashMap();
    // GPU 纹理随瓦片淘汰。计算路径只保留 CPU 底色和拾取表，额外的光照层留在 GPU。
    private final Long2ObjectOpenHashMap<GpuTile> gpuTiles = new Long2ObjectOpenHashMap<>();
    private NativeImage staging = new NativeImage(IsoTileImage.WIDTH, IsoTileImage.HEIGHT * IsoTileImage.BASE_PLANES, false);
    // 空瓦片使用独立的有界负缓存，不驱逐已有纹理。对应区域发生变化时移除。
    private final LongLinkedOpenHashSet empty = new LongLinkedOpenHashSet();
    private final LongOpenHashSet inFlight = new LongOpenHashSet();
    private final LongOpenHashSet previews = new LongOpenHashSet();
    private final LongOpenHashSet refining = new LongOpenHashSet();
    private final LongOpenHashSet stale = new LongOpenHashSet();
    private final ConcurrentLinkedQueue<CompletedBake> completed = new ConcurrentLinkedQueue<>();
    private static final AtomicInteger TEXTURE_SEQ = new AtomicInteger();
    private IsoMinimapTexture minimapTexture = new IsoMinimapTexture(IsoMinimapTexture.defaultId());

    public int detailLimit() {
        return Math.min(1024, DETAIL_BUDGET / (this.staging.getWidth() * this.staging.getHeight() * 4));
    }

    public void reserveDetail(int count) {
        this.capacity = Math.clamp(count + MINIMAP_RESERVE, BASE_CAPACITY, this.detailLimit());
        this.evictCpuTiles();
    }

    public IsoOverview overview() {
        return this.overview;
    }

    boolean ready(int minU, int minV, int maxU, int maxV) {
        for (int v = minV; v <= maxV; v++) {
            for (int u = minU; u <= maxU; u++) {
                long key = IsoProjection.packTile(u, v);
                if (this.empty.contains(key)) continue;
                if (!this.tiles.containsKey(key) || this.previews.contains(key) || this.refining.contains(key)) return false;
            }
        }
        return true;
    }

    public boolean displaysSurface(String dimensionId) {
        return !this.activeSlice.cave() && this.activeDimensionKey.endsWith("/" + dimensionId);
    }

    public String activeDimensionKey() {
        return this.activeDimensionKey;
    }

    public IsoMinimapTexture minimapTexture() {
        return this.minimapTexture;
    }

    public void ensureMinimapRegistered() {
        // 世界地图在 HUD 提取完纹理视图后也会调用 switchLayer。只能在下一次客户端 tick 更换小地图。
        int planes = this.staging.getHeight() / IsoTileImage.HEIGHT;
        if (this.minimapTexture.planes() != planes) {
            this.minimapTexture.close();
            this.minimapTexture = new IsoMinimapTexture(IsoMinimapTexture.defaultId(), planes);
        }
        if (!this.minimapTexture.ready()) {
            this.minimapTexture.register();
        }
    }

    public void onResourceReload() {
        this.endTransition();
        this.overview.register();
        if (this.minimapTexture.ready()) {
            this.minimapTexture.register();
        }
        for (GpuTile gpu : this.gpuTiles.values()) {
            gpu.reregister();
        }
    }

    public void switchDimension(String dimensionKey) {
        this.switchLayer(dimensionKey, MapSlice.SURFACE);
    }

    public void switchLayer(String dimensionKey, MapSlice slice) {
        IsoMapStyle style = AtlasClientConfigs.CONFIG.map.isoMapStyle;
        boolean shading = slice.cave() && !slice.fullCave() && AtlasClientConfigs.CONFIG.caves.depthShading;
        boolean sameWorld = this.activeDimensionKey.equals(dimensionKey);
        boolean sameLayer = this.activeSlice.sameLayer(slice);
        if (sameWorld && sameLayer && this.activeStyle == style && shading == this.depthShading) {
            return;
        }
        // 只保留上一张已拼好的 HUD 图，不持有两套瓦片。跨世界、重载和切换画质时禁止混合。
        boolean blend = sameWorld && !sameLayer && this.minimapTexture.ready() && this.activeStyle == style;
        IsoMinimapTexture old = this.minimapTexture;
        if (blend) {
            Identifier id = old.textureId().equals(IsoMinimapTexture.defaultId())
                    ? AleeveAtlas.id("minimap_iso_alternate") : IsoMinimapTexture.defaultId();
            this.minimapTexture = new IsoMinimapTexture(id, old.planes());
        }
        // 样式只影响派生瓦片。换代后丢弃仍在后台计算的旧结果，保留区块壳层。
        this.clearAll();
        if (blend) {
            this.previous = old;
            this.previousCave = this.activeSlice.cave();
            this.transitionStart = System.nanoTime() + 350_000_000L;
        }
        if ((style == IsoMapStyle.CINEMATIC) != (this.activeStyle == IsoMapStyle.CINEMATIC)) {
            int planes = style == IsoMapStyle.CINEMATIC ? IsoTileImage.CINEMATIC_PLANES : IsoTileImage.BASE_PLANES;
            this.staging.close();
            this.staging = new NativeImage(IsoTileImage.WIDTH, IsoTileImage.HEIGHT * planes, false);
        }
        this.activeDimensionKey = dimensionKey;
        this.activeSlice = slice;
        this.depthShading = shading;
        this.activeStyle = style;
    }

    public @Nullable IsoMinimapTexture previousMinimap() { return this.previous; }
    public boolean previousCave() { return this.previousCave; }

    public float transition() {
        if (this.previous == null) return 1;
        float t = Math.clamp((System.nanoTime() - this.transitionStart) / 280_000_000.0F, 0, 1);
        return t * t * (3 - 2 * t);
    }

    private void endTransition() {
        if (this.previous != null) this.previous.close();
        this.previous = null;
    }

    IsoTileBaker.ChunkLookup lookup(@Nullable IsoDimensionCache iso, @Nullable MapDimensionCache flat, @Nullable Level level) {
        return IsoTileBaker.lookup(iso, flat, level, this.activeSlice, this.depthShading);
    }

    /// 洞穴无远距离日影。洞口封闭或挖穿时，旧地板和新地板所在的两段投影都要更新。
    public void invalidateCave(ChunkMapData data, @Nullable ChunkMapData old) {
        if (!this.activeSlice.sameLayer(data.slice())) return;
        var range = data.visibleHeights();
        var before = old != null ? old.visibleHeights() : range;
        int floor = Math.min(range.bottom(), before.bottom());
        int top = Math.max(range.top(), before.top());
        if (top < floor) return;
        int x = data.chunkX() * 16;
        int z = data.chunkZ() * 16;
        this.overview.explore(data.chunkX(), data.chunkZ(), floor - 3, top);
        this.invalidateArea(x - 9, x + 24, IsoProjection.v(top + 10, z - 9), IsoProjection.v(floor - 12, z + 25));
    }

    /// 将区块 `(chunkX, chunkZ)` 对应的所有 2.5D 瓦片（含阴影影响邻域）标脏以重新烘焙。
    public void invalidateChunk(int chunkX, int chunkZ, int minY, int maxY) {
        this.invalidateChunk(chunkX, chunkZ, minY, maxY, minY, maxY);
    }

    public void invalidateChunk(int chunkX, int chunkZ, int minY, int maxY, int floor, int top) {
        this.overview.explore(chunkX, chunkZ, floor, top);
        int minX = chunkX * 16 - IsoTileBaker.SHADOW_REACH;
        int maxX = chunkX * 16 + 15 + IsoTileBaker.SHADOW_REACH;
        int minZ = chunkZ * 16 - IsoTileBaker.SKY_REACH - 1;
        int maxZ = chunkZ * 16 + 16 + IsoTileBaker.SKY_REACH;
        this.invalidateArea(minX, maxX, IsoProjection.v(maxY, minZ), IsoProjection.v(minY, maxZ));
    }

    public void invalidateLight(int x, int z, int minY, int maxY) {
        // 跨区块颜色追踪最多 8 格；传播范围由世界按实际变化的区块通知。
        this.invalidateArea(x * 16 - 8, x * 16 + 23,
                IsoProjection.v((maxY | 15) + 25, z * 16 - 9), IsoProjection.v((minY & ~15) - 8, z * 16 + 24));
    }

    private void invalidateArea(double minX, double maxX, double minV, double maxV) {
        this.overview.invalidate(minX, maxX, minV, maxV);
        int minTU = IsoProjection.tileU(minX);
        int maxTU = IsoProjection.tileU(maxX);
        int minTV = IsoProjection.tileV(minV);
        int maxTV = IsoProjection.tileV(maxV);
        for (int tv = minTV; tv <= maxTV; tv++) {
            for (int tu = minTU; tu <= maxTU; tu++) {
                long key = IsoProjection.packTile(tu, tv);
                this.empty.remove(key);
                if (this.tiles.containsKey(key) || this.inFlight.contains(key)) {
                    if (this.stale.add(key)) this.dirtySince.put(key, System.nanoTime());
                }
            }
        }
    }

    /// 吸收后台已完成的烘焙结果；返回是否有新瓦片完成。
    public boolean drainCompleted() {
        boolean any = false;
        CompletedBake done;
        long deadline = System.nanoTime() + SUBMIT_BUDGET_NANOS;
        while ((!any || System.nanoTime() < deadline) && (done = this.completed.poll()) != null) {
            if (done.generation != this.generation || !done.dimKey.equals(this.activeDimensionKey)) {
                continue;
            }
            this.inFlight.remove(done.tileKey);
            this.refining.remove(done.tileKey);
            IsoTileImage image = done.image;
            if (image == null) {
                // 高画质失败时保留已显示的预览或上一块瓦片。下次数据变更可重试。
                if (this.tiles.containsKey(done.tileKey)) continue;
                image = IsoTileImage.empty(IsoProjection.unpackTileU(done.tileKey), IsoProjection.unpackTileV(done.tileKey));
            }
            boolean compute = done.scene != null && !image.isEmpty();
            boolean preview = this.activeStyle == IsoMapStyle.CINEMATIC
                    && image.planes() == IsoTileImage.BASE_PLANES && !compute;
            if (preview) this.previews.add(done.tileKey);
            IsoTileImage previous = image.isEmpty() ? this.tiles.remove(done.tileKey)
                    : this.tiles.putAndMoveToLast(done.tileKey, image);
            this.evictCpuTiles();
            if (image.isEmpty()) {
                this.overview.remove(done.tileKey);
                if (!this.stale.remove(done.tileKey)) {
                    this.empty.addAndMoveToLast(done.tileKey);
                    if (this.empty.size() > 2048) this.empty.removeFirstLong();
                }
                this.dirtySince.remove(done.tileKey);
                if (previous != null) this.minimapTexture.markDirty(image);
                GpuTile gpu = this.gpuTiles.remove(done.tileKey);
                if (gpu != null) gpu.close();
            } else if (compute || previous == null || !image.samePixels(previous)) {
                // GPU 路径即使底色相同，邻区的次级射线输入也可能变化。
                GpuTile gpu = this.gpuTiles.computeIfAbsent(done.tileKey, key -> new GpuTile(
                        AleeveAtlas.id("iso_tile_" + TEXTURE_SEQ.incrementAndGet())));
                gpu.upload(image, this.staging);
                if (compute && !this.compute.dispatch(done.scene, gpu.resources.texture())) this.previews.add(done.tileKey);
                this.minimapTexture.markDirty(image);
                this.overview.changed(done.tileKey);
            }
            if (done.scene != null) this.scenes.offer(done.scene);
            any = true;
        }
        return any;
    }

    /// 请求烘焙覆盖指定 `(u, v)` 矩形范围的瓦片，并在完成后供小地图与世界地图使用。
    public void requestArea(double minU, double minV, double maxU, double maxV,
            @Nullable IsoDimensionCache isoCache, @Nullable MapDimensionCache flatCache, @Nullable Level level) {
        if (isoCache == null && flatCache == null) {
            return;
        }
        int minTU = IsoProjection.tileU(minU);
        int maxTU = IsoProjection.tileU(maxU);
        int minTV = IsoProjection.tileV(minV);
        int maxTV = IsoProjection.tileV(maxV);
        boolean film = this.activeStyle == IsoMapStyle.CINEMATIC;
        int centerU = IsoProjection.tileU((minU + maxU) * 0.5);
        int centerV = IsoProjection.tileV((minV + maxV) * 0.5);
        int radius = Math.max(Math.max(centerU - minTU, maxTU - centerU), Math.max(centerV - minTV, maxTV - centerV));
        IsoTileBaker.ChunkLookup lookup = null;
        // 按距视口中心的方环遍历。先补齐预览，再细化；大视口按距离混排，避免预览挤掉待细化的瓦片。
        boolean large = (long) (maxTU - minTU + 1) * (maxTV - minTV + 1) > this.capacity;
        int passes = film && !large ? 2 : 1;
        for (int pass = 0; pass < passes; pass++) {
            if (pass == 1 && this.previews.isEmpty() && this.stale.isEmpty()) break;
            for (int r = 0; r <= radius; r++) {
                for (int v = Math.max(minTV, centerV - r); v <= Math.min(maxTV, centerV + r); v++) {
                    int stride = Math.abs(v - centerV) == r ? 1 : 2 * r;
                    for (int u = centerU - r; u <= centerU + r; u += stride) {
                        if (this.inFlight.size() >= MAX_IN_FLIGHT) return;
                        if (u < minTU || u > maxTU) continue;
                        long key = IsoProjection.packTile(u, v);
                        if (this.inFlight.contains(key) || this.empty.contains(key)) continue;
                        boolean missing = !this.tiles.containsKey(key);
                        boolean refine = this.previews.contains(key);
                        if (!missing && !this.stale.contains(key) && !refine) continue;
                        if (passes == 2 && (pass == 0) != missing) continue;
                        // 已显示的电影级瓦片合并相邻更新。首张预览及切换画质不等待。
                        if (film && !missing && !refine
                                && System.nanoTime() - this.dirtySince.get(key) < MERGE_NANOS) continue;
                        if (lookup == null) lookup = this.lookup(isoCache, flatCache, level);
                        boolean preview = film && missing && !this.compute.available();
                        this.schedule(u, v, key, lookup, preview ? IsoMapStyle.SMOOTH : this.activeStyle);
                    }
                }
            }
        }
    }

    /// 概览只请求索引中存在、并且该级缓存确实缺失的瓦片。沿用小地图的捕获与调度。
    void requestOverview(long key, IsoTileBaker.ChunkLookup lookup) {
        if (this.inFlight.contains(key) || this.empty.contains(key)) return;
        boolean missing = !this.tiles.containsKey(key);
        if (!missing && !this.stale.contains(key) && !this.previews.contains(key)) return;
        if (this.inFlight.size() >= MAX_IN_FLIGHT - 1) return;
        if (!missing && this.stale.contains(key)
                && System.nanoTime() - this.dirtySince.get(key) < MERGE_NANOS) return;
        this.schedule(IsoProjection.unpackTileU(key), IsoProjection.unpackTileV(key), key, lookup, this.activeStyle);
    }

    boolean hasTexture(long key) {
        return this.gpuTiles.containsKey(key);
    }

    boolean empty(long key) {
        return this.empty.contains(key);
    }

    boolean settled(long key) {
        return !this.inFlight.contains(key) && !this.previews.contains(key) && !this.stale.contains(key);
    }

    boolean reduce(long key, GpuTexture target) {
        GpuTile gpu = this.gpuTiles.get(key);
        return gpu != null && this.compute.reduce(gpu.resources.texture(), target);
    }

    private void schedule(int u, int v, long key, IsoTileBaker.ChunkLookup lookup, IsoMapStyle style) {
        this.dirtySince.remove(key);
        this.stale.remove(key);
        if (this.previews.remove(key)) this.refining.add(key);
        this.inFlight.add(key);
        long gen = this.generation;
        String dimKey = this.activeDimensionKey;
        boolean useCompute = style == IsoMapStyle.CINEMATIC && this.compute.available();
        BAKER_POOL.execute(() -> {
            if (gen != this.generation) return;
            try {
                IsoLightScene scene = null;
                if (useCompute) {
                    scene = this.scenes.poll();
                    if (scene == null) scene = new IsoLightScene();
                }
                IsoTileImage image = scene == null ? IsoTileBaker.bake(u, v, lookup, IsoBlockLooks.get(), style)
                        : IsoTileBaker.prepareLighting(u, v, lookup, IsoBlockLooks.get(), scene);
                if (gen == this.generation) this.completed.add(new CompletedBake(dimKey, key, gen, image, scene));
            } catch (Exception e) {
                LOGGER.warn("Failed to bake 2.5D tile {},{}", u, v, e);
                this.completed.add(new CompletedBake(dimKey, key, gen, null, null));
            }
        });
    }

    public @Nullable IsoTileImage tile(long key) {
        if (this.empty.contains(key)) {
            return IsoTileImage.empty(IsoProjection.unpackTileU(key), IsoProjection.unpackTileV(key));
        }
        return this.tiles.getAndMoveToLast(key);
    }

    /// 获取已上传到 GPU 的瓦片纹理 ID（用于世界地图直接绘制）；若瓦片未就绪或为空则返回 `null`。
    public @Nullable Identifier gpuTexture(int tileU, int tileV) {
        long key = IsoProjection.packTile(tileU, tileV);
        var gpu = this.gpuTiles.get(key);
        if (gpu == null) return null;
        this.tiles.getAndMoveToLast(key);
        return gpu.textureId;
    }

    private @Nullable GpuTexture minimapPage(long key) {
        this.tiles.getAndMoveToLast(key);
        var gpu = this.gpuTiles.get(key);
        return gpu == null ? null : gpu.resources.texture();
    }

    /// 根据 2.5D 地图坐标 `(u, v)` 反查命中表面的真实世界方块坐标 `(x, y, z)`。
    public @Nullable SurfaceHit pickSurface(double u, double v) {
        var overviewHit = this.overview.pick(u, v);
        if (overviewHit != null) return overviewHit;
        int tu = IsoProjection.tileU(u);
        int tv = IsoProjection.tileV(v);
        IsoTileImage tile = this.tiles.get(IsoProjection.packTile(tu, tv));
        if (tile == null || tile.isEmpty()) {
            return null;
        }
        int localU = (int) Math.floor(u) - tu * IsoProjection.TILE_UNITS;
        double localV = v - tv * (double) IsoProjection.TILE_UNITS;
        short sy = tile.pickY(localU, localV);
        if (sy == IsoTileImage.NO_SURFACE) {
            return null;
        }
        return new SurfaceHit((int) Math.floor(u), sy, tile.pickZ(localU, localV));
    }

    /// 查询世界 `(worldX, worldZ)` 处的地表高度（用于贴地覆层与无 Y 坐标的标记投影）。
    public static double surfaceYAt(int worldX, int worldZ, @Nullable MapDimensionCache flatCache, double fallbackY) {
        if (flatCache == null) {
            return fallbackY;
        }
        var opt = flatCache.peek(worldX >> 4, worldZ >> 4);
        if (opt.isEmpty()) {
            return fallbackY;
        }
        ChunkMapData data = opt.get();
        if (data.isEmpty()) {
            return fallbackY;
        }
        return data.heightAt(worldX & 15, worldZ & 15) + 1.0;
    }

    public void updateMinimap(double centerU, double centerV,
            @Nullable IsoDimensionCache isoCache, @Nullable MapDimensionCache flatCache, @Nullable Level level) {
        this.ensureMinimapRegistered();
        this.evictCpuTiles();
        this.drainCompleted();
        double half = IsoMinimapTexture.UNITS / 2.0;
        this.requestArea(centerU - half, centerV - half, centerU + half, centerV + half,
                isoCache, flatCache, level);
        this.minimapTexture.update(centerU, centerV, this::minimapPage);
        if (this.previous != null) {
            long center = IsoProjection.packTile(IsoProjection.tileU(centerU), IsoProjection.tileV(centerV));
            if (this.tiles.containsKey(center)) this.transitionStart = Math.min(this.transitionStart, System.nanoTime());
            if (this.transition() >= 1) this.endTransition();
        }
    }

    public void clearAll() {
        this.endTransition();
        this.generation++;
        this.capacity = BASE_CAPACITY;
        this.overview.close();
        this.activeDimensionKey = "";
        this.tiles.clear();
        this.empty.clear();
        this.closeGpuTiles();
        this.inFlight.clear();
        this.previews.clear();
        this.refining.clear();
        this.stale.clear();
        this.dirtySince.clear();
        this.completed.clear();
        this.minimapTexture.clear();
    }

    public void close() {
        this.clearAll();
        this.compute.close();
        this.scenes.clear();
        this.minimapTexture.close();
        this.staging.close();
    }

    private void evictCpuTiles() {
        if (this.tiles.size() <= this.capacity) {
            return;
        }
        // 缩远时逐帧回收，不在一次更新内销毁数百个纹理。
        int remaining = 8;
        while (this.tiles.size() > this.capacity && remaining-- > 0) {
            long key = this.tiles.firstLongKey();
            IsoTileImage evicted = this.tiles.removeFirst();
            if (!evicted.isEmpty()) this.minimapTexture.markDirty(evicted);
            this.dirtySince.remove(key);
            this.stale.remove(key);
            this.previews.remove(key);
            this.refining.remove(key);
            GpuTile gpu = this.gpuTiles.remove(key);
            if (gpu != null) {
                gpu.close();
            }
        }
    }

    private void closeGpuTiles() {
        for (GpuTile gpu : this.gpuTiles.values()) {
            gpu.close();
        }
        this.gpuTiles.clear();
    }
}
