package dev.dubhe.map.client.iso;

import com.mojang.blaze3d.platform.NativeImage;
import com.mojang.blaze3d.systems.RenderSystem;
import com.mojang.renderpearl.api.textures.FilterMode;
import dev.dubhe.map.AleeveAtlas;
import dev.dubhe.map.iso.IsoProjection;
import dev.dubhe.map.iso.IsoTileImage;
import net.minecraft.client.Minecraft;
import net.minecraft.client.renderer.texture.ExternalTextureProvider;
import net.minecraft.client.renderer.texture.TextureResources;
import net.minecraft.resources.Identifier;
import org.jspecify.annotations.Nullable;

import java.util.function.LongFunction;

/// 2.5D 小地图合成纹理。
///
/// 将玩家周围已烘焙的 2.5D 瓦片像素拼接到一张固定大小（512×512，覆盖 128×128 地图单位）的
/// 动态纹理中，直接复用现有的 {@code MinimapRenderState} 与 {@code minimap.fsh}，
/// 从而完整保留圆形/方形裁剪、原版/纯色/渐隐边框、按住 Z 放大和光照亮度联动。
public final class IsoMinimapTexture {
    public static final int UNITS = 128;
    public static final int PIXELS = UNITS * IsoProjection.PIXELS_PER_UNIT;
    private static final int RECENTER_THRESHOLD_UNITS = 1;

    private final Identifier textureId;
    private final NativeImage image;
    private @Nullable TextureResources resources;
    private boolean initialized;
    private boolean centered;
    private int originU;
    private int originV;
    private boolean dirty;

    public IsoMinimapTexture(Identifier textureId) {
        this.textureId = textureId;
        this.image = new NativeImage(PIXELS, PIXELS, false);
    }

    public Identifier textureId() {
        return this.textureId;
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
    }

    public void markDirty() {
        this.dirty = true;
    }

    public void clear() {
        this.centered = false;
        this.dirty = true;
        this.fillTransparent();
        if (this.initialized) {
            this.upload();
        }
    }

    /// 以 `(centerU, centerV)` 为中心更新合成纹理；仅当偏移超过阈值或瓦片更新时重绘。
    public void update(double centerU, double centerV, LongFunction<@Nullable IsoTileImage> tileGetter) {
        int targetU = (int) Math.floor(centerU) - UNITS / 2;
        int targetV = (int) Math.floor(centerV) - UNITS / 2;
        if (!this.centered
                || Math.abs(targetU - this.originU) >= RECENTER_THRESHOLD_UNITS
                || Math.abs(targetV - this.originV) >= RECENTER_THRESHOLD_UNITS) {
            this.originU = targetU;
            this.originV = targetV;
            this.centered = true;
            this.dirty = true;
        }
        if (!this.dirty || !this.initialized) {
            return;
        }
        this.dirty = false;
        this.compose(tileGetter);
        this.upload();
    }

    private void compose(LongFunction<@Nullable IsoTileImage> tileGetter) {
        this.fillTransparent();
        int ppu = IsoProjection.PIXELS_PER_UNIT;
        int tileUnits = IsoProjection.TILE_UNITS;
        int tilePixels = IsoProjection.TILE_PIXELS;

        int minTileU = Math.floorDiv(this.originU, tileUnits);
        int maxTileU = Math.floorDiv(this.originU + UNITS - 1, tileUnits);
        int minTileV = Math.floorDiv(this.originV, tileUnits);
        int maxTileV = Math.floorDiv(this.originV + UNITS - 1, tileUnits);

        for (int tv = minTileV; tv <= maxTileV; tv++) {
            for (int tu = minTileU; tu <= maxTileU; tu++) {
                IsoTileImage tile = tileGetter.apply(IsoProjection.packTile(tu, tv));
                if (tile == null || tile.isEmpty()) {
                    continue;
                }
                int[] src = tile.pixels();
                int dstBaseX = (tu * tileUnits - this.originU) * ppu;
                int dstBaseY = (tv * tileUnits - this.originV) * ppu;
                int x0 = Math.max(0, dstBaseX);
                int y0 = Math.max(0, dstBaseY);
                int x1 = Math.min(PIXELS, dstBaseX + tilePixels);
                int y1 = Math.min(PIXELS, dstBaseY + tilePixels);
                for (int y = y0; y < y1; y++) {
                    int sy = y - dstBaseY;
                    int row = sy * tilePixels;
                    for (int x = x0; x < x1; x++) {
                        int abgr = src[row + (x - dstBaseX)];
                        if ((abgr & 0xFF000000) != 0) {
                            this.image.setPixelABGR(x, y, abgr);
                        }
                    }
                }
            }
        }
    }

    private void fillTransparent() {
        for (int y = 0; y < PIXELS; y++) {
            for (int x = 0; x < PIXELS; x++) {
                this.image.setPixelABGR(x, y, 0);
            }
        }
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
