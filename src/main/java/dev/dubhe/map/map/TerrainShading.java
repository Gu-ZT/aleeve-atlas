package dev.dubhe.map.map;

import dev.dubhe.map.iso.IsoBlockLooks;
import net.minecraft.util.FastColor;
import net.minecraft.util.Mth;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.biome.Biome;
import net.minecraft.world.level.biome.BiomeSpecialEffects;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.LeavesBlock;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.material.MapColor;
import org.jspecify.annotations.Nullable;

import java.util.Arrays;
import java.util.List;
import java.util.Objects;

/// 正射地图的材质与光照。只读采样快照，所有偏移以世界方块为单位，缩放和拖动不会改变光向。
final class TerrainShading {
    private static final int SIZE = ChunkMapData.SIZE;
    private static final int RADIUS = 6;
    private static final int WIDTH = SIZE + 2 * RADIUS;
    private static final int MISSING = Integer.MIN_VALUE;
    private final IsoBlockLooks looks = IsoBlockLooks.get();
    private final int[] heights = new int[WIDTH * WIDTH];
    private final int[] depths = new int[WIDTH * WIDTH];
    private final int[] waterTints = new int[WIDTH * WIDTH];
    private static final int[] WATER_OFFSETS = {
            -1, 1, -WIDTH, WIDTH, -WIDTH - 1, -WIDTH + 1, WIDTH - 1, WIDTH + 1,
            -3, 3, -3 * WIDTH, 3 * WIDTH
    };
    private int[] bases = new int[32];
    private Biome[] grassModifiers = new Biome[32];

    void prepare(ChunkMapData data, Level level, ChunkColorizer.Neighbors neighbors) {
        List<ChunkMapData.PixelState> palette = data.palette();
        if (this.bases.length < palette.size()) {
            this.bases = new int[palette.size()];
            this.grassModifiers = new Biome[palette.size()];
        }
        Arrays.fill(this.grassModifiers, null);
        for (int i = 0; i < palette.size(); i++) {
            this.bases[i] = this.baseColor(palette.get(i), level, i);
        }

        // 空列和未探索边界不参与高差。不能把洞穴的扫描下界当成地板。
        Arrays.fill(this.heights, MISSING);
        Arrays.fill(this.depths, 0);
        String lastBiome = null;
        int water = 0x3F76E4;
        for (int dz = -1; dz <= 1; dz++) {
            for (int dx = -1; dx <= 1; dx++) {
                ChunkMapData chunk = dx == 0 && dz == 0 ? data
                        : neighbors.get(data.chunkX() + dx, data.chunkZ() + dz);
                if (chunk == null || !chunk.slice().sameLayer(data.slice())) continue;
                chunk = chunk.renderView();
                int left = dx * SIZE + RADIUS;
                int top = dz * SIZE + RADIUS;
                int start = Math.max(0, -left);
                int end = Math.min(SIZE, WIDTH - left);
                for (int z = Math.max(0, -top); z < Math.min(SIZE, WIDTH - top); z++) {
                    int dest = (top + z) * WIDTH + left;
                    for (int x = start; x < end; x++) {
                        if (chunk.paletteIndexAt(z * SIZE + x) == 0) continue;
                        int i = dest + x;
                        this.heights[i] = chunk.heightAt(x, z);
                        var pixel = chunk.stateAt(x, z);
                        if (!isWater(pixel)) continue;
                        if (!Objects.equals(pixel.biomeId(), lastBiome)) {
                            lastBiome = pixel.biomeId();
                            var biome = ChunkColorizer.resolveBiome(level, lastBiome);
                            water = biome == null ? 0x3F76E4 : biome.value().getWaterColor();
                        }
                        this.waterTints[i] = water;
                        this.depths[i] = Math.max(1, pixel.fluidDepth());
                    }
                }
            }
        }
    }

    private static boolean isWater(ChunkMapData.PixelState pixel) {
        return pixel.mapColor() == MapColor.WATER
                || pixel.vanillaMapColor() == MapColor.WATER && !pixel.state().getFluidState().isEmpty();
    }

    private int baseColor(ChunkMapData.PixelState pixel, Level level, int index) {
        var material = ChunkColorizer.materialOf(pixel);
        if (pixel.mapColor() == MapColor.NONE && pixel.vanillaMapColor() == MapColor.NONE && material == null) {
            return MapPalette.TRANSPARENT;
        }
        var holder = ChunkColorizer.resolveBiome(level, pixel.biomeId());
        Biome biome = holder == null ? null : holder.value();
        if (isWater(pixel)) {
            return pixel.groundMapColor() == MapColor.NONE ? 0xFF828C8B
                    : this.texture(pixel.groundState(), pixel.groundMapColor(), biome);
        }
        int top = this.texture(pixel.state(), pixel.mapColor(), biome);
        // 沼泽等群系按实际世界坐标变化，不能直接复用同一个色板项的草色。
        if (biome != null && pixel.state().is(Blocks.GRASS_BLOCK)
                && biome.getModifiedSpecialEffects().getGrassColorModifier() != BiomeSpecialEffects.GrassColorModifier.NONE) {
            this.grassModifiers[index] = biome;
        }
        if (material != null) {
            if (pixel.groundMapColor() == MapColor.NONE) return top;
            int ground = this.texture(pixel.groundState(), pixel.groundMapColor(), biome);
            return FastColor.ARGB32.lerp(material.opacity(pixel.layerDepth()), ground, top);
        }
        // 草径与稀树草原的亮度十分接近，保留道路连续性。
        if (pixel.state().is(Blocks.DIRT_PATH)) return scaleRgb(top, 1.33F, 1.28F, 1.37F);
        return top;
    }

