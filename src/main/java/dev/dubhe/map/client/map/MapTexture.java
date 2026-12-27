package dev.dubhe.map.client.map;

import com.mojang.blaze3d.platform.NativeImage;
import com.mojang.blaze3d.systems.RenderSystem;
import com.mojang.renderpearl.api.textures.FilterMode;
import dev.dubhe.map.cartography.ImportedMapStore;
import dev.dubhe.map.cartography.MapSnapshot;
import dev.dubhe.map.config.MapColorScheme;
import dev.dubhe.map.map.ChunkColorizer;
import dev.dubhe.map.map.ChunkMapData;
import dev.dubhe.map.map.MapPalette;
import it.unimi.dsi.fastutil.longs.Long2LongOpenHashMap;
import it.unimi.dsi.fastutil.longs.Long2ObjectOpenHashMap;
import it.unimi.dsi.fastutil.longs.LongOpenHashSet;
import net.minecraft.client.Minecraft;
import net.minecraft.client.renderer.texture.ExternalTextureProvider;
import net.minecraft.client.renderer.texture.TextureResources;
import net.minecraft.resources.Identifier;
import net.minecraft.world.level.ChunkPos;
import net.minecraft.world.level.material.MapColor;
import org.jspecify.annotations.Nullable;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.util.List;

/// 小地图像素纹理。
///
/// 纹理覆盖比可见范围更大的世界区域，供方形旋转与视野缩放裁剪。
/// 玩家所在方块始终位于纹理中心，HUD 按当前可见范围从中心读取纹理。
public final class MapTexture {
    private static final Logger LOGGER = LoggerFactory.getLogger("aleeve_atlas/maptexture");
    /// 纹理覆盖的区块数（每边）。
    public static final int SLOTS = 13;
    /// 纹理边长（像素），等于覆盖的方块数。
    public static final int PIXELS = SLOTS * ChunkMapData.SIZE;

    private static final int CAVE_BACKGROUND = 0x80000000;

    private final Identifier textureId;
    /// 是否存在待上传的像素改动。
    private boolean dirty;
    private int minDirtyX = PIXELS;
    private int minDirtyY = PIXELS;
    private int maxDirtyX;
    private int maxDirtyY;
    private NativeImage uploadScratch;

    private @Nullable TextureResources resources;
    private final NativeImage image;
    /// 以区块坐标索引的已采样数据。
    private final Long2ObjectOpenHashMap<ChunkMapData> source = new Long2ObjectOpenHashMap<>();
    private final ChunkColorizer colorizer = new ChunkColorizer();
    private final Long2LongOpenHashMap versions = new Long2LongOpenHashMap();
    private final LongOpenHashSet pending = new LongOpenHashSet();
    // 只缓存覆盖窗口附近的着色结果。移动时复用已绘制区块，不重复计算地形光照。
    private final Long2ObjectOpenHashMap<int[]> tiles = new Long2ObjectOpenHashMap<>();
    /// 纹理左上角对应的世界像素坐标。
    private int originPixelX;
    private int originPixelZ;
    private boolean initialized;
    private boolean centered;
    private MapColorScheme colorScheme = MapColorScheme.TERRAIN;
    private boolean caveMode;
    private ImportedMapStore importedStore;
    private long importedRevision = -1;
    private List<MapSnapshot> importedMaps = List.of();

    public void setImportedStore(ImportedMapStore store) {
        if (store == this.importedStore && (store == null || store.revision() == this.importedRevision)) return;
        this.importedStore = store;
        this.importedRevision = store == null ? -1 : store.revision();
        if (this.centered) this.redrawAll();
    }

    public MapTexture(Identifier textureId) {
        this.textureId = textureId;
        this.image = new NativeImage(PIXELS, PIXELS, false);
    }

