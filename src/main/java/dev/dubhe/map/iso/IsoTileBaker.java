package dev.dubhe.map.iso;

import dev.dubhe.map.map.ChunkMapData;
import dev.dubhe.map.map.MapDimensionCache;
import net.minecraft.core.Holder;
import net.minecraft.core.Registry;
import net.minecraft.core.registries.Registries;
import net.minecraft.resources.Identifier;
import net.minecraft.world.level.ChunkPos;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.biome.Biome;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.Blocks;
import org.jspecify.annotations.Nullable;

import java.util.Arrays;
import java.util.HashMap;
import java.util.Map;

/// 单视角（南向北）2.5D CPU 光追瓦片烘焙器。
///
/// 配色、光照、清晰水深吸收、角落 AO、轮廓描边与色彩分级参考 Diorama（MIT License，Copyright (c) 2026 Dara Adedeji）。
/// 优先读取 {@link IsoDimensionCache} 中的 3D 地表壳层；对尚无 3D 数据的区块自动回退到
/// {@link MapDimensionCache} 的 2D 高度图柱状挤出，保证与 2D 队友及旧缓存无缝互通。
public final class IsoTileBaker {
    // Diorama MapStyle.DEFAULT 参数
    private static final float SATURATION = 1.35F;
    private static final float EXPOSURE = 1.16F;
    private static final float[] SUN_TINT = { 1.14F, 1.00F, 0.80F };
    private static final float[] SHADOW_TINT = { 0.74F, 0.86F, 1.18F };
    private static final float OUTLINE = 0.38F;
    private static final float SKY_OCCLUSION = 0.85F;
    private static final double SUN_ELEVATION_DEG = 38.0;
    private static final float AMBIENT = 0.34F;
    private static final float SUN_STRENGTH = 0.62F;
    private static final float HEIGHT_SHADE = 0.22F;
    private static final float CORNER_OCCLUSION = 1.5F;
    private static final float SIDE_DARKEN = 0.82F;
    private static final float OUTLINE_DEPTH = 1.5F;
    private static final float OUTLINE_WATER_FADE = 6.0F;
    private static final int SHADOW_STEPS = 40;

    private static final double SUN_AZIMUTH_X = -0.878;
    private static final double SUN_AZIMUTH_Z = 0.479;
    private static final double SUN_COS = Math.cos(Math.toRadians(SUN_ELEVATION_DEG));
    private static final double SUN_X = SUN_COS * SUN_AZIMUTH_X;
    private static final double SUN_Y = Math.sin(Math.toRadians(SUN_ELEVATION_DEG));
    private static final double SUN_Z = SUN_COS * SUN_AZIMUTH_Z;

    private static final float[] AO_LEVELS = { 0.60F, 0.74F, 0.87F, 1.00F };
    private static final float[] SRGB_TO_LINEAR = new float[256];
    private static final int[] LINEAR_TO_SRGB = new int[4096];

    static {
        for (int i = 0; i < 256; i++) {
            double v = i / 255.0;
            SRGB_TO_LINEAR[i] = (float) (v <= 0.04045 ? v / 12.92 : Math.pow((v + 0.055) / 1.055, 2.4));
        }
        for (int i = 0; i < 4096; i++) {
            double v = i / 4095.0;
            double s = v <= 0.0031308 ? v * 12.92 : 1.055 * Math.pow(v, 1.0 / 2.4) - 0.055;
            LINEAR_TO_SRGB[i] = (int) Math.round(Math.clamp(s, 0.0, 1.0) * 255.0);
        }
    }

    public interface ChunkLookup {
        @Nullable IsoChunkShell isoChunk(int chunkX, int chunkZ);

        @Nullable ChunkMapData flatChunk(int chunkX, int chunkZ);

        int minY();

        int maxY();

        @Nullable Registry<Biome> biomes();
    }

