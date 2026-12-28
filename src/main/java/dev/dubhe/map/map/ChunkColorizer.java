package dev.dubhe.map.map;

import dev.dubhe.map.config.AtlasClientConfigs;
import dev.dubhe.map.config.MapColorScheme;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Holder;
import net.minecraft.core.Registry;
import net.minecraft.core.RegistryAccess;
import net.minecraft.core.registries.Registries;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.util.FastColor;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.biome.Biome;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.material.Fluids;
import net.minecraft.world.level.material.MapColor;
import org.jspecify.annotations.Nullable;

import java.lang.ref.WeakReference;
import java.util.Arrays;
import java.util.List;
import java.util.Optional;
import java.util.concurrent.ConcurrentHashMap;

/// 按当前配色方案把方块状态色板解析为地图像素颜色。
public final class ChunkColorizer {
    // 普通像素要么全透明 (0)，要么不透明。此值标记必须按坐标计算群系色的植被。
    private static final int BIOME_DEPENDENT = 1;
    private static volatile BiomeLookupCache biomeCache;

    private record BiomeLookupCache(WeakReference<RegistryAccess> accessRef,
            Registry<Biome> registry,
            ConcurrentHashMap<String, Optional<Holder<Biome>>> entries) {
    }

    @FunctionalInterface
    public interface Neighbors {
        @Nullable ChunkMapData get(int chunkX, int chunkZ);
    }

    private final int[] colors = new int[ChunkMapData.PIXELS];
    private final BlockPos.MutableBlockPos cursor = new BlockPos.MutableBlockPos();
    private TerrainShading terrain;

    /// 每个绘制任务独占一个实例。返回的纹理像素复用到下一次调用，远景只计算实际会读取的样点。
    /// 地形本身不透明，用 A = 255 - 8 × 方块光保存亮度，缩小时可与 RGB 一同取平均。
    /// 透明列、网格和洞穴背景的 A 不超过 128，保留普通透明度。解码见 flatTerrain。
    public int[] render(ChunkMapData data, MapColorScheme scheme, Level level, Neighbors neighbors, int step) {
        data = data.renderView();
        if (scheme == MapColorScheme.TERRAIN) {
            if (this.terrain == null) this.terrain = new TerrainShading();
            this.terrain.prepare(data, level, neighbors);
        }
        int[] shadows = lighting(data, scheme);
        for (int z = step / 2; z < ChunkMapData.SIZE; z += step) {
            for (int x = step / 2; x < ChunkMapData.SIZE; x += step) {
                int i = z * ChunkMapData.SIZE + x;
                int color = scheme == MapColorScheme.TERRAIN
                        ? this.terrain.colorAt(data, x, z)
                        : surfaceColor(data, x, z, scheme, level, this.cursor, shadows == null ? 0 : shadows[i]);
                int light = Math.max(data.blockLightAt(x, z), data.stateAt(x, z).state().getLightEmission());
                this.colors[i] = color == MapPalette.TRANSPARENT ? color : FastColor.ARGB32.color(255 - 8 * light, color);
            }
        }
        return this.colors;
    }

    /// 计算区块阴影；原版配色无需阴影数组。
    public static int[] lighting(ChunkMapData data, MapColorScheme scheme) {
        return scheme == MapColorScheme.BIOME_SHADE
                ? BiomeShadePalette.computeLighting(data.renderView().heights()) : null;
    }

    /// 解析一个像素；阴影值仅在群系配色方案下使用。
    public static int colorAt(ChunkMapData data, int localX, int localZ,
            MapColorScheme scheme, Level level, BlockPos.MutableBlockPos cursor, int shadow) {
        data = data.renderView();
        if (scheme == MapColorScheme.TERRAIN) {
            TerrainShading terrain = new TerrainShading();
            terrain.prepare(data, level, (x, z) -> null);
            return terrain.colorAt(data, localX, localZ);
        }
        return surfaceColor(data, localX, localZ, scheme, level, cursor, shadow);
    }

