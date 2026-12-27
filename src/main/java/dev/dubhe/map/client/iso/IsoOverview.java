package dev.dubhe.map.client.iso;

import com.mojang.blaze3d.platform.NativeImage;
import com.mojang.blaze3d.systems.RenderSystem;
import com.mojang.renderpearl.api.GpuFormat;
import com.mojang.renderpearl.api.textures.FilterMode;
import com.mojang.renderpearl.api.textures.GpuTexture;
import dev.dubhe.map.AleeveAtlas;
import dev.dubhe.map.client.map.AtlasRenderPipelines;
import dev.dubhe.map.iso.IsoDimensionCache;
import dev.dubhe.map.iso.IsoOverviewImage;
import dev.dubhe.map.iso.IsoProjection;
import dev.dubhe.map.iso.IsoPyramid;
import dev.dubhe.map.iso.IsoTileBaker;
import dev.dubhe.map.iso.IsoTileImage;
import dev.dubhe.map.map.MapDimensionCache;
import it.unimi.dsi.fastutil.longs.Long2ObjectLinkedOpenHashMap;
import it.unimi.dsi.fastutil.longs.LongLinkedOpenHashSet;
import it.unimi.dsi.fastutil.longs.LongOpenHashSet;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.GuiGraphicsExtractor;
import net.minecraft.client.renderer.texture.ExternalTextureProvider;
import net.minecraft.client.renderer.texture.TextureResources;
import net.minecraft.resources.Identifier;
import net.minecraft.world.level.Level;
import org.joml.Vector4f;
import org.jspecify.annotations.Nullable;
import org.slf4j.LoggerFactory;

import java.io.IOException;
import java.nio.ByteOrder;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionException;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.atomic.AtomicInteger;

/// 同一视口只有一个缩放权重。每页覆盖 4×4 个瓦片，所有层共享世界原点，逐块更新。
public final class IsoOverview implements AutoCloseable {
    private static final ExecutorService WORKER = Executors.newSingleThreadExecutor(
            Thread.ofPlatform().daemon().name("atlas-iso-index").factory());
    private static final AtomicInteger IDS = new AtomicInteger();
    private static final int PAGE_UNITS = 4 * IsoPyramid.SIDE;
    private static final int MAX_BYTES = 224 * 1024 * 1024;
    private static final long COPY_BUDGET_NS = 800_000L;
    private static final float FADE_NS = 160_000_000F;
    private static final int USAGE = GpuTexture.USAGE_COPY_DST | GpuTexture.USAGE_COPY_SRC
            | GpuTexture.USAGE_TEXTURE_BINDING;
    private final IsoTileManager owner;
    private final Long2ObjectLinkedOpenHashMap<Page> pages = new Long2ObjectLinkedOpenHashMap<>();
    private final LongOpenHashSet dirty = new LongOpenHashSet();
    private final IsoPyramid fallback = new IsoPyramid();
    private @Nullable NativeImage buffer;
    private @Nullable GpuTexture scratch;
    private int bytes;
    private volatile long generation;
    private @Nullable CompletableFuture<Index> pending;
    private @Nullable View requested;
    private @Nullable Index index;
    private long lastDraw;
    private float detail = 1;
    private final LongLinkedOpenHashSet work = new LongLinkedOpenHashSet();
    private @Nullable View visible;
    private int base;
    private boolean scan;
    private final LongOpenHashSet duringRead = new LongOpenHashSet();
    private double displayLod = -1;
    private double budgetLod;
    private @Nullable View lastDetail;

    IsoOverview(IsoTileManager owner) {
        this.owner = owner;
    }

    record View(int minU, int minV, int maxU, int maxV) {
        static View of(double x, double y, double sx, double sy) {
            return new View(IsoProjection.tileU(x - sx / 2), IsoProjection.tileV(y - sy / 2),
                    IsoProjection.tileU(x + sx / 2), IsoProjection.tileV(y + sy / 2));
        }

        View expand() {
            int u = Math.max(4, (this.maxU - this.minU) / 6);
            int v = Math.max(4, (this.maxV - this.minV) / 6);
            return new View(this.minU - u, this.minV - v, this.maxU + u, this.maxV + v);
        }

        boolean contains(int u, int v) {
            return u >= this.minU && u <= this.maxU && v >= this.minV && v <= this.maxV;
        }

