package dev.dubhe.map.client.iso;

import com.mojang.blaze3d.platform.NativeImage;
import com.mojang.blaze3d.systems.RenderSystem;
import com.mojang.renderpearl.api.textures.FilterMode;
import dev.dubhe.map.AleeveAtlas;
import dev.dubhe.map.iso.IsoBlockLooks;
import dev.dubhe.map.iso.IsoDimensionCache;
import dev.dubhe.map.iso.IsoProjection;
import dev.dubhe.map.iso.IsoTileBaker;
import dev.dubhe.map.iso.IsoTileImage;
import dev.dubhe.map.map.ChunkMapData;
import dev.dubhe.map.map.MapDimensionCache;
import net.minecraft.client.Minecraft;
import net.minecraft.client.renderer.texture.ExternalTextureProvider;
import net.minecraft.client.renderer.texture.TextureResources;
import net.minecraft.resources.Identifier;
import net.minecraft.world.level.Level;
import org.jspecify.annotations.Nullable;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.util.HashSet;
import java.util.Iterator;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentLinkedQueue;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.atomic.AtomicInteger;

/// 客户端 2.5D 瓦片管理器：负责后台异步烘焙、LRU 瓦片缓存、GPU 纹理上传与表面高度拾取。
public final class IsoTileManager {
    private static final Logger LOGGER = LoggerFactory.getLogger("aleeve_atlas/isotiles");
    private static final int MAX_CPU_TILES = 256;
    private static final int MAX_GPU_TILES = 96;
    private static final int MAX_IN_FLIGHT = 8;
    private static final AtomicInteger THREAD_ID = new AtomicInteger();

    private static final ExecutorService BAKER_POOL = Executors.newFixedThreadPool(2, task -> {
        Thread thread = new Thread(task, "atlas-iso-baker-" + THREAD_ID.incrementAndGet());
        thread.setDaemon(true);
        thread.setPriority(Thread.NORM_PRIORITY - 1);
        return thread;
    });

    public record SurfaceHit(int blockX, int blockY, int blockZ) {
    }

    private record CompletedBake(String dimKey, long tileKey, long generation, IsoTileImage image) {
    }

    private static final class GpuTile {
        final Identifier textureId;
        final NativeImage image;
        @Nullable TextureResources resources;
        boolean registered;

        GpuTile(Identifier textureId) {
            this.textureId = textureId;
            this.image = new NativeImage(IsoProjection.TILE_PIXELS, IsoProjection.TILE_PIXELS, false);
        }

        void upload(IsoTileImage tile) {
            int size = IsoProjection.TILE_PIXELS;
            int[] pixels = tile.pixels();
            for (int y = 0; y < size; y++) {
                int row = y * size;
                for (int x = 0; x < size; x++) {
                    this.image.setPixelABGR(x, y, pixels[row + x]);
                }
            }
            if (this.resources == null) {
                this.resources = TextureResources.from2dImage(
                        () -> "aleeve_atlas iso tile",
                        this.image,
                        RenderSystem.getSamplerCache().getSampler(
                                com.mojang.renderpearl.api.textures.AddressMode.CLAMP_TO_EDGE,
                                com.mojang.renderpearl.api.textures.AddressMode.CLAMP_TO_EDGE,
                                FilterMode.LINEAR, FilterMode.NEAREST, false));
            } else {
                this.image.writeToGpuTexture(
                        RenderSystem.getDevice().createCommandEncoder(),
                        this.resources.texture());
            }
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
            this.registered = false;
            if (this.resources != null) {
                this.resources.close();
                this.resources = null;
            }
            this.image.close();
        }
    }

    private String activeDimensionKey = "";
    private long generation;
    private final Map<Long, IsoTileImage> tiles = new LinkedHashMap<>(64, 0.75F, true);
    private final Map<Long, GpuTile> gpuTiles = new LinkedHashMap<>(32, 0.75F, true);
    private final Set<Long> inFlight = new HashSet<>();
    private final Set<Long> stale = new HashSet<>();
    private final ConcurrentLinkedQueue<CompletedBake> completed = new ConcurrentLinkedQueue<>();
    private static final AtomicInteger TEXTURE_SEQ = new AtomicInteger();
    private final IsoMinimapTexture minimapTexture = new IsoMinimapTexture(IsoMinimapTexture.defaultId());

