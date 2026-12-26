package dev.dubhe.map.client.iso;

import com.mojang.blaze3d.platform.NativeImage;
import com.mojang.blaze3d.systems.RenderSystem;
import com.mojang.renderpearl.api.textures.FilterMode;
import com.mojang.renderpearl.api.textures.GpuTexture;
import dev.dubhe.map.AleeveAtlas;
import dev.dubhe.map.iso.IsoProjection;
import dev.dubhe.map.iso.IsoTileImage;
import it.unimi.dsi.fastutil.longs.LongOpenHashSet;
import net.minecraft.client.Minecraft;
import net.minecraft.client.renderer.texture.ExternalTextureProvider;
import net.minecraft.client.renderer.texture.TextureResources;
import net.minecraft.resources.Identifier;
import org.jspecify.annotations.Nullable;
import org.lwjgl.system.MemoryUtil;

import java.nio.ByteOrder;
import java.nio.IntBuffer;
import java.util.function.LongFunction;

/// 2.5D 小地图合成纹理。
///
/// 在 GPU 上从世界地图共用的瓦片页增量复制到一张每层 160×640 的
/// 动态纹理中，直接复用现有的 {@code MinimapRenderState} 与 {@code minimap.fsh}，
/// 从而完整保留圆形/方形裁剪、原版/纯色/渐隐边框、按住 Z 放大和光照亮度联动。
public final class IsoMinimapTexture {
    // 最小缩放时可见 144 格，留出移动和帧插值余量，避免每走一格就重新拼接。
    public static final int UNITS = 160;
    public static final int PIXELS = UNITS * IsoProjection.PIXELS_PER_UNIT;
    private static final int RECENTER_THRESHOLD_UNITS = 6;
    private final LongOpenHashSet changed = new LongOpenHashSet();

    private final Identifier textureId;
    private final NativeImage image;
    private final IntBuffer buffer;
    private @Nullable TextureResources resources;
    private boolean initialized;
    private boolean centered;
    private int originU;
    private int originV;
    private boolean dirty;

    public IsoMinimapTexture(Identifier textureId) {
        this(textureId, IsoTileImage.BASE_PLANES);
    }

    IsoMinimapTexture(Identifier textureId, int planes) {
        this.textureId = textureId;
        this.image = new NativeImage(UNITS, PIXELS * planes, true);
        this.buffer = this.image.getPixelBytes().order(ByteOrder.LITTLE_ENDIAN).asIntBuffer();
    }

    public Identifier textureId() {
        return this.textureId;
    }

    int planes() {
        return this.image.getHeight() / PIXELS;
    }

    public boolean ready() {
        return this.initialized;
    }

    public int originU() {
        return this.originU;
    }

    public int originV() {
        return this.originV;
    }

    public double uvCenterX(double centerU) {
        return (centerU - this.originU) * IsoProjection.PIXELS_PER_UNIT;
    }

    public double uvCenterY(double centerV) {
        return (centerV - this.originV) * IsoProjection.PIXELS_PER_UNIT;
    }

    public void register() {
        if (this.resources == null) {
            this.resources = TextureResources.from2dImage(
                    () -> "aleeve_atlas minimap 2.5d",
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
        Minecraft.getInstance().getTextureManager()
                .registerProvider(this.textureId, new ExternalTextureProvider(this.resources));
        this.initialized = true;
        this.centered = false;
    }

    public void markDirty(IsoTileImage tile) {
        int baseU = tile.tileU() * IsoProjection.TILE_UNITS - this.originU;
        int baseV = tile.tileV() * IsoProjection.TILE_UNITS - this.originV;
        if (baseU < UNITS && baseU > -IsoProjection.TILE_UNITS
                && baseV < UNITS && baseV > -IsoProjection.TILE_UNITS) {
            this.changed.add(IsoProjection.packTile(tile.tileU(), tile.tileV()));
            this.dirty = true;
        }
    }

    public void clear() {
        this.centered = false;
        this.changed.clear();
        this.dirty = true;
        this.fillTransparent();
        if (this.initialized) {
            this.upload();
        }
    }

    /// 以 `(centerU, centerV)` 为中心更新合成纹理；仅当偏移超过阈值或瓦片更新时重绘。
    public void update(double centerU, double centerV, LongFunction<@Nullable GpuTexture> page) {
        int targetU = (int) Math.floor(centerU) - UNITS / 2;
        int targetV = (int) Math.floor(centerV) - UNITS / 2;
        boolean move = !this.centered || Math.abs(targetU - this.originU) >= RECENTER_THRESHOLD_UNITS
                || Math.abs(targetV - this.originV) >= RECENTER_THRESHOLD_UNITS;
        if ((!move && !this.dirty) || !this.initialized || this.resources == null) return;
        if (move) {
            this.originU = targetU;
            this.originV = targetV;
            this.centered = true;
        }
        int ppu = IsoProjection.PIXELS_PER_UNIT;
        int units = IsoProjection.TILE_UNITS;
        var commands = RenderSystem.getDevice().createCommandEncoder();
        for (int tv = Math.floorDiv(this.originV, units); tv <= Math.floorDiv(this.originV + UNITS - 1, units); tv++) {
            for (int tu = Math.floorDiv(this.originU, units); tu <= Math.floorDiv(this.originU + UNITS - 1, units); tu++) {
                long key = IsoProjection.packTile(tu, tv);
                if (!move && !this.changed.contains(key)) continue;
                var source = page.apply(key);
                int dx = tu * units - this.originU;
                int dy = (tv * units - this.originV) * ppu;
                int x = Math.max(0, dx);
                int y = Math.max(0, dy);
                int w = Math.min(UNITS, dx + units) - x;
                int h = Math.min(PIXELS, dy + IsoTileImage.HEIGHT) - y;
                for (int layer = 0; layer < this.planes(); layer++) {
                    int destY = y + layer * PIXELS;
                    if (source == null) {
                        commands.writeToTexture(this.resources.texture(), this.image.getPixelBytes().limit(w * h * 4),
                                0, 0, x, destY, w, h);
                    } else {
                        commands.copyTextureToTexture(source, this.resources.texture(), 0, x, destY,
                                x - dx, y - dy + layer * IsoTileImage.HEIGHT, w, h);
                    }
                }
            }
        }
        this.changed.clear();
        this.dirty = false;
    }

    private void fillTransparent() {
        MemoryUtil.memSet(this.buffer, 0);
    }

    private void upload() {
        if (this.resources == null) {
            return;
        }
        this.image.writeToGpuTexture(
                RenderSystem.getDevice().createCommandEncoder(),
                this.resources.texture());
    }

    public void close() {
        if (this.initialized) {
            Minecraft.getInstance().getTextureManager().release(this.textureId);
        }
        this.initialized = false;
        this.centered = false;
        if (this.resources != null) {
            this.resources.close();
            this.resources = null;
        }
        this.image.close();
    }

    public static Identifier defaultId() {
        return AleeveAtlas.id("minimap_iso");
    }
}