    /// 组合 3D 壳层缓存与 2D 回退缓存的查找器。
    public static ChunkLookup lookup(@Nullable IsoDimensionCache isoCache,
            @Nullable MapDimensionCache flatCache, @Nullable Level level) {
        int minY = level != null ? level.getMinY() : -64;
        int maxY = level != null ? level.getMaxY() : 320;
        Registry<Biome> biomes = level != null
                ? level.registryAccess().lookup(Registries.BIOME).orElse(null)
                : null;
        return new ChunkLookup() {
            @Override
            public @Nullable IsoChunkShell isoChunk(int chunkX, int chunkZ) {
                return isoCache == null ? null : isoCache.get(chunkX, chunkZ).orElse(null);
            }

            @Override
            public @Nullable ChunkMapData flatChunk(int chunkX, int chunkZ) {
                return flatCache == null ? null : flatCache.get(chunkX, chunkZ).orElse(null);
            }

            @Override
            public int minY() {
                return minY;
            }

            @Override
            public int maxY() {
                return maxY;
            }

            @Override
            public @Nullable Registry<Biome> biomes() {
                return biomes;
            }
        };
    }

    private final int tileU;
    private final int tileV;
    private final ChunkLookup lookup;
    private final IsoBlockLooks looks;
    private final int minY;
    private final int maxY;
    private final Map<Long, CachedChunk> chunkCache = new HashMap<>();
    private final Map<String, int[]> biomeTintCache = new HashMap<>();

    // 单次光线追踪输出
    private float outR;
    private float outG;
    private float outB;
    private boolean outHit;
    private float outDepth;
    private float outWater;
    private int outSurfaceY;
    private int outSurfaceZ;

    private IsoTileBaker(int tileU, int tileV, ChunkLookup lookup, IsoBlockLooks looks) {
        this.tileU = tileU;
        this.tileV = tileV;
        this.lookup = lookup;
        this.looks = looks;
        this.minY = lookup.minY();
        this.maxY = lookup.maxY();
    }

    /// 烘焙单块 2.5D 瓦片（线程安全，应在后台工作线程调用）。
    public static IsoTileImage bake(int tileU, int tileV, ChunkLookup lookup, IsoBlockLooks looks) {
        return new IsoTileBaker(tileU, tileV, lookup, looks).bakeTile();
    }

    private IsoTileImage bakeTile() {
        int pixelsPerSide = IsoProjection.TILE_PIXELS;
        int unitsPerSide = IsoProjection.TILE_UNITS;
        int ppu = IsoProjection.PIXELS_PER_UNIT;
        double originU = this.tileU * (double) unitsPerSide;
        double originV = this.tileV * (double) unitsPerSide;

        // 预扫瓦片覆盖范围内的区块，确定最高起点与是否全空。
        int minChunkX = Math.floorDiv((int) Math.floor(originU), 16);
        int maxChunkX = Math.floorDiv((int) Math.floor(originU + unitsPerSide - 1), 16);
        int minChunkZ = Math.floorDiv((int) Math.floor(IsoProjection.zAt(originV, this.minY)), 16) - 1;
        int maxChunkZ = Math.floorDiv((int) Math.floor(IsoProjection.zAt(originV + unitsPerSide, this.maxY)), 16) + 1;

        int highestY = Integer.MIN_VALUE;
        for (int cz = minChunkZ; cz <= maxChunkZ; cz++) {
            for (int cx = minChunkX; cx <= maxChunkX; cx++) {
                CachedChunk c = this.chunk(cx, cz);
                if (c != null && c.maxY > highestY) {
                    highestY = c.maxY;
                }
            }
        }
        int[] pixels = new int[pixelsPerSide * pixelsPerSide];
        short[] surfaceY = new short[IsoProjection.SURFACE_SIZE * IsoProjection.SURFACE_SIZE];
        int[] surfaceZ = new int[IsoProjection.SURFACE_SIZE * IsoProjection.SURFACE_SIZE];
        Arrays.fill(surfaceY, IsoTileImage.NO_SURFACE);
        if (highestY < this.minY) {
            return new IsoTileImage(this.tileU, this.tileV, pixels, surfaceY, surfaceZ, true);
        }

        int traceTopY = Math.min(this.maxY - 1, highestY + 1);
        float[] depths = new float[pixelsPerSide * pixelsPerSide];
        float[] waters = new float[pixelsPerSide * pixelsPerSide];
        Arrays.fill(depths, Float.NaN);

        boolean anyHit = false;
        double invPpu = 1.0 / ppu;
        for (int py = 0; py < pixelsPerSide; py++) {
            double v = originV + (py + 0.5) * invPpu;
            boolean recordSurfaceRow = (py % ppu) == (ppu / 2);
            int sv = py / ppu;
            for (int px = 0; px < pixelsPerSide; px++) {
                double u = originU + (px + 0.5) * invPpu;
                this.traceRay(u, v, traceTopY);
                int idx = py * pixelsPerSide + px;
                if (this.outHit) {
                    anyHit = true;
                    pixels[idx] = gradeToAbgr(this.outR, this.outG, this.outB);
                    depths[idx] = this.outDepth;
                    waters[idx] = this.outWater;
                    if (recordSurfaceRow && (px % ppu) == (ppu / 2)) {
                        int sIdx = sv * IsoProjection.SURFACE_SIZE + (px / ppu);
                        surfaceY[sIdx] = (short) Math.clamp(this.outSurfaceY, Short.MIN_VALUE + 1, Short.MAX_VALUE);
                        surfaceZ[sIdx] = this.outSurfaceZ;
                    }
                }
            }
        }

        if (anyHit && OUTLINE > 0.0F) {
            applyOutlines(pixels, depths, waters, pixelsPerSide);
        }
        return new IsoTileImage(this.tileU, this.tileV, pixels, surfaceY, surfaceZ, !anyHit);
    }