    /// 复用立体地图的方块顶面均色。带颜色的纹理与未染色部分分开合成，保留花瓣、固定色树叶等细节。
    private int texture(BlockState state, MapColor fallback, @Nullable Biome biome) {
        return this.texture(state, fallback, biome, 0, 0);
    }

    private int texture(BlockState state, MapColor fallback, @Nullable Biome biome, int x, int z) {
        int id = Block.BLOCK_STATE_REGISTRY.getId(state);
        if (this.looks.kind(id) == IsoBlockLooks.AIR) return 0xFF000000 | fallback.col;
        int base = 0xFF000000 | this.looks.top(id);
        float weight = this.looks.topTintWeight(id);
        if (weight <= 0.0F) return base;
        int tint = this.looks.constantTint(id);
        if (tint < 0) {
            tint = switch (this.looks.tint(id)) {
                case IsoBlockLooks.TINT_GRASS -> biome == null ? 0x91BD59 : biome.getGrassColor(x, z);
                case IsoBlockLooks.TINT_FOLIAGE -> biome == null ? 0x77AB2F : biome.getFoliageColor();
                case IsoBlockLooks.TINT_DRY_FOLIAGE -> 0xA5864D;
                case IsoBlockLooks.TINT_WATER -> biome == null ? 0x3F76E4 : biome.getWaterColor();
                default -> 0xFFFFFF;
            };
        }
        int dyed = 0xFF000000 | FastColor.ARGB32.multiply(this.looks.topTinted(id), tint);
        // 顶面灰度贴图原本还会接受游戏中的天光，俯视图中补偿植被的曝光。
        if (this.looks.tint(id) == IsoBlockLooks.TINT_GRASS) dyed = scaleRgb(dyed, 1.19F, 1.22F, 1.26F);
        else if (this.looks.foliage(id) && tint != 0xFFFFFF) dyed = scaleRgb(dyed, 1.18F);
        return FastColor.ARGB32.lerp(weight, base, dyed);
    }

    /// 浅水透出底材，红光先衰减，深水逐渐收敛到群系水色。连续过渡避免棋盘和固定深度的分界线。
    static int waterColor(int water, int ground, float depth) {
        float d = Math.max(0, depth - 1);
        float transmission = 1.0F / (1.0F + 0.095F * d + 0.002F * d * d);
        float r = 8 + FastColor.ARGB32.red(water) * 0.34F + FastColor.ARGB32.red(ground) * 0.37F * transmission * transmission;
        float g = 8 + FastColor.ARGB32.green(water) * 0.43F + (19 + FastColor.ARGB32.green(ground) * 0.36F) * transmission;
        float b = 11 + FastColor.ARGB32.blue(water) * 0.47F + (22 + FastColor.ARGB32.blue(ground) * 0.26F) * transmission;
        return rgb(r, g, b);
    }

    /// 只在相连水面内混合颜色，岸线仍逐格精确。近处水深决定透光率，海床坡向在深水中逐渐淡出。
    private int waterSurface(int i, int ground) {
        int tint = this.waterTints[i];
        int r = FastColor.ARGB32.red(tint) * 3, g = FastColor.ARGB32.green(tint) * 3, b = FastColor.ARGB32.blue(tint) * 3;
        int depth = this.depths[i];
        int sum = depth * 8;
        int count = 3;
        for (int offset : WATER_OFFSETS) {
            int j = i + offset;
            if (this.depths[j] == 0 || this.heights[j] != this.heights[i]) continue;
            int neighbor = this.waterTints[j];
            r += FastColor.ARGB32.red(neighbor);
            g += FastColor.ARGB32.green(neighbor);
            b += FastColor.ARGB32.blue(neighbor);
            sum += this.depths[j];
            count++;
        }
        int water = (r / count) << 16 | (g / count) << 8 | b / count;
        int color = waterColor(water, ground, (float) sum / (count + 5));
        int slope = this.bedDepth(i - 1, depth) + this.bedDepth(i - WIDTH, depth)
                - this.bedDepth(i + 1, depth) - this.bedDepth(i + WIDTH, depth);
        return scaleRgb(color, 1.0F + 0.046F * Math.clamp(slope, -3, 3) / (1 + 0.05F * depth));
    }