    public String activeDimensionKey() {
        return this.activeDimensionKey;
    }

    public IsoMinimapTexture minimapTexture() {
        return this.minimapTexture;
    }

    public void ensureMinimapRegistered() {
        if (!this.minimapTexture.ready()) {
            this.minimapTexture.register();
        }
    }

    public void onResourceReload() {
        this.minimapTexture.register();
        for (GpuTile gpu : this.gpuTiles.values()) {
            gpu.reregister();
        }
    }

    public void switchDimension(String dimensionKey) {
        if (this.activeDimensionKey.equals(dimensionKey)) {
            return;
        }
        this.activeDimensionKey = dimensionKey;
        this.generation++;
        this.tiles.clear();
        this.closeGpuTiles();
        this.inFlight.clear();
        this.stale.clear();
        this.completed.clear();
        this.minimapTexture.clear();
    }

    /// 将区块 `(chunkX, chunkZ)` 对应的所有 2.5D 瓦片（含阴影影响邻域）标脏以重新烘焙。
    public void invalidateChunk(int chunkX, int chunkZ, int minY, int maxY) {
        int minX = chunkX * 16;
        int maxX = minX + 15 + 40; // 阴影向东投射余量
        int minZ = chunkZ * 16 - 24; // 阴影向北投射余量
        int maxZ = chunkZ * 16 + 15;
        int minTU = IsoProjection.tileU(minX);
        int maxTU = IsoProjection.tileU(maxX);
        int minTV = IsoProjection.tileV(IsoProjection.v(maxY, minZ));
        int maxTV = IsoProjection.tileV(IsoProjection.v(minY, maxZ));
        for (int tv = minTV; tv <= maxTV; tv++) {
            for (int tu = minTU; tu <= maxTU; tu++) {
                long key = IsoProjection.packTile(tu, tv);
                if (this.tiles.containsKey(key) || this.inFlight.contains(key)) {
                    this.stale.add(key);
                }
            }
        }
    }