    private void traceRay(double u, double v, int startY) {
        this.outHit = false;
        this.outWater = 0.0F;
        this.outDepth = Float.NaN;

        int bx = (int) Math.floor(u);
        double sin = IsoProjection.SIN;
        double cos = IsoProjection.COS;
        double invSin = 1.0 / sin;
        double invCos = 1.0 / cos;

        double ry = startY + 0.9999;
        double rz = IsoProjection.zAt(v, ry);
        int by = (int) Math.floor(ry);
        int bz = (int) Math.floor(rz);

        // 2D DDA 沿 (-sin, -cos) 在 (y, z) 平面步进
        double tMaxY = (ry - by) * invSin;
        double tMaxZ = (rz - bz) * invCos;
        double t = 0.0;
        boolean hitTop = true;

        float accR = 0.0F;
        float accG = 0.0F;
        float accB = 0.0F;
        float transmittance = 1.0F;
        float waterDist = 0.0F;
        int waterTopY = Integer.MIN_VALUE;
        int waterTopZ = 0;

        int steps = (startY - this.minY + 1) * 3;
        for (int step = 0; step < steps && by >= this.minY; step++) {
            int stateId = this.stateIdAt(bx, by, bz);
            if (stateId < 0) {
                // 跳过未探索区块区间，但若已经进入水体则停止。
                if (waterDist > 0.0F) {
                    break;
                }
            } else if (stateId != this.looks.airId) {
                byte kind = this.looks.kind(stateId);
                if (kind == IsoBlockLooks.SOLID || kind == IsoBlockLooks.LAVA) {
                    float h = this.looks.topHeight(stateId);
                    boolean hitFaceTop = hitTop;
                    double hitY = ry - t * sin;
                    double hitZ = rz - t * cos;
                    if (h < 0.99F) {
                        // 非整块（半砖/地毯/积雪等）：若光线从上方穿过则落到顶面高度。
                        double topY = by + h;
                        if (hitY >= topY) {
                            double dt = (hitY - topY) * invSin;
                            double zAtTop = hitZ - dt * cos;
                            if (zAtTop >= bz && zAtTop <= bz + 1.0) {
                                hitY = topY;
                                hitZ = zAtTop;
                                t += dt;
                                hitFaceTop = true;
                            } else {
                                // 光线从半砖上方空隙掠过，继续前进。
                                if (tMaxY < tMaxZ) {
                                    t = tMaxY;
                                    tMaxY += invSin;
                                    by--;
                                    hitTop = true;
                                } else {
                                    t = tMaxZ;
                                    tMaxZ += invCos;
                                    bz--;
                                    hitTop = false;
                                }
                                continue;
                            }
                        }
                    }

                    float[] albedo = this.blockAlbedo(stateId, bx, bz, hitFaceTop);
                    float[] lit = this.shadeSurface(bx, by, bz, hitY, hitZ, hitFaceTop,
                            this.looks.emission(stateId) / 15.0F);
                    float sr = albedo[0] * lit[0];
                    float sg = albedo[1] * lit[1];
                    float sb = albedo[2] * lit[2];

                    if (waterDist > 0.0F) {
                        int[] tints = this.biomeTints(bx, bz);
                        float wr = SRGB_TO_LINEAR[(tints[IsoBlockLooks.TINT_WATER] >> 16) & 0xFF];
                        float wg = SRGB_TO_LINEAR[(tints[IsoBlockLooks.TINT_WATER] >> 8) & 0xFF];
                        float wb = SRGB_TO_LINEAR[tints[IsoBlockLooks.TINT_WATER] & 0xFF];
                        float absorbR = (float) Math.exp(-waterDist * 0.42);
                        float absorbG = (float) Math.exp(-waterDist * 0.16);
                        float absorbB = (float) Math.exp(-waterDist * 0.09);
                        float scatter = 1.0F - (float) Math.exp(-waterDist * 0.22);
                        sr = sr * absorbR + wr * 0.55F * scatter;
                        sg = sg * absorbG + wg * 0.55F * scatter;
                        sb = sb * absorbB + wb * 0.55F * scatter;
                    }

                    this.outR = accR + transmittance * sr;
                    this.outG = accG + transmittance * sg;
                    this.outB = accB + transmittance * sb;
                    this.outHit = true;
                    this.outDepth = (float) t;
                    this.outWater = waterDist;
                    this.outSurfaceY = waterTopY != Integer.MIN_VALUE ? waterTopY : by;
                    this.outSurfaceZ = waterTopY != Integer.MIN_VALUE ? waterTopZ : bz;
                    return;
                } else if (kind == IsoBlockLooks.WATER) {
                    double nextT = Math.min(tMaxY, tMaxZ);
                    if (waterTopY == Integer.MIN_VALUE) {
                        waterTopY = by;
                        waterTopZ = bz;
                    }
                    waterDist += (float) Math.max(0.0, nextT - t);
                } else if (kind == IsoBlockLooks.GLASS || kind == IsoBlockLooks.PLANT) {
                    float alpha = kind == IsoBlockLooks.GLASS ? 0.35F : 0.45F;
                    float[] albedo = this.blockAlbedo(stateId, bx, bz, hitTop);
                    float light = 0.85F;
                    accR += transmittance * alpha * albedo[0] * light;
                    accG += transmittance * alpha * albedo[1] * light;
                    accB += transmittance * alpha * albedo[2] * light;
                    transmittance *= (1.0F - alpha);
                    if (transmittance < 0.04F) {
                        this.outR = accR;
                        this.outG = accG;
                        this.outB = accB;
                        this.outHit = true;
                        this.outDepth = (float) t;
                        this.outWater = waterDist;
                        this.outSurfaceY = by;
                        this.outSurfaceZ = bz;
                        return;
                    }
                }
            }

            if (tMaxY < tMaxZ) {
                t = tMaxY;
                tMaxY += invSin;
                by--;
                hitTop = true;
            } else {
                t = tMaxZ;
                tMaxZ += invCos;
                bz--;
                hitTop = false;
            }
        }

        if (waterDist > 0.0F) {
            int[] tints = this.biomeTints(bx, bz);
            float wr = SRGB_TO_LINEAR[(tints[IsoBlockLooks.TINT_WATER] >> 16) & 0xFF] * 0.45F;
            float wg = SRGB_TO_LINEAR[(tints[IsoBlockLooks.TINT_WATER] >> 8) & 0xFF] * 0.45F;
            float wb = SRGB_TO_LINEAR[tints[IsoBlockLooks.TINT_WATER] & 0xFF] * 0.52F;
            this.outR = accR + transmittance * wr;
            this.outG = accG + transmittance * wg;
            this.outB = accB + transmittance * wb;
            this.outHit = true;
            this.outDepth = (float) t;
            this.outWater = waterDist;
            this.outSurfaceY = waterTopY;
            this.outSurfaceZ = waterTopZ;
        }
    }

