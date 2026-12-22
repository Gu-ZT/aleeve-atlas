package dev.dubhe.map.map;

import net.minecraft.SharedConstants;
import net.minecraft.server.Bootstrap;
import net.minecraft.world.level.FoliageColor;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.material.MapColor;
import org.junit.jupiter.api.Assertions;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;

import java.util.List;

class ColorSchemeAdjustmentTest {
    private static final int GRASS_RGB = 0x79C05A;
    private static final int FOLIAGE_RGB = 0x48B518;

    @BeforeAll
    static void bootstrapMinecraft() {
        SharedConstants.tryDetectVersion();
        Bootstrap.bootStrap();
    }

    @Test
    void colorOfRgbScalesByBrightnessAndIsOpaque() {
        for (MapColor.Brightness brightness : new MapColor.Brightness[] {
                MapColor.Brightness.NORMAL,
                MapColor.Brightness.HIGH,
                MapColor.Brightness.LOW,
                MapColor.Brightness.LOWEST
        }) {
            int modifier = brightness.modifier;
            int r = ((GRASS_RGB >>> 16) & 0xFF) * modifier / 255;
            int g = ((GRASS_RGB >>> 8) & 0xFF) * modifier / 255;
            int b = (GRASS_RGB & 0xFF) * modifier / 255;
            int expected = 0xFF000000 | (r << 16) | (g << 8) | b;
            Assertions.assertEquals(expected, MapPalette.colorOfRgb(GRASS_RGB, brightness));
        }
    }

    @Test
    void vanillaVegetationColorResolvesExpectedTints() {
        List<Block> grassBlocks = List.of(
                Blocks.GRASS_BLOCK, Blocks.SHORT_GRASS, Blocks.TALL_GRASS,
                Blocks.FERN, Blocks.LARGE_FERN, Blocks.BUSH, Blocks.SUGAR_CANE);
        for (Block block : grassBlocks) {
            Assertions.assertEquals(GRASS_RGB,
                    BiomeShadePalette.vanillaVegetationColor(block.defaultBlockState(), GRASS_RGB, FOLIAGE_RGB),
                    block.toString());
        }

        List<Block> foliageBlocks = List.of(
                Blocks.OAK_LEAVES, Blocks.JUNGLE_LEAVES, Blocks.ACACIA_LEAVES,
                Blocks.DARK_OAK_LEAVES, Blocks.MANGROVE_LEAVES, Blocks.VINE);
        for (Block block : foliageBlocks) {
            Assertions.assertEquals(FOLIAGE_RGB,
                    BiomeShadePalette.vanillaVegetationColor(block.defaultBlockState(), GRASS_RGB, FOLIAGE_RGB),
                    block.toString());
        }

        Assertions.assertEquals(FoliageColor.FOLIAGE_EVERGREEN & 0xFFFFFF,
                BiomeShadePalette.vanillaVegetationColor(Blocks.SPRUCE_LEAVES.defaultBlockState(), GRASS_RGB, FOLIAGE_RGB));
        Assertions.assertEquals(FoliageColor.FOLIAGE_BIRCH & 0xFFFFFF,
                BiomeShadePalette.vanillaVegetationColor(Blocks.BIRCH_LEAVES.defaultBlockState(), GRASS_RGB, FOLIAGE_RGB));
        Assertions.assertEquals(0x208030,
                BiomeShadePalette.vanillaVegetationColor(Blocks.LILY_PAD.defaultBlockState(), GRASS_RGB, FOLIAGE_RGB));

        List<Block> untintedBlocks = List.of(
                Blocks.CHERRY_LEAVES, Blocks.PALE_OAK_LEAVES, Blocks.AZALEA_LEAVES,
                Blocks.STONE, Blocks.WATER);
        for (Block block : untintedBlocks) {
            Assertions.assertEquals(-1,
                    BiomeShadePalette.vanillaVegetationColor(block.defaultBlockState(), GRASS_RGB, FOLIAGE_RGB),
                    block.toString());
        }
    }

    @Test
    void ignoredReplaceablePlantFiltersLandPlantsOnly() {
        List<Block> ignored = List.of(
                Blocks.SHORT_GRASS, Blocks.TALL_GRASS, Blocks.FERN, Blocks.LARGE_FERN,
                Blocks.VINE, Blocks.HANGING_ROOTS, Blocks.GLOW_LICHEN,
                Blocks.DEAD_BUSH, Blocks.BUSH, Blocks.LEAF_LITTER,
                Blocks.CRIMSON_ROOTS, Blocks.WARPED_ROOTS, Blocks.NETHER_SPROUTS);
        for (Block block : ignored) {
            Assertions.assertTrue(ChunkMapSampler.isIgnoredReplaceablePlant(block.defaultBlockState()),
                    "Expected ignored: " + block);
        }

        List<Block> kept = List.of(
                Blocks.AIR, Blocks.WATER, Blocks.LAVA, Blocks.SNOW,
                Blocks.SEAGRASS, Blocks.TALL_SEAGRASS,
                Blocks.GRASS_BLOCK, Blocks.OAK_LEAVES,
                Blocks.DANDELION, Blocks.POPPY, Blocks.SUGAR_CANE,
                Blocks.LILY_PAD, Blocks.WHEAT);
        for (Block block : kept) {
            Assertions.assertFalse(ChunkMapSampler.isIgnoredReplaceablePlant(block.defaultBlockState()),
                    "Expected kept: " + block);
        }
    }
}