        boolean covers(View other) {
            return this.contains(other.minU, other.minV) && this.contains(other.maxU, other.maxV);
        }
    }

    private static final class Index {
        final View view;
        final LongOpenHashSet occupied;
        final LongOpenHashSet pageKeys = new LongOpenHashSet();

        Index(View view, LongOpenHashSet occupied) {
            this.view = view;
            this.occupied = occupied;
            for (var it = occupied.iterator(); it.hasNext();) {
                long key = it.nextLong();
                this.pageKeys.add(pageKey(IsoProjection.unpackTileU(key), IsoProjection.unpackTileV(key)));
            }
        }

        boolean add(long key) {
            int u = IsoProjection.unpackTileU(key), v = IsoProjection.unpackTileV(key);
            if (!this.view.contains(u, v) || !this.occupied.add(key)) return false;
            this.pageKeys.add(pageKey(u, v));
            return true;
        }
    }

    static long pageKey(int u, int v) {
        return IsoProjection.packTile(u >> 2, v >> 2);
    }

    static int slot(int u, int v) {
        return (v & 3) * 4 + (u & 3);
    }

    private static final class Page implements AutoCloseable {
        final Identifier id = AleeveAtlas.id("iso_page_" + IDS.incrementAndGet());
        final TextureResources texture;
        final int base;
        final int side;
        final int bytes;
        final int u;
        final int v;
        final short[][] heights = new short[16][];
        final int[][] worldZ = new int[16][];
        int mask;
        // 扩容时，旧页面只有较粗的公共层。细层填满之前整屏保持相同的最低可用精度。
        final byte[] available = new byte[16];

        Page(long key, int base) {
            this.u = IsoProjection.unpackTileU(key) * PAGE_UNITS;
            this.v = IsoProjection.unpackTileV(key) * PAGE_UNITS;
            this.base = base;
            this.side = PAGE_UNITS >> base;
            this.bytes = this.side * this.side * 18;
            var device = RenderSystem.getDevice();
            var tex = device.createTexture("aleeve_atlas terrain pyramid", USAGE | GpuTexture.USAGE_RENDER_ATTACHMENT,
                    GpuFormat.RGBA8_UNORM, this.side * 3 / 2, this.side * 3, 1, 1);
            device.createCommandEncoder().clearColorTexture(tex, new Vector4f(0.0F));
            this.texture = new TextureResources(tex, device.createTextureView(tex),
                    RenderSystem.getSamplerCache().getClampToEdge(FilterMode.NEAREST));
            this.register();
        }

        void register() {
            Minecraft.getInstance().getTextureManager().registerProvider(this.id, new ExternalTextureProvider(this.texture));
        }

        void copy(int slot, GpuTexture source, @Nullable IsoTileImage image) {
            var commands = RenderSystem.getDevice().createCommandEncoder();
            for (int level = this.base; level <= IsoPyramid.MAX_LEVEL; level++) {
                int size = 64 >> level;
                int dx = (slot & 3) * size + (level == this.base ? 0 : this.side);
                int dy = (slot >> 2) * size + (level == this.base ? 0 : this.side - 8 * size);
                for (int plane = 0; plane < 3; plane++) {
                    commands.copyTextureToTexture(source, this.texture.texture(), 0, dx, dy + plane * this.side,
                            IsoPyramid.offsetX(level), IsoPyramid.offsetY(level) + plane * 64, size, size);
                }
            }
            this.available[slot] = (byte) this.base;
            if (image == null) {
                this.mask &= ~(1 << slot);
                this.heights[slot] = null;
                this.worldZ[slot] = null;
                return;
            }
            this.mask |= 1 << slot;
            int n = 64 >> this.base;
            if (this.heights[slot] == null || this.heights[slot].length != n * n) {
                this.heights[slot] = new short[n * n];
                this.worldZ[slot] = new int[n * n];
            }
            int offset = (1 << this.base) / 2;
            for (int i = 0; i < n * n; i++) {
                int x = ((i % n) << this.base) + offset;
                int z = ((i / n) << this.base) + offset;
                this.heights[slot][i] = image.surfaceYAt(x, z);
                this.worldZ[slot][i] = image.surfaceZAt(x, z);
            }
        }