    private float[] blockAlbedo(int stateId, int worldX, int worldZ, boolean hitTop) {
        int base = hitTop ? this.looks.top(stateId) : this.looks.side(stateId);
        int tinted = hitTop ? this.looks.topTinted(stateId) : this.looks.sideTinted(stateId);
        float weight = hitTop ? this.looks.topTintWeight(stateId) : this.looks.sideTintWeight(stateId);

        float r = SRGB_TO_LINEAR[(base >> 16) & 0xFF];
        float g = SRGB_TO_LINEAR[(base >> 8) & 0xFF];
        float b = SRGB_TO_LINEAR[base & 0xFF];

        if (weight > 0.0F) {
            int tintRgb = this.looks.constantTint(stateId);
            if (tintRgb < 0) {
                byte tintType = this.looks.tint(stateId);
                int[] tints = this.biomeTints(worldX, worldZ);
                tintRgb = (tintType >= 0 && tintType < tints.length) ? tints[tintType] : 0xFFFFFF;
            }
            float tr = SRGB_TO_LINEAR[(tinted >> 16) & 0xFF] * SRGB_TO_LINEAR[(tintRgb >> 16) & 0xFF];
            float tg = SRGB_TO_LINEAR[(tinted >> 8) & 0xFF] * SRGB_TO_LINEAR[(tintRgb >> 8) & 0xFF];
            float tb = SRGB_TO_LINEAR[tinted & 0xFF] * SRGB_TO_LINEAR[tintRgb & 0xFF];
            float inv = 1.0F - weight;
            r = r * inv + tr * weight;
            g = g * inv + tg * weight;
            b = b * inv + tb * weight;
        }
        return new float[] { r, g, b };
    }