    private static int surfaceColor(ChunkMapData data, int localX, int localZ,
            MapColorScheme scheme, Level level, BlockPos.MutableBlockPos cursor, int shadow) {
        ChunkMapData.PixelState pixel = data.stateAt(localX, localZ);
        if (pixel.mapColor() == MapColor.NONE && pixel.vanillaMapColor() == MapColor.NONE && materialOf(pixel) == null) {
            return MapPalette.TRANSPARENT;
        }
        int height = data.heightAt(localX, localZ);
        int worldX = data.chunkX() * ChunkMapData.SIZE + localX;
        int worldZ = data.chunkZ() * ChunkMapData.SIZE + localZ;
        if (scheme == MapColorScheme.BIOME_SHADE) {
            if (level == null || cursor == null) {
                throw new IllegalArgumentException("Biome shading requires a level and cursor");
            }
            MapTranslucency material = materialOf(pixel);
            if (material != null) {
                cursor.set(worldX, height - pixel.layerDepth(), worldZ);
                int color = translucentColor(pixel, material, worldX, worldZ,
                        resolveBiome(level, pixel.biomeId()), cursor);
                return caveShade(data, pixel, height, BiomeShadePalette.applyShadow(color, shadow));
            }
            return caveShade(data, pixel, height, biomeColor(pixel, height, worldX, worldZ, level, cursor, shadow));
        }
        int referenceHeight = localZ == 0 ? height : data.heightAt(localX, localZ - 1);
        MapColor.Brightness brightness = pixel.vanillaMapColor() == MapColor.WATER && materialOf(pixel) == null
                ? MapPalette.brightnessForWater(pixel.fluidDepth(), worldX, worldZ)
                : MapPalette.brightnessForTerrain(height, referenceHeight, worldX, worldZ);
        int baseColor = data.vanillaColorAt(localX, localZ, brightness);
        if (baseColor == BIOME_DEPENDENT) {
            Holder<Biome> biome = resolveBiome(level, pixel.biomeId());
            MapTranslucency material = materialOf(pixel);
            int rgb = material == null
                    ? BiomeShadePalette.vanillaVegetationColor(pixel.state(), worldX, worldZ, biome)
                    : translucentColor(pixel, material, worldX, worldZ, biome, null) & 0xFFFFFF;
            baseColor = rgb >= 0 ? MapPalette.colorOfRgb(rgb, brightness)
                    : MapPalette.colorOf(pixel.vanillaMapColor(), brightness);
        }
        return caveShade(data, pixel, height, baseColor);
    }

    static int[] vanillaPalette(List<ChunkMapData.PixelState> palette) {
        int[] colors = new int[palette.size() * 4];
        for (int i = 0; i < palette.size(); i++) {
            var pixel = palette.get(i);
            MapTranslucency material = materialOf(pixel);
            var ground = material == null ? pixel.state() : pixel.groundState();
            if (BiomeShadePalette.vanillaVegetationColor(ground, 0, 0) >= 0) {
                Arrays.fill(colors, i * 4, i * 4 + 4, BIOME_DEPENDENT);
                continue;
            }
            int rgb = material == null ? -1 : translucentColor(pixel, material, 0, 0, null, null) & 0xFFFFFF;
            for (int b = 0; b < 4; b++) {
                var brightness = MapColor.Brightness.byId(b);
                colors[i * 4 + b] = rgb < 0 ? MapPalette.colorOf(pixel.vanillaMapColor(), brightness)
                        : MapPalette.colorOfRgb(rgb, brightness);
            }
        }
        return colors;
    }

    static @Nullable MapTranslucency materialOf(ChunkMapData.PixelState pixel) {
        return pixel.layerDepth() > 0 && pixel.state().getFluidState().isEmpty()
                ? MapTranslucency.of(pixel.state()) : null;
    }