        void draw(GuiGraphicsExtractor graphics, double x, double y, int width, int height, float zoom, int sky, int lod) {
            graphics.pose().pushMatrix();
            graphics.pose().translate((float) (width * 0.5 + (this.u - x) * zoom),
                    (float) (height * 0.5 + (this.v - y) * zoom));
            graphics.pose().scale(zoom, zoom);
            graphics.blit(AtlasRenderPipelines.ISO_TERRAIN_GUI, this.id, 0, 0,
                    0, 0, PAGE_UNITS, PAGE_UNITS, PAGE_UNITS, PAGE_UNITS, 0xFF000000 | (lod << 16) | sky);
            graphics.pose().popMatrix();
        }

        public void close() {
            Minecraft.getInstance().getTextureManager().release(this.id);
            this.texture.close();
        }
    }

    static float smooth(double value) {
        double t = Math.clamp(value, 0.0, 1.0);
        return (float) (t * t * (3 - 2 * t));
    }

    /// 用帧缓冲的真实像素密度控制细节。GUI 倍率、玩家位置和瓦片对齐都不参与分级。
    public static double pixelDensity(double zoom, double scaleX, double scaleY) {
        return zoom * Math.max(scaleX, scaleY);
    }

    public static int densityCode(double pixels) {
        return Math.clamp(Math.round(pixels * 32), 1, 128);
    }

    public static float detailFor(double pixels, double spanX, double spanY, int limit) {
        // 在 4K、每格 2.5 像素时完全保留近景。超大视口使用连续预算保护，避免 LRU 循环淘汰。
        double upperBound = (spanX / 64 + 2) * (spanY / 64 + 2);
        return Math.min(smooth((pixels - 1.8) / 0.65), smooth((limit - 32 - upperBound) / (limit * 0.12)));
    }

    // 红通道 1..128 编码近景像素密度，129..254 编码概览的连续 mip 级别。
    static double mipLevel(double pixels) {
        return Math.clamp(-Math.log(pixels) / Math.log(2), -1.0, IsoPyramid.MAX_LEVEL);
    }

    static int lodCode(double lod) {
        return 129 + Math.clamp(Math.round((1 + lod) * 25), 0, 125);
    }

    void register() {
        for (var page : this.pages.values()) page.register();
    }

    void invalidate(double minU, double maxU, double minV, double maxV) {
        if (this.index == null && this.pending == null && this.pages.isEmpty()) return;
        // 只有区块本身可能新增探索覆盖。阴影影响范围仅使已有页标脏。
        for (int v = IsoProjection.tileV(minV); v <= IsoProjection.tileV(maxV); v++) {
            for (int u = IsoProjection.tileU(minU); u <= IsoProjection.tileU(maxU); u++) {
                if (this.pages.containsKey(pageKey(u, v)) || this.index != null
                        && this.index.occupied.contains(IsoProjection.packTile(u, v))) {
                    this.changed(IsoProjection.packTile(u, v));
                }
            }
        }
    }

    void explore(int chunkX, int chunkZ, int minY, int maxY) {
        if (this.requested == null && this.index == null) return;
        int u = chunkX >> 2;
        int first = IsoProjection.tileV(IsoProjection.v(maxY + 1, chunkZ * 16 - 1));
        int last = IsoProjection.tileV(IsoProjection.v(minY, chunkZ * 16 + 17));
        for (int v = first; v <= last; v++) {
            long key = IsoProjection.packTile(u, v);
            if (this.requested != null && this.requested.contains(u, v)) this.duringRead.add(key);
            if (this.index != null && this.index.add(key) && this.visible != null && this.visible.contains(u, v)) {
                this.work.add(key);
            }
        }
    }

    void changed(long key) {
        int u = IsoProjection.unpackTileU(key), v = IsoProjection.unpackTileV(key);
        if (this.pages.containsKey(pageKey(u, v))) this.dirty.add(key);
        if (this.index != null && this.index.view.contains(u, v) && this.visible != null
                && this.visible.contains(u, v) && (this.index.occupied.contains(key) || this.owner.hasTexture(key))) {
            this.work.add(key);
        }
    }

    private GpuTexture scratch() {
        if (this.scratch == null) {
            this.scratch = RenderSystem.getDevice().createTexture("aleeve_atlas tile pyramid", USAGE
                    | GpuTexture.USAGE_RENDER_ATTACHMENT, GpuFormat.RGBA8_UNORM,
                    IsoPyramid.WIDTH, IsoPyramid.HEIGHT, 1, 1);
        }
        return this.scratch;
    }