    /// 注册纹理到纹理管理器；须在客户端资源管理器可用后调用。
    public void register() {
        if (this.resources == null) {
            this.resources = TextureResources.from2dImage(
                    () -> "aleeve_atlas minimap",
                    this.image,
                    RenderSystem.getSamplerCache().getClampToEdge(FilterMode.NEAREST));
        } else {
            this.image.writeToGpuTexture(
                    RenderSystem.getDevice().createCommandEncoder(),
                    this.resources.texture());
        }
        Minecraft.getInstance().getTextureManager()
                .registerProvider(this.textureId, new ExternalTextureProvider(this.resources));
        this.initialized = true;
    }

    public Identifier textureId() {
        return this.textureId;
    }

    public int originPixelX() {
        return this.originPixelX;
    }

    public int originPixelZ() {
        return this.originPixelZ;
    }

    public boolean ready() {
        return this.initialized;
    }

    public void setCaveMode(boolean caveMode) {
        if (this.caveMode != caveMode) {
            this.caveMode = caveMode;
            this.clearAll();
        }
    }

    public double uvStartX(double worldX, int uvSize) {
        return worldX - this.originPixelX - uvSize / 2.0;
    }

    public double uvStartZ(double worldZ, int uvSize) {
        return worldZ - this.originPixelZ - uvSize / 2.0;
    }

    public void recolor() {
        this.tiles.clear();
        this.redrawAll();
    }

    /// 配色变更后立即按现有色板重绘，无需重新采样。
    public void setColorScheme(MapColorScheme scheme) {
        if (this.colorScheme == scheme) {
            return;
        }
        this.colorScheme = scheme;
        this.recolor();
    }

    /// 放入一个区块数据；仅当数据版本变化时重绘该区块，上传延后到 `flushDirty`。
    ///
    /// 每 tick 都会把视野内已缓存区块重新放入，若不做版本比对会持续重绘未变更的区块，
    /// 违反「仅在区块加载或方块变更时重渲染」。
    public void putChunk(ChunkMapData data) {
        long key = ChunkPos.pack(data.chunkX(), data.chunkZ());
        if (this.source.put(key, data) != null && this.versions.get(key) == data.version()) return;
        this.versions.put(key, data.version());
        int radius = this.colorScheme == MapColorScheme.TERRAIN ? 1 : 0;
        for (int z = data.chunkZ() - radius; z <= data.chunkZ() + radius; z++) {
            for (int x = data.chunkX() - radius; x <= data.chunkX() + radius; x++) {
                long affected = ChunkPos.pack(x, z);
                this.tiles.remove(affected);
                if (this.source.containsKey(affected)) this.pending.add(affected);
            }
        }
    }

    private void redrawDirty(ChunkMapData data) {
        this.drawChunk(data);
        int x = data.chunkX() * ChunkMapData.SIZE - this.originPixelX;
        int y = data.chunkZ() * ChunkMapData.SIZE - this.originPixelZ;
        if (x >= PIXELS || y >= PIXELS || x + ChunkMapData.SIZE <= 0 || y + ChunkMapData.SIZE <= 0) return;
        this.minDirtyX = Math.min(this.minDirtyX, Math.max(0, x));
        this.minDirtyY = Math.min(this.minDirtyY, Math.max(0, y));
        this.maxDirtyX = Math.max(this.maxDirtyX, Math.min(PIXELS, x + ChunkMapData.SIZE));
        this.maxDirtyY = Math.max(this.maxDirtyY, Math.min(PIXELS, y + ChunkMapData.SIZE));
        this.dirty = true;
    }

