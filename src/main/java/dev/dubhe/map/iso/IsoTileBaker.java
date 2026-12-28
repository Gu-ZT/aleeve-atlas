package dev.dubhe.map.iso;

import dev.dubhe.map.config.IsoMapStyle;
import dev.dubhe.map.map.ChunkMapData;
import dev.dubhe.map.map.MapDimensionCache;
import dev.dubhe.map.map.MapSlice;
import dev.dubhe.map.map.MapTranslucency;
import net.minecraft.core.Holder;
import net.minecraft.core.Registry;
import net.minecraft.core.registries.Registries;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.biome.Biome;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.Blocks;
import org.jspecify.annotations.Nullable;

import java.util.Arrays;
import java.util.HashMap;
import java.util.Map;

import static dev.dubhe.map.iso.IsoTileImage.HEIGHT;
import static dev.dubhe.map.iso.IsoTileImage.PLANE_SIZE;
import static dev.dubhe.map.iso.IsoTileImage.WIDTH;

/// 单视角（南向北）2.5D CPU 光追瓦片烘焙器。
///
/// 配色、光照、清晰水深吸收、角落 AO、轮廓描边与色彩分级参考 Diorama（MIT License，Copyright (c) 2026 Dara Adedeji）。
/// 优先读取 {@link IsoDimensionCache} 中的 3D 地表壳层；对尚无 3D 数据的区块自动回退到
/// {@link MapDimensionCache} 的 2D 高度图柱状挤出，保证与 2D 队友及旧缓存无缝互通。
public final class IsoTileBaker {
    // Diorama MapStyle.DEFAULT 参数
    private static final float SATURATION = 1.35F;
    private static final float EXPOSURE = 1.16F;
    private static final float OUTLINE = 0.38F;
    private static final float SKY_OCCLUSION = 0.55F;
    private static final float HEIGHT_SHADE = 0.22F;
    private static final float CORNER_OCCLUSION = 0.22F;
    private static final float AO_STRENGTH = 0.10F;
    private static final float AO_DIAGONAL = 0.46F;
    private static final float AO_GRADIENT = 1.55F;
    // 颜色 A 的低 7 位足以容纳描边，最高位标记光照 A 被自发光或玻璃占用。255 仍为普通无边像素。
    private static final int SPECIAL_LIGHT = 0x80;
    private static final float SIDE_DARKEN = 0.82F;
    private static final float OUTLINE_DEPTH = 1.5F;
    private static final float OUTLINE_DEPTH_FADE = 6.0F;
    private static final int FLUID_RIM_INK = 4;
    private static final int SLOPE_RADIUS = 3;
    private static final double TOP_PIXEL_WIDTH = 1.0 / (IsoProjection.SIN * IsoProjection.PIXELS_PER_UNIT);
    public static final int SHADOW_REACH = 40;
    public static final int SKY_REACH = 8;
    private static final int[][] SKY_DIRECTIONS = { { 0, 0 }, { 1, 0 }, { -1, 0 }, { 0, 1 }, { 0, -1 } };
    private static final CachedChunk MISSING = new CachedChunk(null, null, Integer.MIN_VALUE);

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