    void remove(long key) {
        this.dirty.remove(key);
        int u = IsoProjection.unpackTileU(key), v = IsoProjection.unpackTileV(key);
        var page = this.pages.get(pageKey(u, v));
        int slot = slot(u, v);
        if (page == null || (page.mask & (1 << slot)) == 0) return;
        RenderSystem.getDevice().createCommandEncoder().clearColorTexture(this.scratch(), new Vector4f(0.0F));
        page.copy(slot, this.scratch(), null);
    }

    private void prepare(View view, @Nullable IsoDimensionCache iso, MapDimensionCache flat, int minY, int maxY) {
        var shells = iso == null ? null : iso.snapshotForSync();
        var surface = flat.snapshotForSync();
        long gen = ++this.generation;
        this.duringRead.clear();
        this.requested = view;
        this.pending = CompletableFuture.supplyAsync(() -> {
            try {
                return new Index(view, IsoOverviewImage.occupied(view.minU, view.minV, view.maxU, view.maxV,
                        shells, surface, minY, maxY, () -> gen != this.generation));
            } catch (IOException e) {
                throw new CompletionException(e);
            }
        }, WORKER);
    }

    /// 内存上限只影响要保留哪些细层。缩小时按整屏一起选择，平移不改变采样比例。
    static int storageLevel(double sx, double sy, int occupiedPages) {
        double upper = Math.min(occupiedPages, (sx / PAGE_UNITS + 2) * (sy / PAGE_UNITS + 2));
        int level = 0;
        while (level < IsoPyramid.MAX_LEVEL && upper * (PAGE_UNITS >> level) * (PAGE_UNITS >> level) * 18
                > MAX_BYTES * 0.90) level++;
        return level;
    }

    // 缩远时必须先混到较粗的公共层，再释放高精度页。放大时反向操作，先补齐页面。
    static double approach(double from, double to, double step) {
        return Math.clamp(to, from - step, from + step);
    }

    private void evict(int needed) {
        while (this.bytes + needed > MAX_BYTES && !this.pages.isEmpty()) {
            long key = this.pages.firstLongKey();
            var page = this.pages.removeFirst();
            this.bytes -= page.bytes;
            page.close();
            for (int j = 0; j < 16; j++) {
                this.dirty.remove(IsoProjection.packTile(IsoProjection.unpackTileU(key) * 4 + (j & 3),
                        IsoProjection.unpackTileV(key) * 4 + (j >> 2)));
            }
            this.scan = true;
        }
    }

    /// 提升、收缩页面时复制共有层。缺少的细层在全部填充前仍使用旧层级。
    private Page resize(long key, @Nullable Page old) {
        if (old != null) {
            this.pages.remove(key);
            this.bytes -= old.bytes;
        }
        int side = PAGE_UNITS >> this.base;
        this.evict(side * side * 18);
        var page = new Page(key, this.base);
        if (old != null) {
            var commands = RenderSystem.getDevice().createCommandEncoder();
            for (int level = Math.max(old.base, page.base); level <= IsoPyramid.MAX_LEVEL; level++) {
                int w = PAGE_UNITS >> level;
                int fromY = level == old.base ? 0 : old.side - w * 2;
                int toY = level == page.base ? 0 : page.side - w * 2;
                for (int plane = 0; plane < 3; plane++) {
                    commands.copyTextureToTexture(old.texture.texture(), page.texture.texture(), 0,
                            level == page.base ? 0 : page.side, toY + plane * page.side,
                            level == old.base ? 0 : old.side, fromY + plane * old.side, w, w);
                }
            }
            page.mask = old.mask;
            for (int j = 0; j < 16; j++) {
                if ((old.mask & (1 << j)) == 0) continue;
                page.available[j] = (byte) Math.max(page.base, old.available[j]);
                if (page.available[j] > page.base) {
                    this.dirty.add(IsoProjection.packTile((page.u >> 6) + (j & 3), (page.v >> 6) + (j >> 2)));
                }
                page.heights[j] = old.heights[j];
                page.worldZ[j] = old.worldZ[j];
            }
            old.close();
        }
        this.pages.put(key, page);
        this.bytes += page.bytes;
        return page;
    }