    /// 若有脏区块则上传一次纹理（每 tick 末尾调用）。
    public void flushDirty() {
        if (!this.initialized || !this.centered || this.resources == null) return;
        for (var it = this.pending.iterator(); it.hasNext();) {
            ChunkMapData chunk = this.source.get(it.nextLong());
            if (chunk != null) this.redrawDirty(chunk);
        }
        this.pending.clear();
        if (!this.dirty) return;
        int w = this.maxDirtyX - this.minDirtyX;
        int h = this.maxDirtyY - this.minDirtyY;
        if (w * h >= PIXELS * PIXELS / 2) {
            this.upload();
        } else {
            if (this.uploadScratch == null) this.uploadScratch = new NativeImage(PIXELS, PIXELS, false);
            var src = this.image.getPixelBytes();
            var dst = this.uploadScratch.getPixelBytes();
            for (int row = 0; row < h; row++) {
                dst.put(row * w * 4, src, ((row + this.minDirtyY) * PIXELS + this.minDirtyX) * 4, w * 4);
            }
            RenderSystem.getDevice().createCommandEncoder().writeToTexture(this.resources.texture(),
                    dst.limit(w * h * 4), 0, 0, this.minDirtyX, this.minDirtyY, w, h);
        }
        this.resetDirty();
    }

    private void resetDirty() {
        this.dirty = false;
        this.minDirtyX = this.minDirtyY = PIXELS;
        this.maxDirtyX = this.maxDirtyY = 0;
    }

    /// 重绘阈值（像素）：中心偏移小于该值时不重绘。
    ///
    /// 每帧重绘整张纹理需要数万次像素写入与一次完整 GPU 上传，代价过高；
    /// 纹理尺寸（208px）为可见范围留出了旋转与平移余量，取 8 像素可在不露边的前提下将全量重绘频率降低 8 倍。
    private static final int RECENTER_THRESHOLD_PIXELS = 8;

    /// 以玩家世界像素坐标为中心平移纹理；仅在偏移超过阈值时重绘。
    public void centerOn(double worldX, double worldZ) {
        int targetOriginX = (int) Math.floor(worldX) - PIXELS / 2;
        int targetOriginZ = (int) Math.floor(worldZ) - PIXELS / 2;
        if (!this.centered) {
            this.originPixelX = targetOriginX;
            this.originPixelZ = targetOriginZ;
            this.centered = true;
            this.redrawAll();
            return;
        }
        int driftX = Math.abs(targetOriginX - this.originPixelX);
        int driftZ = Math.abs(targetOriginZ - this.originPixelZ);
        if (driftX < RECENTER_THRESHOLD_PIXELS && driftZ < RECENTER_THRESHOLD_PIXELS) {
            return;
        }
        this.originPixelX = targetOriginX;
        this.originPixelZ = targetOriginZ;
        this.evictOutsideCoverage();
        this.redrawAll();
    }

    /// 覆盖窗口外额外保留的区块数，给新区域采样留出时间，避免移动时地图突然空白。
    private static final int EVICTION_MARGIN_CHUNKS = 4;

    /// 丢弃已远离纹理覆盖窗口及保留边距的区块数据。
    ///
    /// `source` 若只增不减，长距离跑图后每次重绘都要遍历全部历史区块，
    /// 内存与单帧耗时随游玩时长线性增长。
    private void evictOutsideCoverage() {
        int originChunkX = Math.floorDiv(this.originPixelX, ChunkMapData.SIZE);
        int originChunkZ = Math.floorDiv(this.originPixelZ, ChunkMapData.SIZE);
        this.source.keySet().removeIf((long key) -> {
            int chunkX = ChunkPos.getX(key);
            int chunkZ = ChunkPos.getZ(key);
            return chunkX < originChunkX - EVICTION_MARGIN_CHUNKS
                    || chunkX >= originChunkX + SLOTS + EVICTION_MARGIN_CHUNKS
                    || chunkZ < originChunkZ - EVICTION_MARGIN_CHUNKS
                    || chunkZ >= originChunkZ + SLOTS + EVICTION_MARGIN_CHUNKS;
        });
        this.tiles.keySet().retainAll(this.source.keySet());
        this.versions.keySet().retainAll(this.source.keySet());
    }

    /// 清空全部内容（切换服务器或维度时调用）。
    public void clearAll() {
        this.source.clear();
        this.versions.clear();
        this.pending.clear();
        this.tiles.clear();
        this.centered = false;
        this.fill(this.caveMode ? CAVE_BACKGROUND : MapPalette.TRANSPARENT);
        this.upload();
    }

