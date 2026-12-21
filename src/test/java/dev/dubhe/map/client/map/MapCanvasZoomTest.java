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
    void coversViewportChecksExactCanvasBounds() {
        assertTrue(MapCanvas.coversViewport(0, 0, 1, 520.0, 520.0, 640, 360, 1.0F));
        assertFalse(MapCanvas.coversViewport(0, 0, 1, 100.0, 520.0, 640, 360, 1.0F));
        assertFalse(MapCanvas.coversViewport(0, 0, 1, 520.0, 520.0, 1280, 720, 1.0F));
        assertTrue(MapCanvas.coversViewport(-64, -64, 4, 1024.0, 1024.0, 1280, 720, 0.5F));
        assertFalse(MapCanvas.coversViewport(0, 0, 0, 0.0, 0.0, 640, 360, 1.0F));
        assertFalse(MapCanvas.coversViewport(0, 0, 1, 520.0, 520.0, 640, 360, 0.0F));
        assertFalse(MapCanvas.coversViewport(0, 0, 1, 520.0, 520.0, 0, 360, 1.0F));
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