    private boolean service(long key, IsoTileBaker.ChunkLookup lookup) {
        int u = IsoProjection.unpackTileU(key), v = IsoProjection.unpackTileV(key);
        long pageKey = pageKey(u, v);
        Page page = this.pages.get(pageKey);
        if (this.owner.empty(key)) {
            this.remove(key);
            return true;
        }
        if (page != null && page.base != this.base) page = this.resize(pageKey, page);
        int slot = slot(u, v);
        if (page != null && (page.mask & (1 << slot)) != 0 && !this.dirty.contains(key)) return true;
        IsoTileImage tile = this.owner.tile(key);
        if (tile == null || !this.owner.settled(key)) {
            this.owner.requestOverview(key, lookup);
            // 先从当前显示的纹理生成等价概览。细化任务完成后 changed 会再次更新。
            if (tile == null || page != null && (page.mask & (1 << slot)) != 0) return false;
        }
        if (page == null) page = this.resize(pageKey, null);
        var target = this.scratch();
        if (!this.owner.reduce(key, target)) {
            if (this.buffer == null) this.buffer = new NativeImage(IsoPyramid.WIDTH, IsoPyramid.HEIGHT, true);
            this.fallback.reduce(tile, this.buffer.getPixelBytes().order(ByteOrder.LITTLE_ENDIAN).asIntBuffer());
            this.buffer.writeToGpuTexture(RenderSystem.getDevice().createCommandEncoder(), target);
        }
        page.copy(slot, target, tile);
        this.dirty.remove(key);
        return true;
    }

    private void update(View view, int storage, IsoTileBaker.ChunkLookup lookup) {
        if (this.index == null) return;
        if (this.scan || !view.equals(this.visible) || storage != this.base) {
            this.work.clear();
            this.visible = view;
            this.scan = false;
            this.base = storage;
            // 避免索引快照落后于刚加入缓存的瓦片而导致跨档过渡一直等待。
            if (this.lastDetail != null) {
                for (int v = this.lastDetail.minV; v <= this.lastDetail.maxV; v++) {
                    for (int u = this.lastDetail.minU; u <= this.lastDetail.maxU; u++) {
                        long key = IsoProjection.packTile(u, v);
                        if (view.contains(u, v) && this.owner.hasTexture(key)) this.work.add(key);
                    }
                }
            }
            for (var it = this.index.occupied.iterator(); it.hasNext();) {
                long key = it.nextLong();
                int u = IsoProjection.unpackTileU(key), v = IsoProjection.unpackTileV(key);
                if (!view.contains(u, v)) continue;
                var page = this.pages.getAndMoveToLast(pageKey(u, v));
                if (page == null || page.base != storage || this.dirty.contains(key)
                        || (page.mask & (1 << slot(u, v))) == 0) this.work.add(key);
            }
        }
        long deadline = System.nanoTime() + COPY_BUDGET_NS;
        int attempts = Math.min(32, this.work.size());
        for (int i = 0; i < attempts; i++) {
            long key = this.work.removeFirstLong();
            if (!this.service(key, lookup)) this.work.add(key);
            if (System.nanoTime() >= deadline) break;
        }
    }