    private static int translucentColor(ChunkMapData.PixelState pixel, MapTranslucency material,
            int worldX, int worldZ, @Nullable Holder<Biome> biome, @Nullable BlockPos cursor) {
        // 无色玻璃没有原版地图色，使用与立体地图相同的浅青色。
        int cover = pixel.mapColor() == MapColor.NONE ? 0xB0D6DB : pixel.mapColor().col;
        int color = 0xFF000000 | cover;
        if (pixel.groundMapColor() == MapColor.NONE) return color;
        int ground = 0xFF000000 | pixel.groundMapColor().col;
        if (cursor != null && biome != null) {
            ground = BiomeShadePalette.colorWithBiome(ground, pixel.groundState(), biome, cursor);
        } else {
            int vegetation = BiomeShadePalette.vanillaVegetationColor(pixel.groundState(), worldX, worldZ, biome);
            if (vegetation >= 0) ground = 0xFF000000 | vegetation;
        }
        return FastColor.ARGB32.lerp(material.opacity(pixel.layerDepth()), ground, color);
    }

    static Holder<Biome> resolveBiome(Level level, String biomeId) {
        if (level == null || biomeId == null || biomeId.isEmpty()) {
            return null;
        }
        RegistryAccess access = level.registryAccess();
        BiomeLookupCache cache = biomeCache;
        if (cache == null || cache.accessRef().get() != access) {
            cache = new BiomeLookupCache(new WeakReference<>(access),
                    access.registryOrThrow(Registries.BIOME), new ConcurrentHashMap<>());
            biomeCache = cache;
        }
        Registry<Biome> registry = cache.registry();
        return cache.entries().computeIfAbsent(biomeId, key -> {
            ResourceLocation id = ResourceLocation.tryParse(key);
            if (id == null) {
                return Optional.empty();
            }
            return registry.getHolder(id).map(holder -> (Holder<Biome>) holder);
        }).orElse(null);
    }

    static int caveShade(ChunkMapData data, ChunkMapData.PixelState pixel, int height, int color) {
        MapSlice slice = data.slice();
        if (!slice.cave() || slice.fullCave() || !AtlasClientConfigs.CONFIG.caves.depthShading
                || pixel.state().getLightEmission() > 0) return color;
        float light = 1.0F - 0.65F * Math.clamp((slice.topY() - height) / (float) slice.depth(), 0.0F, 1.0F);
        return (color & 0xFF000000) | ((int) (((color >> 16) & 255) * light) << 16)
                | ((int) (((color >> 8) & 255) * light) << 8) | (int) ((color & 255) * light);
    }

    private static int biomeColor(ChunkMapData.PixelState pixel,
            int height, int worldX, int worldZ, Level level,
            BlockPos.MutableBlockPos cursor, int shadow) {
        Holder<Biome> biome = resolveBiome(level, pixel.biomeId());
        if (biome == null) {
            return BiomeShadePalette.applyShadow(
                    MapPalette.colorOf(pixel.mapColor(), MapColor.Brightness.NORMAL), shadow);
        }
        cursor.set(worldX, height, worldZ);
        int color = BiomeShadePalette.colorWithBiome(pixel.mapColor().col,
                pixel.state(), biome, cursor);
        if (pixel.mapColor() == MapColor.WATER) {
            int waterColor = BiomeShadePalette.colorWithBiome(MapColor.WATER.col,
                    Blocks.WATER.defaultBlockState(), biome, cursor);
            if (pixel.fluidDepth() <= 15) {
                int groundColor = BiomeShadePalette.colorWithBiome(pixel.groundMapColor().col,
                        pixel.groundState(), biome, cursor);
                color = BiomeShadePalette.blendWaterColor(waterColor, groundColor,
                        pixel.fluidDepth() + 5);
            } else {
                color = waterColor;
            }
        } else if (pixel.state().getFluidState().getType() == Fluids.WATER) {
            int waterColor = BiomeShadePalette.colorWithBiome(MapColor.WATER.col,
                    Blocks.WATER.defaultBlockState(), biome, cursor);
            color = BiomeShadePalette.blendWaterColor(waterColor, color, 5);
        }
        return BiomeShadePalette.applyShadow(color, shadow);
    }
}