    private int bedDepth(int i, int fallback) {
        return this.heights[i] == MISSING ? fallback : this.depths[i];
    }

    int colorAt(ChunkMapData data, int x, int z) {
        int paletteIndex = data.paletteIndexAt(z * SIZE + x);
        int color = this.bases[paletteIndex];
        if (color == MapPalette.TRANSPARENT) return color;
        var pixel = data.stateAt(x, z);
        if (pixel.state().getLightEmission() > 0) return color;
        int i = (z + RADIUS) * WIDTH + x + RADIUS;
        int h = data.heightAt(x, z);
        float light = this.relief(i, h, data.slice().cave());
        int worldX = data.chunkX() * SIZE + x;
        int worldZ = data.chunkZ() * SIZE + z;
        if (this.grassModifiers[paletteIndex] != null) {
            color = this.texture(pixel.state(), pixel.mapColor(), this.grassModifiers[paletteIndex], worldX, worldZ);
        }
        if (this.depths[i] > 0) {
            color = this.waterSurface(i, color);
            light *= 0.53F;
        } else if (pixel.state().getBlock() instanceof LeavesBlock) {
            // 叶簇的细微亮度变化固定在世界坐标，平移和缩放不会闪动。
            light += ((Mth.getSeed(worldX, h, worldZ) & 255) - 127.5F) * 0.00048F;
        }
        float shade = Math.max(0.0F, -light);
        float gain = 1.055F + light;
        // 冷色天光填充背阴，暖色高光压缩到白点附近，雪和浅沙仍可分辨台阶。
        int lit = rgb(FastColor.ARGB32.red(color) * (gain - shade * 0.12F),
                FastColor.ARGB32.green(color) * gain, FastColor.ARGB32.blue(color) * (gain + shade * 0.19F) + 12 * shade);
        return ChunkColorizer.caveShade(data, pixel, h, lit);
    }

    private float relief(int i, int h, boolean cave) {
        int w = this.delta(i - 1, h);
        int n = this.delta(i - WIDTH, h);
        int e = this.delta(i + 1, h);
        int s = this.delta(i + WIDTH, h);
        // 一格的迎光边和三格的坡向叠加，悬崖的高差限幅，避免树冠周围产生白边。
        float slope = 0.66F * (bounded(e) - bounded(w)) + bounded(s) - bounded(n);
        float broad = 0.66F * (this.delta(i + 3, h) - this.delta(i - 3, h))
                + this.delta(i + 3 * WIDTH, h) - this.delta(i - 3 * WIDTH, h);
        float diffuse = 0.103F * slope + 0.014F * Math.clamp(broad, -6, 6);
        float contact = 0.072F * (rise(w) + rise(n) + rise(e) + rise(s));
        if (cave) return Math.max(-0.27F, diffuse * 0.55F - contact);
        float crest = 0.038F * Math.min(2, rise(-w) + rise(-n) + rise(-e) + rise(-s));
        // 从西北方沿光线看地平线。远处遮挡的半影更宽，两侧采样减弱阶梯锯齿。
        float near = Math.max(this.delta(i - WIDTH - 1, h), (w + n) * 0.5F);
        float middle = (this.delta(i - 3 * WIDTH - 2, h) + this.delta(i - 3 * WIDTH - 1, h)) * 0.5F;
        float far = (this.delta(i - 6 * WIDTH - 4, h) + this.delta(i - 6 * WIDTH - 3, h)) * 0.5F;
        float shadow = Math.max((near - 1.0F) * 0.48F, Math.max((middle - 2.1F) * 0.34F, (far - 4.2F) * 0.23F));
        return Math.clamp(diffuse + crest - contact - 0.23F * Math.clamp(shadow, 0.0F, 1.0F), -0.49F, 0.24F);
    }

    private int delta(int index, int height) {
        int neighbor = this.heights[index];
        return neighbor == MISSING ? 0 : neighbor - height;
    }

    private static int bounded(int delta) {
        return Math.clamp(delta, -1, 1);
    }

    private static int rise(int delta) {
        return Math.clamp(delta, 0, 2);
    }

    private static int scaleRgb(int color, float scale) {
        return scaleRgb(color, scale, scale, scale);
    }

    private static int scaleRgb(int color, float sr, float sg, float sb) {
        return FastColor.ARGB32.color(
                FastColor.ARGB32.alpha(color),
                Math.clamp((int) (FastColor.ARGB32.red(color) * sr), 0, 255),
                Math.clamp((int) (FastColor.ARGB32.green(color) * sg), 0, 255),
                Math.clamp((int) (FastColor.ARGB32.blue(color) * sb), 0, 255));
    }

    private static int rgb(float r, float g, float b) {
        return 0xFF000000 | channel(r) << 16 | channel(g) << 8 | channel(b);
    }

    private static int channel(float value) {
        float mapped = value <= 216 ? value : 216 + 39 * (value - 216) / (value - 177);
        return Math.clamp(Math.round(mapped), 0, 255);
    }
}
