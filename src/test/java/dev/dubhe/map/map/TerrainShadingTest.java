package dev.dubhe.map.map;

import dev.dubhe.map.config.MapColorScheme;
import net.minecraft.SharedConstants;
import net.minecraft.server.Bootstrap;
import net.minecraft.util.FastColor;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.state.properties.BlockStateProperties;
import net.minecraft.world.level.block.state.properties.DoubleBlockHalf;
import net.minecraft.world.level.material.MapColor;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

class TerrainShadingTest {
    private final ChunkColorizer renderer = new ChunkColorizer();

    @BeforeAll
    static void bootstrapMinecraft() {
        SharedConstants.tryDetectVersion();
        Bootstrap.bootStrap();
    }

    @Test
    void legacyGrassHasAFlatPreviewUntilResampledWithoutChangingTheSavedColumns() {
        var original = flat(0, 0, Blocks.GRASS_BLOCK);
        original.setPixel(4, 4, ChunkMapData.PixelState.of(Blocks.SHORT_GRASS.defaultBlockState()), 65);
        var tall = Blocks.TALL_GRASS.defaultBlockState()
                .setValue(BlockStateProperties.DOUBLE_BLOCK_HALF, DoubleBlockHalf.UPPER);
        original.setPixel(5, 4, ChunkMapData.PixelState.of(tall), 66);
        var loaded = ChunkMapData.load(original.save());
        assertTrue(loaded.needsGrassResample());
        assertEquals(64, loaded.renderView().heightAt(5, 4));
        assertEquals(66, loaded.heightAt(5, 4));
        assertEquals(original.save(), loaded.save());
        int[] preview = this.render(loaded, null);
        for (int color : preview) assertEquals(preview[0], color);
        var synced = ChunkPixelCodec.decompressChunk(0, 0, ChunkPixelCodec.compressChunk(loaded), 0);
        assertTrue(synced.needsGrassResample());
        assertEquals(original.save(), synced.save());
    }

    @Test
    void normalVegetationAndUnusedPaletteEntriesDoNotForceRepeatedResampling() {
        var chunk = flat(0, 0, Blocks.GRASS_BLOCK);
        chunk.setPixel(3, 4, ChunkMapData.PixelState.of(Blocks.SHORT_GRASS.defaultBlockState()), 65);
        chunk.setPixel(3, 4, ChunkMapData.PixelState.of(Blocks.WHEAT.defaultBlockState()), 65);
        chunk.setPixel(6, 8, ChunkMapData.PixelState.of(Blocks.SEAGRASS.defaultBlockState()), 62);
        chunk.setPixel(7, 7, ChunkMapData.PixelState.of(Blocks.DANDELION.defaultBlockState()), 65);
        assertFalse(ChunkMapData.load(chunk.save()).needsGrassResample());
    }

    @Test
    void shadowAcrossNegativeChunkCornerMatchesInteriorAndCanDisappear() {
        var center = flat(0, 0, Blocks.STONE);
        var northwest = flat(-1, -1, Blocks.STONE);
        var stone = ChunkMapData.PixelState.of(Blocks.STONE.defaultBlockState());
        int original = this.render(center, null)[0];
        northwest.setPixel(15, 15, stone, 75);
        int shadow = this.render(center, northwest)[0];
        assertTrue(FastColor.ARGB32.red(shadow) < FastColor.ARGB32.red(original));
        assertEquals(original, this.render(center, null)[0]);
        center.setPixel(7, 7, stone, 75);
        assertEquals(shadow, this.render(center, null)[8 * 16 + 8]);
        northwest.setSlice(MapSlice.FULL_CAVE);
        assertEquals(original, this.render(center, northwest)[0]);
    }

    @Test
    void emptyColumnsDoNotCastShadowsOrBecomeTerrain() {
        var chunk = flat(0, 0, Blocks.STONE);
        int plain = this.render(chunk, null)[0];
        chunk.setPixel(3, 3, ChunkMapData.PixelState.EMPTY, -64);
        int[] colors = this.render(chunk, null);
        assertEquals(0, colors[51]);
        assertEquals(plain, colors[52]);
        assertEquals(plain, colors[50]);
    }

    @Test
    void waterRetainsSeabedAndBiomeAndDarkensWithDepth() {
        int shallow = TerrainShading.waterColor(0x3F76E4, 0xDBCFA3, 1);
        int mid = TerrainShading.waterColor(0x3F76E4, 0xDBCFA3, 8);
        int deep = TerrainShading.waterColor(0x3F76E4, 0xDBCFA3, 24);
        assertTrue(FastColor.ARGB32.green(shallow) > FastColor.ARGB32.green(mid));
        assertTrue(FastColor.ARGB32.green(mid) > FastColor.ARGB32.green(deep));
        assertNotEquals(shallow, TerrainShading.waterColor(0x3F76E4, 0x707070, 1));
        assertNotEquals(deep, TerrainShading.waterColor(0x43D5EE, 0xDBCFA3, 24));
        assertEquals(255, FastColor.ARGB32.alpha(deep));
    }

    @Test
    void missingWaterNeighborsHaveNoArtificialShoreline() {
        var water = flat(0, 0, Blocks.WATER);
        int[] colors = this.render(water, null);
        assertEquals(colors[0], colors[8 * 16 + 8]);
        assertEquals(colors[0], colors[255]);
        var west = flat(-1, 0, Blocks.WATER);
        west.setPixel(15, 8, new ChunkMapData.PixelState(Blocks.WATER.defaultBlockState(),
                MapColor.WATER, MapColor.WATER, Blocks.SAND.defaultBlockState(), MapColor.SAND, "", 14), 64);
        int old = colors[128];
        assertNotEquals(old, this.render(water, west)[128]);
        assertEquals(old, this.render(water, null)[128]);
    }

    @Test
    void transparentCoverPreservesUnderlyingMaterialAndFixedFoliageTints() {
        var glass = new ChunkMapData.PixelState(Blocks.GLASS.defaultBlockState(), MapColor.NONE,
                MapColor.SAND, Blocks.SAND.defaultBlockState(), MapColor.SAND, "", 1);
        var chunk = flat(0, 0, Blocks.SAND);
        chunk.setPixel(1, 0, glass, 64);
        chunk.setPixel(2, 0, ChunkMapData.PixelState.of(Blocks.CHERRY_LEAVES.defaultBlockState()), 64);
        chunk.setPixel(3, 0, ChunkMapData.PixelState.of(Blocks.SPRUCE_LEAVES.defaultBlockState()), 64);
        int[] colors = this.render(chunk, null);
        assertNotEquals(colors[0], colors[1]);
        assertEquals(255, FastColor.ARGB32.alpha(colors[1]));
        assertTrue(FastColor.ARGB32.red(colors[2]) > FastColor.ARGB32.green(colors[2]));
        assertTrue(FastColor.ARGB32.green(colors[3]) > FastColor.ARGB32.red(colors[3]));
    }

    private int[] render(ChunkMapData center, ChunkMapData neighbor) {
        return this.renderer.render(center, MapColorScheme.TERRAIN, null, (x, z) ->
                neighbor != null && neighbor.chunkX() == x && neighbor.chunkZ() == z ? neighbor : null, 1);
    }

    private static ChunkMapData flat(int cx, int cz, Block block) {
        var data = new ChunkMapData(cx, cz);
        var pixel = ChunkMapData.PixelState.of(block.defaultBlockState());
        for (int i = 0; i < 256; i++) data.setPixel(i & 15, i >> 4, pixel, 64);
        return data;
    }
}