    public float draw(GuiGraphicsExtractor graphics, double x, double y, int width, int height,
            float zoom, float targetZoom, int sky, @Nullable IsoDimensionCache iso, MapDimensionCache flat,
            @Nullable Level level, double density, float desired) {
        long now = System.nanoTime();
        double sx = width / (double) zoom, sy = height / (double) zoom;
        double widest = Math.min(zoom, targetZoom);
        float step = Math.clamp((now - this.lastDraw) / FADE_NS, 0.0F, 0.15F);
        this.lastDraw = now;
        View view = View.of(x, y, sx, sy);
        if (desired > 0) this.lastDetail = view;
        if (density * widest / zoom >= 3.0 && desired == 1 && this.detail == 1) {
            this.displayLod = -1;
            return 1;
        }
        View target = View.of(x, y, width / widest, height / widest);
        if (this.requested != null && !this.requested.contains(IsoProjection.tileU(x), IsoProjection.tileV(y))) {
            this.generation++;
            this.pending = null;
            this.requested = null;
        }
        if (this.pending != null && this.pending.isDone()) {
            try {
                this.index = this.pending.join();
                for (var it = this.duringRead.iterator(); it.hasNext();) this.index.add(it.nextLong());
                this.duringRead.clear();
                this.scan = true;
            } catch (CompletionException ex) {
                LoggerFactory.getLogger("aleeve_atlas/isotiles").warn("Failed to index overview", ex.getCause());
            }
            this.pending = null;
            this.requested = null;
        }
        boolean covered = this.index != null && this.index.view.covers(view);
        var lookup = this.owner.lookup(iso, flat, level);
        if (this.pending == null && (this.index == null || !this.index.view.covers(target))) {
            this.prepare(target.expand(), iso, flat, lookup.minY(), lookup.maxY());
        }
        int storage = this.index == null ? 0 : storageLevel(sx, sy, this.index.pageKeys.size());
        this.budgetLod = approach(this.budgetLod, storage, step);
        int resident = Math.min(storage, (int) this.budgetLod);
        this.update(view, resident, lookup);
        // 新增的远处区域不阻止已有视口过渡。旧范围的每个已绘制瓦片必须先有对应的概览。
        if (desired < this.detail && covered && this.hasPreviousDetail()) {
            this.detail = Math.max(desired, this.detail - step);
        }
        if (desired > this.detail && this.owner.ready(view.minU, view.minV, view.maxU, view.maxV)) {
            this.detail = Math.min(desired, this.detail + step);
        }
        if (this.detail == 1) {
            this.displayLod = -1;
            return 1;
        }
        int floor = resident;
        for (var page : this.pages.values()) {
            if (page.u + PAGE_UNITS <= x - sx / 2 || page.u >= x + sx / 2
                    || page.v + PAGE_UNITS <= y - sy / 2 || page.v >= y + sy / 2) continue;
            int mask = page.mask;
            while (mask != 0) {
                int j = Integer.numberOfTrailingZeros(mask);
                if (view.contains((page.u >> 6) + (j & 3), (page.v >> 6) + (j >> 2))) {
                    floor = Math.max(floor, page.available[j]);
                }
                mask &= mask - 1;
            }
        }
        double targetLod = Math.max(floor == 0 ? -1.0 : floor, mipLevel(density));
        if (this.budgetLod > 0) targetLod = Math.max(targetLod, this.budgetLod);
        // 正常缩放跟随实际像素密度。刚恢复的高精度层需要渐入，不能逐页跳变。
        this.displayLod = Math.max(targetLod, this.displayLod - step);
        int lod = lodCode(this.displayLod);
        for (var page : this.pages.values()) {
            if (page.u + PAGE_UNITS <= x - sx / 2 || page.u >= x + sx / 2
                    || page.v + PAGE_UNITS <= y - sy / 2 || page.v >= y + sy / 2) continue;
            page.draw(graphics, x, y, width, height, zoom, sky, lod);
        }
        return this.detail;
    }

    private boolean hasPreviousDetail() {
        if (this.lastDetail == null || this.visible == null) return true;
        for (int v = this.lastDetail.minV; v <= this.lastDetail.maxV; v++) {
            for (int u = this.lastDetail.minU; u <= this.lastDetail.maxU; u++) {
                if (!this.visible.contains(u, v) || !this.owner.hasTexture(IsoProjection.packTile(u, v))) continue;
                var page = this.pages.get(pageKey(u, v));
                if (page == null || (page.mask & (1 << slot(u, v))) == 0) return false;
            }
        }
        return true;
    }

    IsoTileManager.@Nullable SurfaceHit pick(double u, double v) {
        if (this.detail >= 0.5F) return null;
        int tu = IsoProjection.tileU(u), tv = IsoProjection.tileV(v);
        Page page = this.pages.get(pageKey(tu, tv));
        int slot = slot(tu, tv);
        if (page == null || page.heights[slot] == null) return null;
        int n = (int) Math.sqrt(page.heights[slot].length);
        int i = (((int) Math.floor(v) & 63) * n / 64) * n + ((int) Math.floor(u) & 63) * n / 64;
        short h = page.heights[slot][i];
        if (h == IsoTileImage.NO_SURFACE) return null;
        return new IsoTileManager.SurfaceHit((int) Math.floor(u), h, page.worldZ[slot][i]);
    }

    @Override
    public void close() {
        this.generation++;
        this.pending = null;
        this.index = null;
        this.visible = null;
        this.requested = null;
        this.work.clear();
        this.dirty.clear();
        this.duringRead.clear();
        this.detail = 1;
        this.lastDetail = null;
        this.displayLod = -1;
        this.budgetLod = 0;
        this.bytes = 0;
        for (var page : this.pages.values()) page.close();
        this.pages.clear();
        if (this.buffer != null) this.buffer.close();
        if (this.scratch != null) this.scratch.close();
        this.buffer = null;
        this.scratch = null;
    }
}
