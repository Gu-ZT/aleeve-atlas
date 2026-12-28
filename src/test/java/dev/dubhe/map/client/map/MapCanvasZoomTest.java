package dev.dubhe.map.client.map;

import com.mojang.blaze3d.platform.NativeImage;
import dev.dubhe.map.config.MapColorScheme;
import dev.dubhe.map.map.ChunkMapData;
import net.minecraft.world.level.block.Blocks;
import org.junit.jupiter.api.Test;

import java.util.HashMap;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

class MapCanvasZoomTest {
    @Test
    void lightFollowsTerrainAcrossZoomLevelsWithoutTintingTheStoredColor() {
        var chunk = new ChunkMapData(0, 0);
        var stone = ChunkMapData.PixelState.of(Blocks.STONE.defaultBlockState());
        chunk.setPixel(0, 0, stone, 64);
        chunk.setPixel(1, 0, stone, 64);
        chunk.setPixel(2, 0, ChunkMapData.PixelState.of(Blocks.GLOWSTONE.defaultBlockState()), 64);
        var saved = chunk.save();
        byte[] light = new byte[256];
        light[0] = 14;
        light[16] = 13; // 空列不参与光照平均。
        saved.putByteArray("light", light);
        var lit = ChunkMapData.load(saved);
        try (NativeImage near = terrain(1, lit); NativeImage far = terrain(2, lit)) {
            int torch = MapCanvas.readPixel(near, 0, 0);
            int unlit = MapCanvas.readPixel(near, 1, 0);
            assertEquals(unlit & 0xFFFFFF, torch & 0xFFFFFF);
            assertEquals(255, unlit >>> 24);
            assertEquals(255 - 8 * 14, torch >>> 24);
            assertEquals(255 - 8 * 15, MapCanvas.readPixel(near, 2, 0) >>> 24);
            assertEquals(0, MapCanvas.readPixel(near, 0, 1));
            assertEquals(255 - 8 * 7, MapCanvas.readPixel(far, 0, 0) >>> 24);
            assertEquals(255 - 8 * 15, MapCanvas.readPixel(far, 1, 0) >>> 24);
            assertEquals(0, MapCanvas.readPixel(far, 2, 0));
        }
    }

    @Test
    void terrainOverviewIncludesThinFeaturesAndIgnoresEmptyColumns() {
        var chunk = new ChunkMapData(0, 0);
        var stone = ChunkMapData.PixelState.of(Blocks.STONE.defaultBlockState());
        var sand = ChunkMapData.PixelState.of(Blocks.SAND.defaultBlockState());
        chunk.setPixel(0, 0, sand, 64);
        chunk.setPixel(1, 1, stone, 64);
        chunk.setPixel(2, 0, stone, 64);
        chunk.setPixel(4, 0, sand, 64);
        try (NativeImage overview = terrain(2, chunk)) {
            int blend = MapCanvas.readPixel(overview, 0, 0);
            int rock = MapCanvas.readPixel(overview, 1, 0);
            int beach = MapCanvas.readPixel(overview, 2, 0);
            assertTrue(((rock >> 16) & 255) < ((blend >> 16) & 255));
            assertTrue(((blend >> 16) & 255) < ((beach >> 16) & 255));
            assertEquals(0, MapCanvas.readPixel(overview, 3, 0));
        }
    }

    @Test
    void terrainAcrossMultipleChunksIsIndependentOfIterationOrder() {
        var a = new ChunkMapData(0, 0);
        var b = new ChunkMapData(1, 0);
        for (int i = 0; i < 256; i++) {
            a.setPixel(i & 15, i >> 4, ChunkMapData.PixelState.of(Blocks.STONE.defaultBlockState()), 64);
            b.setPixel(i & 15, i >> 4, ChunkMapData.PixelState.of(Blocks.SAND.defaultBlockState()), 64);
        }
        try (NativeImage ab = terrain(32, a, b); NativeImage ba = terrain(32, b, a);
                NativeImage single = terrain(16, a, b)) {
            int color = MapCanvas.readPixel(ab, 0, 0);
            assertEquals(color, MapCanvas.readPixel(ba, 0, 0));
            assertNotEquals(color, MapCanvas.readPixel(single, 0, 0));
            assertNotEquals(color, MapCanvas.readPixel(single, 1, 0));
        }
    }

    private static NativeImage terrain(int stride, ChunkMapData... chunks) {
        return MapCanvas.renderOverviewImage(0, 0, stride, MapColorScheme.TERRAIN, false,
                List.of(chunks), List.of(), null, null);
    }