        default boolean cave() { return false; }
        default boolean shadeDepth() { return false; }
    }

    /// 组合 3D 壳层缓存与 2D 回退缓存的查找器。
    public static ChunkLookup lookup(@Nullable IsoDimensionCache isoCache,
            @Nullable MapDimensionCache flatCache, @Nullable Level level) {
        return lookup(isoCache, flatCache, level, MapSlice.SURFACE, false);
    }

    public static ChunkLookup lookup(@Nullable IsoDimensionCache isoCache,
            @Nullable MapDimensionCache flatCache, @Nullable Level level, MapSlice slice, boolean shadeDepth) {
        int minY = level != null ? level.getMinBuildHeight() : -64;
        int maxY = level != null ? level.getMaxBuildHeight() : 320;
        boolean layered = slice.cave() && !slice.fullCave();
        int base = slice.topY() & ~15;
        Registry<Biome> biomes = level != null
                ? level.registryAccess().registry(Registries.BIOME).orElse(null)
                : null;
        return new ChunkLookup() {
            @Override
            public @Nullable IsoChunkShell isoChunk(int chunkX, int chunkZ) {
                return slice.cave() || isoCache == null ? null : isoCache.forBake(chunkX, chunkZ).orElse(null);
            }

            @Override
            public @Nullable ChunkMapData flatChunk(int chunkX, int chunkZ) {
                if (flatCache == null) return null;
                var data = flatCache.forBake(chunkX, chunkZ).orElse(null);
                return data != null && data.slice().sameLayer(slice) ? data : null;
            }

            @Override
            public int minY() {
                // 按整个缓存层取上下界。相邻列可能来自不同精确截面或旧深度设置。
                return layered ? Math.max(minY, base - 64) : minY;
            }

            @Override
            public int maxY() {
                return layered ? Math.min(maxY, base + 16) : maxY;
            }

            @Override public boolean cave() { return slice.cave(); }
            @Override public boolean shadeDepth() { return shadeDepth; }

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
    private final boolean smooth;
    final boolean cave;
    private final @Nullable IsoCinematicLighting cinematic;
    private final @Nullable IsoLightScene scene;
    private final int dirtId = Block.BLOCK_STATE_REGISTRY.getId(Blocks.DIRT.defaultBlockState());
    private final int minY;
    private final int maxY;
    private final int firstChunkX;
    private final int firstChunkZ;
    private final int chunkColumns;
    private final int chunkRows;
    private final CachedChunk[] chunkCache;
    private final float[][] horizons;
    private final float[] horizonMax;
    private final int[][] sunFilters;
    private final Map<String, int[]> biomeTintCache = new HashMap<>();
    private @Nullable String lastBiomeId;
    private int[] lastTints;

    // 单次光线追踪输出
    private float outR;
    private float outG;
    private float outB;
    private boolean outHit;
    private float outDepth;
    private float outThickness;
    private int outSurfaceY;
    private int outSurfaceZ;
    private boolean outExtraBankRow;
    private float outHitY;
    private boolean outTop;
    private boolean outSoil;
    private int outSurfaceEdge;
    private int outOcclusion;
    private int outEmission;
    private int outTint;
    private final float[] albedo = new float[3];

    // 同一列相邻的纵向子像素常落在同一面。每面只采样一次，面内位置和透光距离仍逐条计算。
    private int lastShadeY;
    private int lastShadeZ;
    private boolean lastShadeTop;
    private float lastShade;
    private float aoCenter;
    private float aoU;
    private float aoV;
    private float aoUV;
    private int lastLightZ;
    private float lastLightY;
    private int lastLight;

    // 穿过整层水时水深反复出现。按深度分槽，命中时精确比较，避免量化改变水色。
    private final float[] waterFactors = new float[32 * 6];

    private IsoTileBaker(int tileU, int tileV, ChunkLookup lookup, IsoBlockLooks looks, IsoMapStyle style, @Nullable IsoLightScene scene) {
        this.tileU = tileU;
        this.tileV = tileV;
        this.lookup = lookup;
        this.looks = looks;
        this.smooth = style != IsoMapStyle.SHARP;
        this.cave = lookup.cave();
        this.minY = lookup.minY();
        this.maxY = lookup.maxY();

        // 缓存含投影余量的区块矩形，热路径无需装箱、哈希或重复查询缺失区块。
        int originX = tileU * IsoProjection.TILE_UNITS;
        int originV = tileV * IsoProjection.TILE_UNITS;
        this.firstChunkX = (originX - SHADOW_REACH) >> 4;
        this.firstChunkZ = ((int) Math.floor(IsoProjection.zAt(originV, this.minY)) >> 4) - 1;
        this.chunkColumns = ((originX + WIDTH - 1 + SHADOW_REACH) >> 4) - this.firstChunkX + 1;
        int lastZ = (int) Math.floor(IsoProjection.zAt(originV + IsoProjection.TILE_UNITS, this.maxY));
        this.chunkRows = (lastZ >> 4) + 2 - this.firstChunkZ;
        this.chunkCache = new CachedChunk[this.chunkColumns * this.chunkRows];
        this.horizons = new float[this.chunkRows * 16][];
        this.horizonMax = new float[this.horizons.length];
        this.sunFilters = new int[this.horizons.length][];
        this.scene = scene;
        if (scene != null) scene.begin(originX, this.firstChunkZ << 4, this.chunkRows << 4);
        this.cinematic = style == IsoMapStyle.CINEMATIC && scene == null ? new IsoCinematicLighting(this, looks) : null;
    }

    /// 烘焙单块 2.5D 瓦片（线程安全，应在后台工作线程调用）。
    public static IsoTileImage bake(int tileU, int tileV, ChunkLookup lookup, IsoBlockLooks looks) {
        return bake(tileU, tileV, lookup, looks, IsoMapStyle.SMOOTH);
    }

    public static IsoTileImage bake(int tileU, int tileV, ChunkLookup lookup, IsoBlockLooks looks, IsoMapStyle style) {
        return new IsoTileBaker(tileU, tileV, lookup, looks, style, null).bakeTile();
    }

    /// 主射线、透明层与拾取表共用 CPU 路径。次级射线只在支持计算管线时交给 GPU。
    public static IsoTileImage prepareLighting(int u, int v, ChunkLookup lookup, IsoBlockLooks looks, IsoLightScene scene) {
        return new IsoTileBaker(u, v, lookup, looks, IsoMapStyle.CINEMATIC, scene).bakeTile();
    }

    /// 将区块高度上界投影到瓦片，16 列共用一组逐行起点。返回描边所用的公共深度原点。
    private int collectRayTops(int[] rayTops) {
        int originX = this.tileU * IsoProjection.TILE_UNITS;
        int originV = this.tileV * IsoProjection.TILE_UNITS;
        int ppu = IsoProjection.PIXELS_PER_UNIT;
        Arrays.fill(rayTops, Integer.MIN_VALUE);
        int highestY = Integer.MIN_VALUE;
        for (int cz = this.firstChunkZ; cz < this.firstChunkZ + this.chunkRows; cz++) {
            for (int cx = originX >> 4; cx <= (originX + WIDTH - 1) >> 4; cx++) {
                CachedChunk c = this.chunk(cx, cz);
                if (c == null) continue;
                highestY = Math.max(highestY, c.maxY);
                // 北侧顶边投影之前的射线越过区块上方。其余射线最多从南侧边界的交点进入。
                double firstV = IsoProjection.v(c.maxY + 1, cz * 16);
                int firstRow = Math.max(0, (int) Math.floor((firstV - originV) * ppu));
                int offset = (cx - (originX >> 4)) * HEIGHT;
                double south = (cz * 16 + 16) * IsoProjection.SIN;
                for (int py = firstRow; py < HEIGHT; py++) {
                    double v = originV + (py + 0.5) / ppu;
                    int entryY = (int) Math.floor((south - v) / IsoProjection.COS);
                    if (entryY < this.minY) break;
                    rayTops[offset + py] = Math.max(rayTops[offset + py], Math.min(c.maxY, entryY));
                }
            }
        }
        return highestY;
    }

    private IsoTileImage bakeTile() {
        int originX = this.tileU * IsoProjection.TILE_UNITS;
        int originV = this.tileV * IsoProjection.TILE_UNITS;
        int ppu = IsoProjection.PIXELS_PER_UNIT;
        int[] rayTops = new int[(WIDTH >> 4) * HEIGHT];
        int highestY = this.collectRayTops(rayTops);
        if (highestY < this.minY) {
            return IsoTileImage.empty(this.tileU, this.tileV);
        }

        int traceTopY = Math.min(this.maxY - 1, highestY + 1);
        int planes = this.cinematic == null ? IsoTileImage.BASE_PLANES : IsoTileImage.CINEMATIC_PLANES;
        int[] pixels = new int[PLANE_SIZE * planes];
        short[] surfaceY = new short[this.cave ? PLANE_SIZE : IsoProjection.SURFACE_SIZE * IsoProjection.SURFACE_SIZE];
        int[] surfaceZ = new int[surfaceY.length];
        Arrays.fill(surfaceY, IsoTileImage.NO_SURFACE);
        float[] depths = new float[PLANE_SIZE];
        float[] thicknesses = new float[PLANE_SIZE];
        boolean[] soil = new boolean[PLANE_SIZE];
        Arrays.fill(depths, Float.NaN);

        boolean anyHit = false;
        int[] passage = this.cave ? new int[HEIGHT] : null;
        for (int x = 0; x < WIDTH; x++) {
            int bx = originX + x;
            if (passage != null) this.protectPassages(bx, originV, passage);
            this.lastShadeY = Integer.MIN_VALUE;
            this.lastLightY = Float.NaN;
            for (int py = 0; py < HEIGHT; py++) {
                int top = rayTops[(x >> 4) * HEIGHT + py];
                if (top < this.minY) continue;
                double v = originV + (py + 0.5) / ppu;
                int first = Math.min(traceTopY, top + 1);
                if (passage != null) first = Math.min(first, passage[py]);
                this.traceRay(bx, v, traceTopY, first);
                if (!this.outHit) {
                    continue;
                }
                anyHit = true;
                int idx = py * WIDTH + x;
                int light = this.cave ? this.caveLight(bx, v) : this.lightAt(bx, x);
                int marker = this.outSurfaceEdge;
                if ((light >>> 24) != 0) marker |= SPECIAL_LIGHT;
                else light |= this.outOcclusion << 24;
                pixels[idx] = gradeToAbgr(this.outR, this.outG, this.outB, marker == 0 ? 255 : marker);
                pixels[idx + PLANE_SIZE] = light;
                if (this.scene != null) {
                    this.scene.hit(this, this.looks, idx, bx, this.outSurfaceY, this.outSurfaceZ,
                            this.outHitY, this.outTop, IsoProjection.zAt(v, this.outHitY) - this.outSurfaceZ);
                } else if (this.cinematic != null) {
                    this.cinematic.bake(pixels, idx, bx, this.outSurfaceY, this.outSurfaceZ,
                            this.outHitY, this.outTop, IsoProjection.zAt(v, this.outHitY) - this.outSurfaceZ);
                }
                depths[idx] = this.outDepth;
                thicknesses[idx] = this.outThickness;
                soil[idx] = this.outSoil;
                if (this.cave || py % ppu == ppu / 2) {
                    int sIdx = this.cave ? idx : py / ppu * IsoProjection.SURFACE_SIZE + x;
                    surfaceY[sIdx] = (short) Math.clamp(this.outSurfaceY, Short.MIN_VALUE + 1, Short.MAX_VALUE);
                    // 补绘的北岸侧面仅用于显示，仍拾取主射线真正命中的液面。
                    surfaceZ[sIdx] = this.outSurfaceZ + (this.outExtraBankRow ? 1 : 0);
                }
            }
        }

        if (!anyHit) {
            return IsoTileImage.empty(this.tileU, this.tileV);
        }
        applyOutlines(pixels, depths, thicknesses, soil);
        if (this.scene != null) this.scene.pack(this, this.looks);
        return new IsoTileImage(this.tileU, this.tileV, pixels, surfaceY, surfaceZ, false);
    }

    /// 把当前可通行层的顶面投到纵向子像素。只在这些行剖掉前景高台，邻行照常显示侧面和落差。
    /// 顶面与主射线使用相同的半像素中心和真实液位，跨瓦片、负坐标和一格宽的通道都不需要屏幕补线。
    private void protectPassages(int x, int originV, int[] passage) {
        Arrays.fill(passage, Integer.MAX_VALUE);
        for (int cz = this.firstChunkZ; cz < this.firstChunkZ + this.chunkRows; cz++) {
            CachedChunk c = this.chunk(x >> 4, cz);
            if (c == null) continue;
            ChunkMapData data = c.flat;
            int focus = data.caveFocus();
            if (focus == Integer.MAX_VALUE && !data.slice().fullCave()) focus = data.slice().topY() - 3;
            if (focus == Integer.MAX_VALUE) continue;
            for (int lz = 0; lz < 16; lz++) {
                int y = data.heightAt(x & 15, lz);
                if (y < focus - 2 || y > focus) continue;
                var state = data.stateAt(x & 15, lz).state();
                if (state.isAir()) continue;
                int id = Block.BLOCK_STATE_REGISTRY.getId(state);
                byte kind = this.looks.kind(id);
                if (kind != IsoBlockLooks.SOLID && !IsoBlockLooks.isFluid(kind)) continue;
                double face = y + (double) this.looks.topHeight(id);
                double first = (IsoProjection.v(face, cz * 16 + lz) - originV) * IsoProjection.PIXELS_PER_UNIT - 0.5;
                int end = Math.min(HEIGHT, (int) Math.ceil(first + IsoProjection.SIN * IsoProjection.PIXELS_PER_UNIT));
                for (int py = Math.max(0, (int) Math.ceil(first)); py < end; py++) {
                    if (passage[py] == Integer.MAX_VALUE || Math.abs(y + 1 - focus) < Math.abs(passage[py] + 1 - focus)) {
                        passage[py] = y;
                    }
                }
            }
        }
    }

    private void traceRay(int bx, double v, int startY, int firstY) {
        this.outHit = false;
        this.outExtraBankRow = false;
        this.outSoil = false;
        this.outSurfaceEdge = 0;
        this.outOcclusion = 0;
        this.outThickness = 0.0F;
        this.outDepth = Float.NaN;

        this.outEmission = 0;
        this.outTint = 0;
        double sin = IsoProjection.SIN;
        double cos = IsoProjection.COS;
        double invSin = 1.0 / sin;
        double invCos = 1.0 / cos;

        double ry = startY + 0.9999;
        double rz = IsoProjection.zAt(v, ry);
        // 跳过空段时保持公共深度原点，否则跨区块描边会把起点差异误判为断崖。
        int by = firstY;
        int bz = (int) Math.floor(IsoProjection.zAt(v, firstY + 0.9999));

        // 2D DDA 沿 (-sin, -cos) 在 (y, z) 平面步进
        double tMaxY = (ry - by) * invSin;
        double tMaxZ = (rz - bz) * invCos;
        double t = (startY - firstY) * invSin;
        boolean hitTop = true;

        float accR = 0.0F;
        float accG = 0.0F;
        float accB = 0.0F;
        float transmittance = 1.0F;
        float waterDist = 0.0F;

        while (by >= this.minY) {
            int stateId = this.stateIdAt(bx, by, bz);
            if (stateId < 0) {
                // 透光层后没有数据时保留其自身颜色，避免穿过未知区域读到远处地形。
                if (this.outHit) {
                    break;
                }
            } else if (stateId != this.looks.airId) {
                byte kind = this.looks.kind(stateId);
                boolean fluid = IsoBlockLooks.isFluid(kind);
                boolean surface = kind == IsoBlockLooks.SOLID || kind == IsoBlockLooks.CROP || fluid;
                double hitY = ry - t * sin;
                if (surface) {
                    float h = this.looks.topHeight(stateId);
                    boolean fluidTop = false;
                    if (h < 0.99F) {
                        // 光线进入实际顶面前仍在空气里。水深、倒影、日照和拾取共用修正后的入射点。
                        double entry = (ry - (by + (double) h)) * invSin;
                        if (entry > t && !(fluid && this.sameFluidAbove(stateId, bx, by, bz))) {
                            if (entry >= tMaxZ) {
                                // 顶面在本格底面以上，提前离开只可能越过北侧边界。
                                t = tMaxZ;
                                tMaxZ += invCos;
                                bz--;
                                hitTop = false;
                                continue;
                            }
                            t = entry;
                            hitTop = true;
                            hitY = by + (double) h;
                            fluidTop = fluid;
                        }
                    }
                    if (fluidTop && !this.outHit && transmittance == 1.0F) {
                        int bank = this.sampleBank(bx, by, bz, h, rz - t * cos - bz);
                        if (bank >= 0) {
                            // 复用岸壁的侧色、遮蔽和光照，采样露出部分的中点。
                            this.outExtraBankRow = true;
                            stateId = bank;
                            kind = IsoBlockLooks.SOLID;
                            hitY = by + 0.5 * (h + this.looks.topHeight(bank));
                            hitTop = false;
                            bz--;
                            t = tMaxZ;
                        }
                    }
                }
                if (surface && kind != IsoBlockLooks.WATER) {
                    double hitZ = rz - t * cos;
                    float[] albedo = this.blockAlbedo(stateId, bx, bz, hitTop);
                    this.trackEmitter(stateId);
                    if (!this.outHit) {
                        this.recordSurface(by, bz, (float) hitY, hitTop, t);
                        this.outSoil = this.smooth && (stateId == this.dirtId
                                || this.looks.tint(stateId) == IsoBlockLooks.TINT_GRASS);
                    }
                    float shade = Math.max(this.surfaceShade(bx, by, bz, hitTop, stateId), this.outEmission / 15.0F);
                    if (kind == IsoBlockLooks.SOLID && waterDist == 0 && this.outEmission == 0) {
                        this.outOcclusion = this.packOcclusion((float) (hitTop ? hitZ - bz : hitY - by), transmittance);
                    }
                    if (kind == IsoBlockLooks.CROP && hitTop && waterDist == 0 && transmittance == 1) {
                        shade *= this.fieldShade(bx, by, bz, hitZ - bz);
                    }
                    this.shadeLayer(albedo, shade, waterDist, bx, bz);
                    this.outR = accR + transmittance * albedo[0];
                    this.outG = accG + transmittance * albedo[1];
                    this.outB = accB + transmittance * albedo[2];
                    this.outDepth = (float) t;
                    return;
                } else if (kind == IsoBlockLooks.WATER) {
                    if (!this.outHit) {
                        this.recordSurface(by, bz, (float) hitY, hitTop, t);
                    }
                    float distance = (float) Math.max(0.0, Math.min(tMaxY, tMaxZ) - t);
                    waterDist += distance;
                    this.outThickness += distance;
                } else if (kind == IsoBlockLooks.TRANSLUCENT || kind == IsoBlockLooks.GLASS
                        || kind == IsoBlockLooks.PLANT) {
                    float alpha;
                    int layerZ = bz;
                    if (kind == IsoBlockLooks.TRANSLUCENT) {
                        // 连续同材质只在入射面取色一次。停在最后一格，交给下方公共步进跨出边界。
                        double end = Math.min(tMaxY, tMaxZ);
                        int layerY = by;
                        while (end - t < MapTranslucency.MAX_DISTANCE) {
                            if (tMaxY < tMaxZ) {
                                if (this.stateIdAt(bx, by - 1, bz) != stateId) break;
                                by--;
                                tMaxY += invSin;
                            } else {
                                if (this.stateIdAt(bx, by, bz - 1) != stateId) break;
                                bz--;
                                tMaxZ += invCos;
                            }
                            end = Math.min(tMaxY, tMaxZ);
                        }
                        double distance = Math.max(0.0, end - t);
                        alpha = this.looks.opacity(stateId, distance);
                        if (!this.outHit && alpha > 0.0F) {
                            this.recordSurface(layerY, layerZ, (float) (ry - t * sin), hitTop, t);
                        }
                        this.outThickness += (float) distance;
                    } else {
                        alpha = kind == IsoBlockLooks.GLASS ? 0.35F : 0.45F;
                    }
                    float[] albedo = this.blockAlbedo(stateId, bx, layerZ, hitTop);
                    if (kind == IsoBlockLooks.TRANSLUCENT && this.outTint == 0) {
                        this.outTint = this.looks.lightTint(stateId);
                    }
                    this.trackEmitter(stateId);
                    if ((this.outEmission > 0 || this.cave && alpha > 0) && !this.outHit) {
                        this.recordSurface(by, layerZ, (float) (ry - t * sin), hitTop, t);
                    }
                    this.shadeLayer(albedo, 0.85F, waterDist, bx, layerZ);
                    float weight = transmittance * alpha;
                    accR += weight * albedo[0];
                    accG += weight * albedo[1];
                    accB += weight * albedo[2];
                    transmittance *= (1.0F - alpha);
                    if (transmittance < 0.04F) {
                        if (!this.outHit) {
                            this.recordSurface(by, bz, (float) (ry - t * sin), hitTop, t);
                        }
                        this.outR = accR;
                        this.outG = accG;
                        this.outB = accB;
                        this.outDepth = (float) t;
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
            this.outDepth = (float) t;
        } else if (this.outHit) {
            // 悬空玻璃或壳层边界没有底色，按已采集的层归一化，不能把整列当成未探索。
            float scale = 1.0F / (1.0F - transmittance);
            this.outR = accR * scale;
            this.outG = accG * scale;
            this.outB = accB * scale;
        }
    }

    /// 与原版流体高度规则一致。源头和流动状态的方块 ID 可以不同。
    private boolean sameFluidAbove(int id, int x, int y, int z) {
        int above = this.stateIdAt(x, y + 1, z);
        if (above < 0 || above == this.looks.airId) return false;
        if (above == id) return true;
        return Block.BLOCK_STATE_REGISTRY.byId(id).getFluidState()
                .is(Block.BLOCK_STATE_REGISTRY.byId(above).getFluidState().getType());
    }

    /// 拾取和日照采用最前方表面，描边使用透光层后的地形深度。
    private void recordSurface(int y, int z, float hitY, boolean top, double depth) {
        this.outHit = true;
        this.outTop = top;
        this.outHitY = hitY;
        this.outDepth = (float) depth;
        this.outSurfaceY = y;
        this.outSurfaceZ = z;
    }

    /// 每层只受它前方的水体影响，避免把水下玻璃叠在水面上。
    private void shadeLayer(float[] rgb, float shade, float waterDist, int bx, int bz) {
        rgb[0] *= shade;
        rgb[1] *= shade;
        rgb[2] *= shade;
        if (waterDist <= 0.0F) return;
        int water = this.biomeTints(bx, bz)[IsoBlockLooks.TINT_WATER];
        int offset = ((int) (waterDist * 4) & 31) * 6;
        float[] factors = this.waterFactors;
        if (factors[offset] != waterDist) {
            factors[offset] = waterDist;
            factors[offset + 1] = (float) Math.exp(-waterDist * 0.42);
            factors[offset + 2] = (float) Math.exp(-waterDist * 0.16);
            factors[offset + 3] = (float) Math.exp(-waterDist * 0.09);
            factors[offset + 4] = 1.0F - (float) Math.exp(-waterDist * 0.22);
            float depth = Math.min(1.0F, waterDist / 9.0F);
            factors[offset + 5] = 0.86F * (1.0F - depth * depth * (3.0F - 2.0F * depth));
        }
        // 在水深吸收之前收窄浅滩底材的色差。保留光程和阴影带来的明暗变化。
        float blend = factors[offset + 5];
        rgb[0] += (0.23F * shade - rgb[0]) * blend;
        rgb[1] += (0.34F * shade - rgb[1]) * blend;
        rgb[2] += (0.41F * shade - rgb[2]) * blend;
        float scatter = factors[offset + 4];
        rgb[0] = rgb[0] * factors[offset + 1] + SRGB_TO_LINEAR[(water >> 16) & 255] * 0.55F * scatter;
        rgb[1] = rgb[1] * factors[offset + 2] + SRGB_TO_LINEAR[(water >> 8) & 255] * 0.55F * scatter;
        rgb[2] = rgb[2] * factors[offset + 3] + SRGB_TO_LINEAR[water & 255] * 0.55F * scatter;
    }

    float[] blockAlbedo(int stateId, int worldX, int worldZ, boolean hitTop) {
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
        this.albedo[0] = r;
        this.albedo[1] = g;
        this.albedo[2] = b;
        return this.albedo;
    }

    /// 次级射线看到的是受光的岩壁。亮度取实际方块光，色相来自灯具。用一个字节区分同材质的不同照明。
    int reflectedLight(int id, int x, int z) {
        if (!this.cave) return 0;
        ChunkMapData data = this.chunk(x >> 4, z >> 4).flat;
        int lx = x & 15, lz = z & 15;
        int light = Math.max(this.looks.emission(id), data.blockLightAt(lx, lz));
        if (light == 0) return 0;
        int tint = this.looks.lightTint(id);
        var lamp = data.caveLamp(lx, lz);
        if (!lamp.isAir()) {
            int source = Block.BLOCK_STATE_REGISTRY.getId(lamp);
            this.looks.ensure(source);
            tint = this.looks.lightTint(source);
        }
        return (tint << 4) | light;
    }

    private static final int[] REFLECTED_TINT = {
            0xFF8642, 0xFF4830, 0xFFDD43, 0x72FF59, 0x47EBFF, 0x407FFF, 0xBE62FF, 0xDFF8FF
    };

    float[] reflectedColor(int id, int x, int z, boolean top, int light) {
        float[] base = this.blockAlbedo(id, x, z, top);
        if (light == 0) return base;
        int tint = REFLECTED_TINT[light >> 4];
        float power = (light & 15) / 15.0F;
        power *= power;
        for (int i = 0; i < 3; i++) {
            float illumination = SRGB_TO_LINEAR[tint >> (16 - 8 * i) & 255];
            base[i] = Math.min(1, base[i] + (0.18F + 0.82F * base[i]) * illumination * power);
        }
        return base;
    }

    boolean reflects(int id) {
        byte kind = this.looks.kind(id);
        return kind == IsoBlockLooks.SOLID || (this.cave && kind == IsoBlockLooks.LAVA);
    }

    /// 朝向镜头的北岸至少显示一行侧面。用当前采样点到岸顶的投影距离判断上一行是否已命中岸壁，
    /// 不依赖瓦片内上一行的内容。仅当实际落差小于一行且整段被跳过时补绘。
    private int sampleBank(int x, int y, int z, float height, double localZ) {
        boolean north = false;
        if (localZ < 2 * TOP_PIXEL_WIDTH) {
            int id = this.stateIdAt(x, y, z - 1);
            if (id >= 0 && this.looks.kind(id) == IsoBlockLooks.SOLID && this.looks.topHeight(id) > height) {
                double rise = this.looks.topHeight(id) - height;
                double rows = (localZ * IsoProjection.SIN + rise * IsoProjection.COS) * IsoProjection.PIXELS_PER_UNIT;
                north = localZ < TOP_PIXEL_WIDTH;
                if (rows < 2 && !this.isSolid(x, y + 1, z - 1)) {
                    if (rows < 1) return id;
                    // 若上一行补了侧面，接触阴影随之顺延一行。
                    north = true;
                }
            }
        }
        int edges = 0;
        if (this.aboveFluid(x - 1, y, z, height)) edges |= 1;
        if (this.aboveFluid(x + 1, y, z, height)) edges |= 2;
        if (north || (localZ > 1 - TOP_PIXEL_WIDTH && this.aboveFluid(x, y, z + 1, height))) {
            edges = 4;
        }
        if (edges != 0) this.outSurfaceEdge = (FLUID_RIM_INK << 3) | edges;
        return -1;
    }

    private boolean aboveFluid(int x, int y, int z, float height) {
        int id = this.stateIdAt(x, y, z);
        return id >= 0 && this.looks.kind(id) == IsoBlockLooks.SOLID && this.looks.topHeight(id) > height;
    }

    /// 田内仅用微弱明暗表现平行的垄沟，田块外缘复用地形描边。邻接判断使用世界坐标。
    private float fieldShade(int x, int y, int z, double localZ) {
        int edges = 0;
        if (!this.isCrop(x - 1, y, z)) edges |= 1;
        if (!this.isCrop(x + 1, y, z)) edges |= 2;
        if (localZ < TOP_PIXEL_WIDTH && !this.isCrop(x, y, z - 1)) edges = 4;
        if (edges != 0) this.outSurfaceEdge = (7 << 3) | edges;
        return localZ < TOP_PIXEL_WIDTH ? 0.77F : 1.0F;
    }

    private boolean isCrop(int x, int y, int z) {
        int id = this.stateIdAt(x, y, z);
        return id >= 0 && this.looks.kind(id) == IsoBlockLooks.CROP;
    }

    /// 烘焙与时间无关的角落遮蔽、天光、朝向和高度。直射光在显示时统一计算。
    private float surfaceShade(int bx, int by, int bz, boolean hitTop, int id) {
        if (by == this.lastShadeY && bz == this.lastShadeZ && hitTop == this.lastShadeTop) {
            return this.lastShade;
        }
        int oy = hitTop ? by + 1 : by;
        int oz = hitTop ? bz : bz + 1;
        float occlusion = 1.0F;
        float sky = 1.0F;
        if (hitTop && this.aboveNeighbors(bx, oy, oz)) {
            this.aoCenter = 0;
        } else {
            occlusion -= CORNER_OCCLUSION * (1.0F - this.sampleOcclusion(bx, oy, oz, hitTop));
            // 电影级由半球采样单独遮蔽环境光，避免把天光遮蔽重复乘到直射光和反弹光上。
            if (this.cinematic == null && this.scene == null) sky = this.skyVisibility(bx, oy, oz);
        }
        float height = this.cave ? 1.0F : 1.0F + HEIGHT_SHADE * Math.clamp((by - 64) / 64.0F, -1.0F, 1.0F);
        float local = hitTop ? occlusion : occlusion * SIDE_DARKEN;
        if (this.smooth && this.looks.tint(id) == IsoBlockLooks.TINT_GRASS) {
            local = this.grassRelief(bx, by + 1, bz, id, local);
        }
        float shade = local * (1.0F - SKY_OCCLUSION * (1.0F - sky)) * height;
        this.lastShadeTop = hitTop;
        this.lastShadeY = by;
        this.lastShadeZ = bz;
        this.lastShade = shade;
        return shade;
    }

    /// 复用日照剖面估计草坡走向。坡上以较大范围的西北向晕渲取代部分逐格遮蔽，
    /// 平地保留原有阴影。只改变底色明暗，方块侧面、动态投影和拾取坐标保持独立。
    private float grassRelief(int x, int y, int z, int id, float local) {
        int radius = SLOPE_RADIUS;
        float west = this.grassRise(x - radius, y, z, id);
        float east = this.grassRise(x + radius, y, z, id);
        float north = this.grassRise(x, y, z - radius, id);
        float south = this.grassRise(x, y, z + radius, id);
        float dx = (east - west) / (2 * radius);
        float dz = (south - north) / (2 * radius);
        float slope = Math.min(1.0F, Math.abs(dx) + Math.abs(dz));
        float relief = Math.clamp(1.0F + 0.65F * dx + 0.55F * dz, 0.58F, 1.6F);
        return (local + (1.0F - local) * (0.65F * slope)) * relief;
    }

    /// 缺失列、屋顶和树冠不参与地形梯度，陡崖的影响限制在 45°。
    private float grassRise(int x, int y, int z, int id) {
        int column = x - this.tileU * WIDTH + SHADOW_REACH;
        float top = this.heightRow(z)[column];
        if (top == y || top != (int) top || this.stateIdAt(x, (int) top - 1, z) != id) return 0.0F;
        return Math.clamp(top - y, -SLOPE_RADIUS, SLOPE_RADIUS);
    }

    private void trackEmitter(int id) {
        int emission = this.looks.emission(id);
        if (emission > this.outEmission) {
            this.outEmission = emission;
            if (this.outTint == 0) this.outTint = this.looks.lightTint(id);
        }
    }

    private int blockLight(int x, int y, int z) {
        CachedChunk c = this.chunk(x >> 4, z >> 4);
        if (c == null) return 0;
        if (c.shell != null) return c.shell.blockLightAt(x, y, z);
        int h = c.flat.heightAt(x & 15, z & 15);
        return y == h + 1 ? c.flat.blockLightAt(x & 15, z & 15) : 0;
    }

    /// 沿真实光照的上升方向找最近的染色玻璃或光源，不额外模拟传播，不改变亮度和遮挡。
    /// 只为较亮区域追踪，亮度严格递增，最多走 8 格。优先取上方，保留吊灯的颜色。
    private int incidentTint(int x, int y, int z, int light) {
        if (light < 7) return 0;
        while (true) {
            if (this.cave) {
                CachedChunk c = this.chunk(x >> 4, z >> 4);
                if (c != null) {
                    var lamp = c.flat.caveLamp(x & 15, z & 15);
                    if (!lamp.isAir() && lamp.getLightEmission() >= light) {
                        int source = Block.BLOCK_STATE_REGISTRY.getId(lamp);
                        this.looks.ensure(source);
                        return this.looks.lightTint(source);
                    }
                }
            }
            int id = this.stateIdAt(x, y, z);
            if (id >= 0 && id != this.looks.airId) {
                this.looks.ensure(id);
                int tint = this.looks.lightTint(id);
                if (tint != 0 || this.looks.emission(id) >= light) return tint;
            }
            if (light == 15) return 0;
            int next;
            if ((next = this.blockLight(x, y + 1, z)) > light) y++;
            else if ((next = this.blockLight(x, y, z - 1)) > light) z--;
            else if ((next = this.blockLight(x, y, z + 1)) > light) z++;
            else if ((next = this.blockLight(x - 1, y, z)) > light) x--;
            else if ((next = this.blockLight(x + 1, y, z)) > light) x++;
            else if ((next = this.blockLight(x, y - 1, z)) > light) y--;
            else return 0;
            light = next;
        }
    }

    /// 切面没有直射阳光。洞口与室内按世界天光渐亮，深层地板保留最低可读亮度。
    private int caveLight(int x, double v) {
        int z = this.outSurfaceZ;
        ChunkMapData data = this.chunk(x >> 4, z >> 4).flat;
        int lx = x & 15;
        int lz = z & 15;
        int y = data.heightAt(lx, lz);
        int light = data.blockLightAt(lx, lz);
        int tint = this.outTint;
        var lamp = data.caveLamp(lx, lz);
        if (this.outTop && lamp.getLightEmission() > this.outEmission) {
            int id = Block.BLOCK_STATE_REGISTRY.getId(lamp);
            this.looks.ensure(id);
            this.outEmission = lamp.getLightEmission();
            tint = this.looks.lightTint(id);
        }
        if (tint == 0 && light >= 7) tint = this.incidentTint(x, y + 1, z, light);
        float shade = 1.0F + 0.52F * data.caveSky(lx, lz) / 15.0F;
        if (data.slice().fullCave() && data.caveFocus() != Integer.MAX_VALUE) {
            // 完整洞穴允许多层重叠。弱化远离行走面的高台和熔岩，避免把别层的亮斑看成脚边的路。
            float distance = Math.abs(y + 1 - data.caveFocus());
            float fade = Math.clamp((distance - 4) / 16, 0, 1);
            fade *= fade * (3 - 2 * fade);
            shade *= 1 - 0.68F * fade;
            light = Math.round(light * (1 - 0.58F * fade));
            this.outEmission = Math.round(this.outEmission * (1 - 0.58F * fade));
        } else if (this.lookup.shadeDepth() && !data.slice().fullCave() && this.outEmission == 0) {
            float depth = Math.clamp((data.slice().topY() - y - 3) / (float) data.slice().depth(), 0, 1);
            shade *= 1.0F - 0.62F * depth * (1.0F - light / 15.0F);
        }
        if (this.outTop && this.outEmission == 0) {
            // 截掉的岩壁仍在地板边缘留下接触阴影。窄道中间保持明亮，靠右下侧较深。
            double local = IsoProjection.zAt(v, this.outHitY) - z;
            boolean north = this.cutEdge(x, y, z - 1);
            boolean south = this.cutEdge(x, y, z + 1);
            if (north && local < TOP_PIXEL_WIDTH) shade *= 0.57F;
            if (south && local > 1 - TOP_PIXEL_WIDTH) shade *= 0.80F;
            int west = this.cutEdge(x - 1, y, z) ? 13 : 0;
            int east = this.cutEdge(x + 1, y, z) ? 10 : 0;
            if (west + east > 0) {
                int edges = (west > 0 ? 1 : 0) | (east > 0 ? 2 : 0);
                this.outSurfaceEdge = (9 << 3) | edges;
                this.outOcclusion = (Math.max(west, this.outOcclusion >> 4) << 4)
                        | Math.max(east, this.outOcclusion & 15);
            }
        } else if (!this.outTop) {
            int drop = Math.max(0, y - this.outSurfaceY);
            shade *= 0.68F / (1 + 0.68F * drop);
            light = Math.max(0, light - 2 - drop * 3);
        }
        this.outR *= shade;
        this.outG *= shade;
        this.outB *= shade;
        return (this.outEmission * 17 << 24) | ((light | (tint << 4) | (this.outTop ? 128 : 0)) << 16);
    }

    private boolean cutEdge(int x, int y, int z) {
        CachedChunk c = this.chunk(x >> 4, z >> 4);
        return c == null || c.flat.stateAt(x & 15, z & 15).state().isAir()
                || Math.abs(c.flat.heightAt(x & 15, z & 15) - y) > 4;
    }

    /// 东西方向各记录一个遮挡仰角。太阳沿 X 轴运行，时间变化只需比较角度，无需重烘焙。
    /// 水体以水面接收投影，侧面从朝向镜头的相邻列取样，避免自身遮挡。
    private int lightAt(int bx, int x) {
        int z = this.outSurfaceZ + (this.outTop ? 0 : 1);
        int emission = this.outEmission * 17 << 24;
        int face;
        if (this.outTop && z == this.lastLightZ && this.outHitY == this.lastLightY) {
            face = this.lastLight;
        } else {
            int sampleY = this.outSurfaceY + (this.outTop ? 1 : 0);
            int level = this.blockLight(bx, sampleY, z);
            int tint = this.incidentTint(bx, sampleY, z, level);
            int sun = this.sunlight(x, z);
            if (level > 0) sun &= 0xFFFF;
            face = sun | ((level | (tint << 4) | (this.outTop ? 128 : 0)) << 16);
            if (this.outTop) {
                this.lastLightZ = z;
                this.lastLightY = this.outHitY;
                this.lastLight = face;
            }
        }
        // 自发光优先于日照滤色。普通光源和玻璃投影互斥，共用 A 通道。
        if (emission != 0 && (face >>> 24) != 0) face &= 0x8FFFFF;
        if (this.outTint != 0 && (this.outEmission > 0 || (face & 0xF0000) != 0)) {
            face = (face & ~0x700000) | (this.outTint << 20);
        }
        return face | emission;
    }

    private float[] heightRow(int z) {
        int row = z - (this.firstChunkZ << 4);
        float[] heights = this.horizons[row];
        if (heights == null) {
            heights = new float[WIDTH + 2 * SHADOW_REACH];
            int startX = this.tileU * WIDTH - SHADOW_REACH;
            float highest = Float.NEGATIVE_INFINITY;
            for (int i = 0; i < heights.length; i++) {
                heights[i] = this.blockerHeight(startX + i, z, row, i);
                highest = Math.max(highest, heights[i]);
            }
            this.horizons[row] = heights;
            this.horizonMax[row] = highest;
        }
        return heights;
    }

    float columnTop(int x, int z) {
        return this.heightRow(z)[x - this.tileU * WIDTH + SHADOW_REACH];
    }

    /// 4×4 列共用的保守高度上界，包含倾斜光线在 Z 轴的偏移。
    float maximumTop(int x, int z, int radius, int spread) {
        int first = x - this.tileU * WIDTH + SHADOW_REACH - radius;
        int end = first + 2 * radius + 4;
        float highest = Float.NEGATIVE_INFINITY;
        for (int row = z - spread; row <= z + 3 + spread; row++) {
            float[] heights = this.heightRow(row);
            for (int i = first; i < end; i++) {
                highest = Math.max(highest, heights[i]);
            }
        }
        return highest;
    }

    private int sunlight(int x, int z) {
        int row = z - (this.firstChunkZ << 4);
        float[] heights = this.heightRow(z);
        int center = x + SHADOW_REACH;
        float y = this.outHitY + 0.01F;
        int[] filters = this.sunFilters[row];
        int filter = filters == null ? 0 : sunFilter(filters, center, y);
        if (this.scene != null || this.cinematic != null || this.horizonMax[row] <= y) return filter;
        int east = horizon(heights, center, 1, y);
        int west = horizon(heights, center, -1, y);
        return east | (west << 8) | filter;
    }

    /// 复用东西日照剖面，只有染色玻璃所在行才走此路径。取最近的同色玻璃带，
    /// 把太阳穿过它的仰角区间编码在 A 的两个半字节中，朝西时反序，跨天顶时取对称近似。
    static int sunFilter(int[] row, int center, float y) {
        int reach = Math.min(SKY_REACH, Math.min(center, row.length - center - 1));
        for (int distance = 0; distance <= reach; distance++) {
            int side = 1;
            int filter = row[center + distance];
            if (filter == 0 || (filter >> 3) + 1 <= y) {
                filter = row[center - distance];
                if (filter == 0 || (filter >> 3) + 1 <= y) continue;
                side = -1;
            }
            float rise = Math.max(0, (filter >> 3) - y);
            if (rise > SKY_REACH) continue;
            int far = distance;
            while (far < reach && row[center + (far + 1) * side] == filter) far++;
            int low = Math.round(15 * rise / (rise + far + 0.5F));
            int high = distance == 0 ? 15 : Math.min(14, Math.round(15 * (rise + 1) / (rise + distance + 0.5F)));
            low = Math.min(low, high - 1);
            int interval = side > 0 ? (low << 4) | high : (high << 4) | low;
            return (interval << 24) | ((filter & 7) << 20);
        }
        return 0;
    }

    /// 斜率 m 用 m/(1+m) 编码，近地平线和近天顶均有精度。255 表示头顶有遮挡。
    private static int horizon(float[] heights, int center, int step, float y) {
        if (heights[center] > y) {
            return 255;
        }
        float slope = 0.0F;
        for (int distance = 1; distance <= SHADOW_REACH; distance++) {
            float rise = heights[center + distance * step] - y;
            float run = distance - 0.5F;
            if (rise > slope * run) {
                slope = rise / run;
            }
        }
        return Math.min(254, Math.round(255.0F * slope / (1.0F + slope)));
    }

    private float blockerHeight(int x, int z, int row, int column) {
        CachedChunk c = this.chunk(x >> 4, z >> 4);
        if (c == null) {
            return Float.NEGATIVE_INFINITY;
        }
        int lx = x & 15;
        int lz = z & 15;
        int top = c.shell != null ? c.maxY : c.flat.heightAt(lx, lz);
        int floor = c.shell != null ? c.shell.floorY() : top - (this.cave ? 3 : 24);
        floor = Math.max(this.minY, floor);
        for (int y = Math.min(this.maxY - 1, top); y >= floor; y--) {
            int id = c.shell != null ? c.shell.stateIdAt(lx, y, lz, this.looks.airId)
                    : this.flatStateIdAt(c.flat, lx, y, lz);
            if (id == this.looks.airId) continue;
            byte kind = this.looks.kind(id);
            if (kind == IsoBlockLooks.SOLID || (this.cave && kind == IsoBlockLooks.LAVA)) {
                return y + this.looks.topHeight(id);
            }
            if (kind == IsoBlockLooks.TRANSLUCENT && this.looks.lightTint(id) != 0) {
                if (this.sunFilters[row] == null) this.sunFilters[row] = new int[WIDTH + 2 * SHADOW_REACH];
                this.sunFilters[row][column] = (y << 3) | this.looks.lightTint(id);
            }
        }
        return Float.NEGATIVE_INFINITY;
    }

    /// 天光的八格半径覆盖整个 AO 邻域。开阔顶面只看至多四个区块的高度上界。
    boolean aboveNeighbors(int x, int y, int z) {
        for (int cz = (z - SKY_REACH) >> 4; cz <= (z + SKY_REACH) >> 4; cz++) {
            for (int cx = (x - SKY_REACH) >> 4; cx <= (x + SKY_REACH) >> 4; cx++) {
                CachedChunk c = this.chunk(cx, cz);
                if (c != null && c.maxY >= y) return false;
            }
        }
        return true;
    }

    /// 在命中面的局部坐标中采样。U 向东，V 在顶面向南、侧面向上。
    /// 将八方向权重 (1 + du*u)(1 + dv*v) 展开，后续子像素只需插值。
    private float sampleOcclusion(int x, int y, int z, boolean top) {
        float west = this.directionOcclusion(x, y, z, top, -1, 0);
        float east = this.directionOcclusion(x, y, z, top, 1, 0);
        float low = this.directionOcclusion(x, y, z, top, 0, -1);
        float high = this.directionOcclusion(x, y, z, top, 0, 1);
        float lowWest = this.directionOcclusion(x, y, z, top, -1, -1) * AO_DIAGONAL;
        float lowEast = this.directionOcclusion(x, y, z, top, 1, -1) * AO_DIAGONAL;
        float highWest = this.directionOcclusion(x, y, z, top, -1, 1) * AO_DIAGONAL;
        float highEast = this.directionOcclusion(x, y, z, top, 1, 1) * AO_DIAGONAL;
        this.aoCenter = west + east + low + high + lowWest + lowEast + highWest + highEast;
        this.aoU = east - west + lowEast - lowWest + highEast - highWest;
        this.aoV = high - low + highEast + highWest - lowEast - lowWest;
        this.aoUV = highEast - highWest - lowEast + lowWest;

        // 保留少量紧贴方块的底色遮蔽，只有直接相邻的实体才会返回 1。
        int neighbors = (west == 1 ? 1 : 0) + (east == 1 ? 1 : 0) + (low == 1 ? 1 : 0) + (high == 1 ? 1 : 0);
        return AO_LEVELS[Math.max(0, 3 - neighbors)];
    }

    /// 同方向只保留最强遮挡。依权重从大到小检查，近处实心墙后方无需再查。
    private float directionOcclusion(int x, int y, int z, boolean top, int du, int dv) {
        int dy = top ? 0 : dv;
        int dz = top ? dv : 0;
        int ny = top ? 1 : 0;
        int nz = top ? 0 : 1;
        x += du;
        y += dy;
        z += dz;
        if (this.isSolid(x, y, z)) return 1.0F;
        if (this.isSolid(x, y + ny, z + nz) || this.isSolid(x, y + 2 * ny, z + 2 * nz)) return 0.70F;
        x += du;
        y += dy;
        z += dz;
        if (this.isSolid(x, y + ny, z + nz) || this.isSolid(x, y + 2 * ny, z + 2 * nz)) return 0.47F;
        boolean step = this.isSolid(x, y, z);
        x += du;
        y += dy;
        z += dz;
        if (this.isSolid(x, y + ny, z + nz) || this.isSolid(x, y + 2 * ny, z + 2 * nz)) return 0.20F;
        if (step) return 0.18F;
        return this.isSolid(x, y, z) ? 0.05F : 0;
    }

    /// 两端各 4 位，最大遮蔽 1/3。横向插值在着色器完成，无须增加纹理宽度。
    private int packOcclusion(float localV, float transmittance) {
        if (this.aoCenter == 0) return 0;
        float v = (localV - 0.5F) * AO_GRADIENT;
        float center = this.aoCenter + v * this.aoV;
        float half = (this.aoU + v * this.aoUV) * (0.5F * AO_GRADIENT);
        float scale = AO_STRENGTH * 45.0F * transmittance;
        int left = Math.min(15, Math.round((center - half) * scale));
        int right = Math.min(15, Math.round((center + half) * scale));
        return (left << 4) | right;
    }

    private float skyVisibility(int ox, int oy, int oz) {
        int open = 0;
        // 5 方向简化天空可见度探测（正上 + 4 斜上），兼顾质量与 CPU 速度。
        for (int[] d : SKY_DIRECTIONS) {
            boolean blocked = false;
            for (int step = 1; step <= SKY_REACH; step++) {
                if (this.isSolid(ox + d[0] * step, oy + step, oz + d[1] * step)) {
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
        // 共用日照高度行，开阔地及树冠上方无需反复查询壳层；树下和挑檐下仍按实际体素判断。
        float top = this.heightRow(z)[x - this.tileU * WIDTH + SHADOW_REACH];
        if (top <= y) return false;
        if (top <= y + 1) return true;
        int id = this.stateIdAt(x, y, z);
        return id >= 0 && id != this.looks.airId && this.looks.kind(id) == IsoBlockLooks.SOLID;
    }

    int stateIdAt(int x, int y, int z) {
        if (y < this.minY || y >= this.maxY) {
            return this.looks.airId;
        }
        CachedChunk c = this.chunk(x >> 4, z >> 4);
        if (c == null) {
            return -1;
        }
        if (y > c.maxY) return this.looks.airId;
        int lx = x & 15;
        int lz = z & 15;
        if (c.shell != null) {
            return c.shell.stateIdAt(lx, y, lz, this.looks.airId);
        }
        return this.flatStateIdAt(c.flat, lx, y, lz);
    }

    /// 2D 回退模式：从 ChunkMapData 的地表高度向下挤出。
    private int flatStateIdAt(ChunkMapData flat, int lx, int y, int lz) {
        int h = flat.heightAt(lx, lz);
        if (y > h || y < h - 24) {
            return this.looks.airId;
        }
        ChunkMapData.PixelState pixel = flat.stateAt(lx, lz);
        if (pixel.state().isAir()) {
            return this.looks.airId;
        }
        if (this.cave && y < h) {
            // 剖面最多保留三格真实支撑，薄桥下方留空。水底与玻璃底材只参与本层透射。
            int thickness = Math.max(flat.caveThickness(lx, lz), Math.min(3, pixel.layerDepth()));
            if (h - y > thickness || y < flat.slice().scanBottom(this.minY)) return this.looks.airId;
        }
        if (pixel.layerDepth() > 0 && y <= h - pixel.layerDepth()) {
            if (pixel.groundState().isAir() && pixel.fluidDepth() > 0) {
                return Block.BLOCK_STATE_REGISTRY.getId(Blocks.STONE.defaultBlockState());
            }
            return Block.BLOCK_STATE_REGISTRY.getId(pixel.groundState());
        }
        return Block.BLOCK_STATE_REGISTRY.getId(pixel.state());
    }

    int[] biomeTints(int worldX, int worldZ) {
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
        if (biomeId != this.lastBiomeId) {
            this.lastBiomeId = biomeId;
            this.lastTints = this.biomeTintCache.computeIfAbsent(biomeId, this::resolveBiomeTints);
        }
        return this.lastTints;
    }

    private int[] resolveBiomeTints(String biomeId) {
        int grass = 0x91BD59;
        int foliage = 0x77AB2F;
        int dryFoliage = 0xA5864D;
        int water = 0x3F76E4;
        Registry<Biome> registry = this.lookup.biomes();
        if (registry != null) {
            ResourceLocation id = ResourceLocation.tryParse(biomeId);
            if (id != null) {
                Holder<Biome> holder = registry.getHolder(id).orElse(null);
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
        int index = (cz - this.firstChunkZ) * this.chunkColumns + cx - this.firstChunkX;
        CachedChunk cached = this.chunkCache[index];
        if (cached != null) {
            return cached == MISSING ? null : cached;
        }
        IsoChunkShell shell = this.lookup.isoChunk(cx, cz);
        CachedChunk result = null;
        if (shell != null && !shell.isEmpty()) {
            result = new CachedChunk(shell, null, shell.maxY());
        } else {
            ChunkMapData flat = this.lookup.flatChunk(cx, cz);
            if (flat != null) {
                var range = flat.visibleHeights();
                if (!range.empty()) result = new CachedChunk(null, flat, range.top());
            }
        }
        this.chunkCache[index] = result == null ? MISSING : result;
        return result;
    }

    private static int gradeToAbgr(float r, float g, float b, int marker) {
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
        return IsoTileImage.abgr(marker, sr, sg, sb);
    }

    private static void applyOutlines(int[] pixels, float[] depths, float[] thicknesses, boolean[] soil) {
        for (int y = 0; y < HEIGHT; y++) {
            for (int x = 0; x < WIDTH; x++) {
                int i = y * WIDTH + x;
                float here = depths[i];
                if (Float.isNaN(here)) {
                    continue;
                }
                float left = x > 0 ? edgeStrength(depths, soil, i, i - 1) : 0;
                float right = x + 1 < WIDTH ? edgeStrength(depths, soil, i, i + 1) : 0;
                float top = y > 0 ? edgeStrength(depths, soil, i, i - WIDTH) : 0;
                float bottom = y + 1 < HEIGHT ? edgeStrength(depths, soil, i, i + WIDTH) : 0;
                float vertical = Math.max(top, bottom);
                float strength = Math.max(vertical, Math.max(left, right));
                if (strength == 0) continue;
                // 每像素只存一档强度，转角处优先保留较深的轮廓。左右描边只占 1/4 格。
                int edges = vertical == strength ? 4 : (left == strength ? 1 : 0) | (right == strength ? 2 : 0);
                float fade = (float) Math.exp(-thicknesses[i] / OUTLINE_DEPTH_FADE);
                int marker = pixels[i] >>> 24;
                int ink = Math.round(OUTLINE * strength * fade * 31);
                // 水下地形的轮廓不能擦掉液面的接触边。农田等其他描边保持原有优先级。
                if ((marker & 127) >> 3 == FLUID_RIM_INK) {
                    edges |= marker & 7;
                    ink = Math.max(ink, FLUID_RIM_INK);
                }
                if (ink > 0) {
                    int flags = marker == 255 ? 0 : marker & SPECIAL_LIGHT;
                    pixels[i] = (pixels[i] & 0xFFFFFF) | ((flags | (ink << 3) | edges) << 24);
                }
            }
        }
    }

    /// 只淡化连续草坡上的小落差，保留陡崖、建筑和树冠的剪影。
    private static float edgeStrength(float[] depths, boolean[] soil, int here, int neighbor) {
        float gap = depths[here] - depths[neighbor];
        if (Float.isNaN(gap) || gap <= OUTLINE_DEPTH) return 0.0F;
        if (!soil[here] || !soil[neighbor]) return 1.0F;
        return Math.min(1.0F, (gap - OUTLINE_DEPTH) / 4.0F);
    }

    private record CachedChunk(@Nullable IsoChunkShell shell, @Nullable ChunkMapData flat, int maxY) {
    }
}