    private float[] shadeSurface(int bx, int by, int bz, double hitY, double hitZ,
            boolean hitTop, float emission) {
        double lambert = hitTop ? 1.0 : Math.max(0.0, SUN_Z / SUN_Y);
        int ox = bx;
        int oy = hitTop ? by + 1 : by;
        int oz = hitTop ? bz : bz + 1;

        boolean shadowed = lambert > 0.0 && this.castShadowRay(bx + 0.5, hitY + 0.05, hitZ + 0.05);
        float ao = this.cornerOcclusion(ox, oy, oz, hitTop);
        float sky = this.skyVisibility(ox, oy, oz);

        float aoSun = Math.max(0.0F, 1.0F - CORNER_OCCLUSION * (1.0F - ao));
        float aoSky = Math.min(ao, aoSun);
        float direct = lambert > 0.0 && !shadowed ? (float) (SUN_STRENGTH * lambert) * aoSun : 0.0F;
        float ambient = AMBIENT * aoSky * (1.0F - SKY_OCCLUSION * (1.0F - (0.15F + 0.85F * sky)));

        float r = ambient * SHADOW_TINT[0] + direct * SUN_TINT[0];
        float g = ambient * SHADOW_TINT[1] + direct * SUN_TINT[1];
        float b = ambient * SHADOW_TINT[2] + direct * SUN_TINT[2];

        float above = (float) Math.clamp((by - 64.0) / 64.0, -1.0, 1.0);
        float heightFactor = 1.0F + HEIGHT_SHADE * above;
        r *= heightFactor;
        g *= heightFactor;
        b *= heightFactor;

        if (emission > 0.0F) {
            float glow = 0.35F + emission * 0.85F;
            r = Math.max(r, glow);
            g = Math.max(g, glow);
            b = Math.max(b, glow);
        }
        float facing = hitTop ? 1.0F : SIDE_DARKEN;
        return new float[] { r * facing, g * facing, b * facing };
    }

    private boolean castShadowRay(double sx, double sy, double sz) {
        double x = sx + SUN_X * 0.5;
        double y = sy + SUN_Y * 0.5;
        double z = sz + SUN_Z * 0.5;
        for (int i = 0; i < SHADOW_STEPS; i++) {
            int iy = (int) Math.floor(y);
            if (iy >= this.maxY) {
                return false;
            }
            if (this.isSolid((int) Math.floor(x), iy, (int) Math.floor(z))) {
                return true;
            }
            x += SUN_X;
            y += SUN_Y;
            z += SUN_Z;
        }
        return false;
    }