    private void redrawAll() {
        this.fill(this.caveMode ? CAVE_BACKGROUND : MapPalette.TRANSPARENT);
        this.importedMaps = this.caveMode || this.importedStore == null ? List.of()
                : this.importedStore.intersecting(this.originPixelX, this.originPixelZ,
                        this.originPixelX + PIXELS - 1, this.originPixelZ + PIXELS - 1);
        if (!this.importedMaps.isEmpty()) {
            for (int z = 0; z < PIXELS; z++) for (int x = 0; x < PIXELS; x++) {
                this.setPixel(x, z, this.importedColor(x, z));
            }
        }
        this.pending.clear();
        for (ChunkMapData data : this.source.values()) this.drawChunk(data);
        this.upload();
    }

    /// 把一个区块的 16×16 像素写入纹理中对应的位置（可能部分或全部在纹理外）。
    private void drawChunk(ChunkMapData data) {
        int chunkPixelX = data.chunkX() * ChunkMapData.SIZE;
        int chunkPixelZ = data.chunkZ() * ChunkMapData.SIZE;
        int baseX = chunkPixelX - this.originPixelX;
        int baseZ = chunkPixelZ - this.originPixelZ;
        if (baseX + ChunkMapData.SIZE <= 0 || baseX >= PIXELS
                || baseZ + ChunkMapData.SIZE <= 0 || baseZ >= PIXELS) {
            return;
        }
        long key = ChunkPos.pack(data.chunkX(), data.chunkZ());
        int[] colors = this.tiles.get(key);
        if (colors == null) {
            colors = this.colorizer.render(data, this.colorScheme, Minecraft.getInstance().level,
                    (x, z) -> this.source.get(ChunkPos.pack(x, z)), 1).clone();
            this.tiles.put(key, colors);
        }
        for (int localZ = 0; localZ < ChunkMapData.SIZE; localZ++) {
            int y = baseZ + localZ;
            if (y < 0 || y >= PIXELS) {
                continue;
            }
            for (int localX = 0; localX < ChunkMapData.SIZE; localX++) {
                int x = baseX + localX;
                if (x < 0 || x >= PIXELS) {
                    continue;
                }
                int color = colors[localZ * ChunkMapData.SIZE + localX];
                if (color == 0 && !this.importedMaps.isEmpty()) color = this.importedColor(x, y);
                this.setPixel(x, y, this.caveMode && color == MapPalette.TRANSPARENT
                        ? CAVE_BACKGROUND : color);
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
        return MapColor.getColorFromPackedId(ImportedMapStore.pixelAt(this.importedMaps,
                this.originPixelX + x, this.originPixelZ + z));
    }

    /// 写入原生纹理坐标，X 向右、Y 向下，与原版地图纹理一致。
    private void setPixel(int x, int y, int argb) {
        if (x < 0 || x >= PIXELS || y < 0 || y >= PIXELS) {
            return;
        }
        this.image.setPixel(x, y, argb);
    }

    private void upload() {
        this.resetDirty();
        if (this.initialized && this.resources != null) {
            this.image.writeToGpuTexture(
                    RenderSystem.getDevice().createCommandEncoder(),
                    this.resources.texture());
        }
    }

    /// 释放纹理：从纹理管理器注销并关闭，避免注册表残留已关闭对象。
    public void close() {
        if (this.uploadScratch != null) this.uploadScratch.close();
        this.uploadScratch = null;
        try {
            if (this.initialized) {
                Minecraft.getInstance().getTextureManager().release(this.textureId);
            }
        } catch (Exception e) {
            LOGGER.warn("Failed to release minimap texture", e);
        } finally {
            this.initialized = false;
            if (this.resources != null) {
                this.resources.close();
                this.resources = null;
            }
        }
    }
}