    @Test
    void rectangularOverviewPreservesOneBlockAndClipsOnlyOutsideItsOwnBounds() {
        var layout = MapCanvas.Layout.forViewport(768, 408, 0.67108864F, 5);
        assertTrue(layout.width() > MapCanvas.PIXELS);
        assertTrue(layout.height() < MapCanvas.PIXELS);
        var last = new ChunkMapData(layout.width() / 16 - 4, layout.height() / 16 - 3);
        last.setPixel(15, 15, ChunkMapData.PixelState.of(Blocks.STONE.defaultBlockState()), 70);
        try (NativeImage image = MapCanvas.renderOverviewImage(-3, -2, layout,
                MapColorScheme.TERRAIN, false, List.of(last), List.of(), null, null)) {
            assertEquals(layout.width(), image.getWidth());
            assertEquals(layout.height(), image.getHeight());
            assertNotEquals(0, MapCanvas.readPixel(image, layout.width() - 1, layout.height() - 1));
            assertEquals(0, MapCanvas.readPixel(image, layout.width() - 2, layout.height() - 1));
        }
    }

    @Test
    void coversViewportChecksExactCanvasBounds() {
        assertTrue(MapCanvas.Layout.NEAR.covers(0, 0, 520.0, 520.0, 640, 360, 1.0F));
        assertFalse(MapCanvas.Layout.NEAR.covers(0, 0, 100.0, 520.0, 640, 360, 1.0F));
        assertFalse(MapCanvas.Layout.NEAR.covers(0, 0, 520.0, 520.0, 1280, 720, 1.0F));
        assertTrue(new MapCanvas.Layout(1040, 1040, 4).covers(-64, -64, 1024.0, 1024.0, 1280, 720, 0.5F));
        assertFalse(new MapCanvas.Layout(1040, 1040, 0).covers(0, 0, 0.0, 0.0, 640, 360, 1.0F));
        assertFalse(MapCanvas.Layout.NEAR.covers(0, 0, 520.0, 520.0, 640, 360, 0.0F));
        assertFalse(MapCanvas.Layout.NEAR.covers(0, 0, 520.0, 520.0, 0, 360, 1.0F));
    }

    @Test
    void shouldApplyOverviewAcceptsProgressAndRejectsWrongDirectionStaleBuilds() {
        // Exact match always accepted.
        assertTrue(MapCanvas.shouldApplyOverview(1, 4, 4, true));
        // Zooming out: intermediate coarser strides accepted, reversed stale finer stride rejected.
        assertTrue(MapCanvas.shouldApplyOverview(1, 2, 4, true));
        assertFalse(MapCanvas.shouldApplyOverview(4, 1, 4, true));
        // Zooming in: intermediate finer strides accepted, reversed stale coarser stride rejected.
        assertTrue(MapCanvas.shouldApplyOverview(8, 4, 2, true));
        assertFalse(MapCanvas.shouldApplyOverview(4, 8, 2, true));
        // Initial empty content accepts any compatible build.
        assertTrue(MapCanvas.shouldApplyOverview(1, 2, 4, false));
    }

    @Test
    void renderOverviewImageRendersNearViewAndOverviewIdentically() {
        ChunkMapData chunk = new ChunkMapData(1, 2);
        chunk.setVersion(42L);
        for (int z = 0; z < ChunkMapData.SIZE; z++) {
            for (int x = 0; x < ChunkMapData.SIZE; x++) {
                chunk.setPixel(x, z, ChunkMapData.PixelState.of(Blocks.STONE.defaultBlockState()), 64);
            }
        }
        chunk.setPixel(3, 4, ChunkMapData.PixelState.of(Blocks.AIR.defaultBlockState()), 64);
        chunk.setPixel(5, 5, ChunkMapData.PixelState.of(Blocks.SAND.defaultBlockState()), 64);

        Map<Long, Long> versions = new HashMap<>();
        try (NativeImage nearWithGrid = MapCanvas.renderOverviewImage(
                0, 0, 1, MapColorScheme.VANILLA, true, List.of(chunk), List.of(), null, versions)) {
            assertEquals(chunk.colorAt(0, 0), MapCanvas.readPixel(nearWithGrid, 16, 32));
            assertEquals(chunk.colorAt(5, 5), MapCanvas.readPixel(nearWithGrid, 21, 37));
            assertEquals(0, MapCanvas.readPixel(nearWithGrid, 19, 36));
            assertNotEquals(MapCanvas.readPixel(nearWithGrid, 0, 0), MapCanvas.readPixel(nearWithGrid, 1, 1));
            long key = ((long) chunk.chunkX() << 32) | (chunk.chunkZ() & 0xFFFFFFFFL);
            assertEquals(42L, versions.get(key));
        }

        try (NativeImage nearNoGrid = MapCanvas.renderOverviewImage(
                0, 0, 1, MapColorScheme.VANILLA, false, List.of(chunk), List.of(), null, null)) {
            assertEquals(MapCanvas.readPixel(nearNoGrid, 0, 0), MapCanvas.readPixel(nearNoGrid, 1, 1));
        }

        try (NativeImage overview = MapCanvas.renderOverviewImage(
                0, 0, 2, MapColorScheme.VANILLA, false, List.of(chunk), List.of(), null, null)) {
            assertEquals(chunk.colorAt(1, 1), MapCanvas.readPixel(overview, 8, 16));
            assertEquals(chunk.colorAt(5, 5), MapCanvas.readPixel(overview, 10, 18));
            assertEquals(MapCanvas.readPixel(overview, 0, 0), MapCanvas.readPixel(overview, 1, 1));
        }
    }
}