    private float cornerOcclusion(int ox, int oy, int oz, boolean hitTop) {
        int occluders = 0;
        if (hitTop) {
            if (this.isSolid(ox - 1, oy, oz)) occluders++;
            if (this.isSolid(ox + 1, oy, oz)) occluders++;
            if (this.isSolid(ox, oy, oz - 1)) occluders++;
            if (this.isSolid(ox, oy, oz + 1)) occluders++;
        } else {
            if (this.isSolid(ox - 1, oy, oz)) occluders++;
            if (this.isSolid(ox + 1, oy, oz)) occluders++;
            if (this.isSolid(ox, oy - 1, oz)) occluders++;
            if (this.isSolid(ox, oy + 1, oz)) occluders++;
        }
        int idx = Math.clamp(3 - occluders, 0, 3);
        return AO_LEVELS[idx];
    }

    private float skyVisibility(int ox, int oy, int oz) {
        int open = 0;
        // 5 方向简化天空可见度探测（正上 + 4 斜上），兼顾质量与 CPU 速度。
        int[][] dirs = { { 0, 1, 0 }, { 1, 1, 0 }, { -1, 1, 0 }, { 0, 1, 1 }, { 0, 1, -1 } };
        for (int[] d : dirs) {
            boolean blocked = false;
            for (int step = 1; step <= 8; step++) {
                if (this.isSolid(ox + d[0] * step, oy + d[1] * step, oz + d[2] * step)) {
                    blocked = true;
                    break;
                }
            }
            if (!blocked) {
                open++;
            }
        }
        return open / 5.0F;
    }

    private boolean isSolid(int x, int y, int z) {
        int id = this.stateIdAt(x, y, z);
        return id >= 0 && id != this.looks.airId && this.looks.kind(id) == IsoBlockLooks.SOLID;
    }

    private int stateIdAt(int x, int y, int z) {
        if (y < this.minY || y >= this.maxY) {
            return this.looks.airId;
        }
        CachedChunk c = this.chunk(x >> 4, z >> 4);
        if (c == null) {
            return -1;
        }
        int lx = x & 15;
        int lz = z & 15;
        if (c.shell != null) {
            return c.shell.stateIdAt(lx, y, lz, this.looks.airId);
        }
        // 2D 回退模式：从 ChunkMapData 的地表高度向下挤出。
        ChunkMapData flat = c.flat;
        int h = flat.heightAt(lx, lz);
        if (y > h || y < h - 24) {
            return this.looks.airId;
        }
        ChunkMapData.PixelState pixel = flat.stateAt(lx, lz);
        if (pixel.state().isAir()) {
            return this.looks.airId;
        }
        if (pixel.fluidDepth() > 0 && y <= h - pixel.fluidDepth()) {
            return Block.BLOCK_STATE_REGISTRY.getId(
                    pixel.groundState().isAir() ? Blocks.STONE.defaultBlockState() : pixel.groundState());
        }
        return Block.BLOCK_STATE_REGISTRY.getId(pixel.state());
    }

    private int[] biomeTints(int worldX, int worldZ) {
        CachedChunk c = this.chunk(worldX >> 4, worldZ >> 4);
        String biomeId = "minecraft:plains";
        if (c != null) {
            if (c.shell != null) {
                biomeId = c.shell.biomeIdAt(worldX & 15, worldZ & 15);
            } else if (c.flat != null) {
                String b = c.flat.stateAt(worldX & 15, worldZ & 15).biomeId();
                if (b != null && !b.isEmpty()) {
                    biomeId = b;
                }
            }
        }
        return this.biomeTintCache.computeIfAbsent(biomeId, this::resolveBiomeTints);
    }