    /// 吸收后台已完成的烘焙结果；返回是否有新瓦片完成。
    public boolean drainCompleted() {
        boolean any = false;
        CompletedBake done;
        while ((done = this.completed.poll()) != null) {
            if (done.generation != this.generation || !done.dimKey.equals(this.activeDimensionKey)) {
                continue;
            }
            this.inFlight.remove(done.tileKey);
            this.tiles.put(done.tileKey, done.image);
            this.evictCpuTiles();
            GpuTile gpu = this.gpuTiles.get(done.tileKey);
            if (gpu != null) {
                if (done.image.isEmpty()) {
                    gpu.close();
                    this.gpuTiles.remove(done.tileKey);
                } else {
                    gpu.upload(done.image);
                }
            }
            any = true;
        }
        if (any) {
            this.minimapTexture.markDirty();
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
        IsoTileBaker.ChunkLookup lookup = IsoTileBaker.lookup(isoCache, flatCache, level);
        IsoBlockLooks looks = IsoBlockLooks.get();

        for (int tv = minTV; tv <= maxTV; tv++) {
            for (int tu = minTU; tu <= maxTU; tu++) {
                if (this.inFlight.size() >= MAX_IN_FLIGHT) {
                    return;
                }
                long key = IsoProjection.packTile(tu, tv);
                boolean needsBake = !this.tiles.containsKey(key) || this.stale.contains(key);
                if (!needsBake || this.inFlight.contains(key)) {
                    continue;
                }
                this.stale.remove(key);
                this.inFlight.add(key);
                final int ftu = tu;
                final int ftv = tv;
                final long gen = this.generation;
                final String dimKey = this.activeDimensionKey;
                BAKER_POOL.execute(() -> {
                    try {
                        IsoTileImage image = IsoTileBaker.bake(ftu, ftv, lookup, looks);
                        this.completed.add(new CompletedBake(dimKey, key, gen, image));
                    } catch (Exception e) {
                        LOGGER.warn("Failed to bake 2.5D tile {},{}", ftu, ftv, e);
                        this.completed.add(new CompletedBake(dimKey, key, gen,
                                new IsoTileImage(ftu, ftv, new int[0], new short[0], new int[0], true)));
                    }
                });
            }
        }
    }

    public @Nullable IsoTileImage tile(long key) {
        return this.tiles.get(key);
    }

    /// 获取已上传到 GPU 的瓦片纹理 ID（用于世界地图直接绘制）；若瓦片未就绪或为空则返回 `null`。
    public @Nullable Identifier gpuTexture(int tileU, int tileV) {
        long key = IsoProjection.packTile(tileU, tileV);
        IsoTileImage cpu = this.tiles.get(key);
        if (cpu == null || cpu.isEmpty()) {
            return null;
        }
        GpuTile gpu = this.gpuTiles.get(key);
        if (gpu == null) {
            gpu = new GpuTile(AleeveAtlas.id("iso_tile_" + TEXTURE_SEQ.incrementAndGet()));
            gpu.upload(cpu);
            this.gpuTiles.put(key, gpu);
            this.evictGpuTiles();
        }
        return gpu.textureId;
    }

    /// 根据 2.5D 地图坐标 `(u, v)` 反查命中表面的真实世界方块坐标 `(x, y, z)`。
    public @Nullable SurfaceHit pickSurface(double u, double v) {
        int tu = IsoProjection.tileU(u);
        int tv = IsoProjection.tileV(v);
        IsoTileImage tile = this.tiles.get(IsoProjection.packTile(tu, tv));
        if (tile == null || tile.isEmpty()) {
            return null;
        }
        int localU = (int) Math.floor(u) - tu * IsoProjection.TILE_UNITS;
        int localV = (int) Math.floor(v) - tv * IsoProjection.TILE_UNITS;
        short sy = tile.surfaceYAt(localU, localV);
        if (sy == IsoTileImage.NO_SURFACE) {
            return null;
        }
        return new SurfaceHit((int) Math.floor(u), sy, tile.surfaceZAt(localU, localV));
    }

    /// 查询世界 `(worldX, worldZ)` 处的地表高度（用于贴地覆层与无 Y 坐标的标记投影）。
    public static double surfaceYAt(int worldX, int worldZ, @Nullable MapDimensionCache flatCache, double fallbackY) {
        if (flatCache == null) {
            return fallbackY;
        }
        var opt = flatCache.get(worldX >> 4, worldZ >> 4);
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
        this.drainCompleted();
        double half = IsoMinimapTexture.UNITS / 2.0 + 16.0;
        this.requestArea(centerU - half, centerV - half, centerU + half, centerV + half,
                isoCache, flatCache, level);
        this.minimapTexture.update(centerU, centerV, this::tile);
    }

    public void clearAll() {
        this.generation++;
        this.activeDimensionKey = "";
        this.tiles.clear();
        this.closeGpuTiles();
        this.inFlight.clear();
        this.stale.clear();
        this.completed.clear();
        this.minimapTexture.clear();
    }

    public void close() {
        this.clearAll();
        this.minimapTexture.close();
    }

    private void evictCpuTiles() {
        if (this.tiles.size() <= MAX_CPU_TILES) {
            return;
        }
        Iterator<Map.Entry<Long, IsoTileImage>> it = this.tiles.entrySet().iterator();
        while (this.tiles.size() > MAX_CPU_TILES && it.hasNext()) {
            long key = it.next().getKey();
            it.remove();
            GpuTile gpu = this.gpuTiles.remove(key);
            if (gpu != null) {
                gpu.close();
            }
        }
    }

    private void evictGpuTiles() {
        if (this.gpuTiles.size() <= MAX_GPU_TILES) {
            return;
        }
        Iterator<Map.Entry<Long, GpuTile>> it = this.gpuTiles.entrySet().iterator();
        while (this.gpuTiles.size() > MAX_GPU_TILES && it.hasNext()) {
            it.next().getValue().close();
            it.remove();
        }
    }

    private void closeGpuTiles() {
        for (GpuTile gpu : this.gpuTiles.values()) {
            gpu.close();
        }
        this.gpuTiles.clear();
    }
}