    private int[] resolveBiomeTints(String biomeId) {
        int grass = 0x91BD59;
        int foliage = 0x77AB2F;
        int dryFoliage = 0xA5864D;
        int water = 0x3F76E4;
        Registry<Biome> registry = this.lookup.biomes();
        if (registry != null) {
            Identifier id = Identifier.tryParse(biomeId);
            if (id != null) {
                Holder<Biome> holder = registry.get(id).orElse(null);
                if (holder != null) {
                    Biome biome = holder.value();
                    water = biome.getWaterColor();
                    IsoVanillaTable table = this.looks.table();
                    if (table != null) {
                        float temp = biome.getBaseTemperature();
                        float downfall = biome.getModifiedClimateSettings().downfall();
                        grass = table.sampleColorMap(IsoVanillaTable.GRASS, temp, downfall);
                        foliage = table.sampleColorMap(IsoVanillaTable.FOLIAGE, temp, downfall);
                        dryFoliage = table.sampleColorMap(IsoVanillaTable.DRY_FOLIAGE, temp, downfall);
                    } else {
                        grass = biome.getGrassColor(0.0, 0.0);
                        foliage = biome.getFoliageColor();
                    }
                }
            }
        }
        return new int[] { 0xFFFFFF, grass, foliage, dryFoliage, water };
    }

    private @Nullable CachedChunk chunk(int cx, int cz) {
        long key = ChunkPos.pack(cx, cz);
        if (this.chunkCache.containsKey(key)) {
            return this.chunkCache.get(key);
        }
        IsoChunkShell shell = this.lookup.isoChunk(cx, cz);
        CachedChunk result = null;
        if (shell != null && !shell.isEmpty()) {
            result = new CachedChunk(shell, null, shell.maxY());
        } else {
            ChunkMapData flat = this.lookup.flatChunk(cx, cz);
            if (flat != null && !flat.isEmpty()) {
                int maxH = this.minY;
                for (int h : flat.heights()) {
                    if (h > maxH) {
                        maxH = h;
                    }
                }
                result = new CachedChunk(null, flat, maxH);
            }
        }
        this.chunkCache.put(key, result);
        return result;
    }

    private static int gradeToAbgr(float r, float g, float b) {
        r *= EXPOSURE;
        g *= EXPOSURE;
        b *= EXPOSURE;
        float lum = 0.2126F * r + 0.7152F * g + 0.0722F * b;
        r = Math.max(0.0F, lum + (r - lum) * SATURATION);
        g = Math.max(0.0F, lum + (g - lum) * SATURATION);
        b = Math.max(0.0F, lum + (b - lum) * SATURATION);
        int sr = LINEAR_TO_SRGB[(int) (Math.clamp(r, 0.0F, 1.0F) * 4095.0F)];
        int sg = LINEAR_TO_SRGB[(int) (Math.clamp(g, 0.0F, 1.0F) * 4095.0F)];
        int sb = LINEAR_TO_SRGB[(int) (Math.clamp(b, 0.0F, 1.0F) * 4095.0F)];
        return IsoTileImage.abgr(255, sr, sg, sb);
    }

    private static void applyOutlines(int[] pixels, float[] depths, float[] waters, int size) {
        for (int y = 0; y < size; y++) {
            for (int x = 0; x < size; x++) {
                int i = y * size + x;
                float here = depths[i];
                if (Float.isNaN(here)) {
                    continue;
                }
                boolean edge = (x > 0 && isNearer(depths[i - 1], here))
                        || (x + 1 < size && isNearer(depths[i + 1], here))
                        || (y > 0 && isNearer(depths[i - size], here))
                        || (y + 1 < size && isNearer(depths[i + size], here));
                if (!edge) {
                    continue;
                }
                float fade = waters[i] > 0.0F ? (float) Math.exp(-waters[i] / OUTLINE_WATER_FADE) : 1.0F;
                float keep = 1.0F - OUTLINE * fade;
                int abgr = pixels[i];
                int r = (int) ((abgr & 0xFF) * keep);
                int g = (int) (((abgr >> 8) & 0xFF) * keep);
                int b = (int) (((abgr >> 16) & 0xFF) * keep);
                pixels[i] = (abgr & 0xFF000000) | (b << 16) | (g << 8) | r;
            }
        }
    }

    private static boolean isNearer(float neighbor, float here) {
        return !Float.isNaN(neighbor) && here - neighbor > OUTLINE_DEPTH;
    }

    private record CachedChunk(@Nullable IsoChunkShell shell, @Nullable ChunkMapData flat, int maxY) {
    }
}
