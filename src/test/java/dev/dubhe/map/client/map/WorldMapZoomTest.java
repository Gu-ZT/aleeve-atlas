package dev.dubhe.map.client.map;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class WorldMapZoomTest {
    @Test
    void animationIsFrameRateIndependentInLogSpace() {
        WorldMapZoom singleJump = begin(4.0F, 1.0F);
        WorldMapZoom fps60 = begin(4.0F, 1.0F);
        WorldMapZoom fps144 = begin(4.0F, 1.0F);

        long targetTime = 120_000_000L;
        for (long t = 16_666_667L; t < targetTime; t += 16_666_667L) {
            fps60.advance(0.0, 0.0, 1280, 720, true, t);
        }
        for (long t = 6_944_444L; t < targetTime; t += 6_944_444L) {
            fps144.advance(0.0, 0.0, 1280, 720, true, t);
        }

        float jumped = singleJump.advance(0.0, 0.0, 1280, 720, true, targetTime).pixelsPerChunk();
        float at60 = fps60.advance(0.0, 0.0, 1280, 720, true, targetTime).pixelsPerChunk();
        float at144 = fps144.advance(0.0, 0.0, 1280, 720, true, targetTime).pixelsPerChunk();
        assertEquals(jumped, at60, 1.0E-5F);
        assertEquals(jumped, at144, 1.0E-5F);
        assertTrue(jumped < 4.0F && jumped > 1.0F);
    }

    @Test
    void consecutiveScrollsAdvanceContinuouslyWithoutStalling() {
        WorldMapZoom zoom = new WorldMapZoom(4.0F, 0.05F, 12.0F);
        WorldMapZoom.Camera first = zoom.scroll(0.0, 0.0, 1280, 720, 640.0, 360.0, 0.8, true, 0L);
        assertEquals(4.0F, first.pixelsPerChunk());

        WorldMapZoom.Camera at16 = zoom.advance(first.centerX(), first.centerZ(), 1280, 720, true, 16_000_000L);
        assertTrue(at16.pixelsPerChunk() < 4.0F);

        WorldMapZoom.Camera second = zoom.scroll(at16.centerX(), at16.centerZ(), 1280, 720,
                640.0, 360.0, 0.8, true, 24_000_000L);
        assertTrue(second.pixelsPerChunk() < at16.pixelsPerChunk());

        WorldMapZoom.Camera at32 = zoom.advance(second.centerX(), second.centerZ(), 1280, 720, true, 32_000_000L);
        assertTrue(at32.pixelsPerChunk() < second.pixelsPerChunk());
        assertEquals(2.56F, zoom.target(), 1.0E-5F);
    }

    @Test
    void anchorWorldPositionStaysFixedAcrossEveryZoomFrame() {
        int width = 960;
        int height = 540;
        double mouseX = 300.0;
        double mouseY = 180.0;
        double startX = 120.0;
        double startZ = -80.0;
        float startZoom = 4.0F;
        double expectedWorldX = startX + (mouseX - width / 2.0) / startZoom;
        double expectedWorldZ = startZ + (mouseY - height / 2.0) / startZoom;

        WorldMapZoom zoom = new WorldMapZoom(startZoom, 0.05F, 12.0F);
        WorldMapZoom.Camera camera = zoom.scroll(startX, startZ, width, height, mouseX, mouseY, 1.25, true, 0L);
        for (long t = 16_000_000L; t <= 160_000_000L; t += 16_000_000L) {
            camera = zoom.advance(camera.centerX(), camera.centerZ(), width, height, true, t);
            assertEquals(expectedWorldX, camera.centerX() + (mouseX - width / 2.0) / camera.pixelsPerChunk(), 1.0E-4);
            assertEquals(expectedWorldZ, camera.centerZ() + (mouseY - height / 2.0) / camera.pixelsPerChunk(), 1.0E-4);
        }
        // Reverse zoom direction while still in flight.
        camera = zoom.scroll(camera.centerX(), camera.centerZ(), width, height, mouseX, mouseY, 0.64, true, 176_000_000L);
        for (long t = 192_000_000L; t <= 1_200_000_000L; t += 16_000_000L) {
            camera = zoom.advance(camera.centerX(), camera.centerZ(), width, height, true, t);
            assertEquals(expectedWorldX, camera.centerX() + (mouseX - width / 2.0) / camera.pixelsPerChunk(), 1.0E-4);
            assertEquals(expectedWorldZ, camera.centerZ() + (mouseY - height / 2.0) / camera.pixelsPerChunk(), 1.0E-4);
        }
        assertFalse(zoom.isAnimating());
        assertFalse(zoom.isAnchored());
        assertEquals(zoom.target(), camera.pixelsPerChunk());
    }

    @Test
    void smoothZoomConvergesCleanlyNearMinimumBound() {
        WorldMapZoom zoom = new WorldMapZoom(0.06F, 0.05F, 12.0F);
        WorldMapZoom.Camera camera = zoom.scroll(0.0, 0.0, 1280, 720, 640.0, 360.0, 0.5, true, 0L);
        assertEquals(0.05F, zoom.target());
        boolean visitedBelowOldSnapThreshold = false;
        for (long t = 16_000_000L; t <= 1_200_000_000L; t += 16_000_000L) {
            camera = zoom.advance(camera.centerX(), camera.centerZ(), 1280, 720, true, t);
            if (camera.pixelsPerChunk() > 0.05F && camera.pixelsPerChunk() < 0.055F) {
                visitedBelowOldSnapThreshold = true;
            }
        }
        assertTrue(visitedBelowOldSnapThreshold, "Zoom should smoothly pass below 0.055F instead of jumping early");
        assertEquals(0.05F, camera.pixelsPerChunk());
        assertFalse(zoom.isAnimating());
    }

    @Test
    void immediateModeSnapsWithoutPendingAnimation() {
        WorldMapZoom zoom = new WorldMapZoom(4.0F, 0.05F, 12.0F);
        WorldMapZoom.Camera first = zoom.scroll(10.0, -20.0, 1280, 720, 640.0, 360.0, 0.8, false, 0L);
        assertEquals(3.2F, first.pixelsPerChunk(), 1.0E-5F);
        assertFalse(zoom.isAnimating());
        WorldMapZoom.Camera second = zoom.scroll(first.centerX(), first.centerZ(), 1280, 720,
                640.0, 360.0, 0.8, false, 0L);
        assertEquals(2.56F, second.pixelsPerChunk(), 1.0E-5F);
        assertFalse(zoom.isAnimating());
    }

    @Test
    void clearAnchorStopsCenterDriftWhileZoomFinishes() {
        WorldMapZoom zoom = new WorldMapZoom(4.0F, 0.05F, 12.0F);
        WorldMapZoom.Camera camera = zoom.scroll(0.0, 0.0, 1000, 600, 200.0, 100.0, 0.5, true, 0L);
        zoom.clearAnchor();
        assertFalse(zoom.isAnchored());
        WorldMapZoom.Camera next = zoom.advance(50.0, 75.0, 1000, 600, true, 50_000_000L);
        assertEquals(50.0, next.centerX());
        assertEquals(75.0, next.centerZ());
        assertTrue(next.pixelsPerChunk() < camera.pixelsPerChunk());
    }

    @Test
    void snapToOverridesAnimation() {
        WorldMapZoom zoom = begin(4.0F, 1.0F);
        assertTrue(zoom.isAnimating());
        zoom.snapTo(2.5F, 10_000_000L);
        assertFalse(zoom.isAnimating());
        assertFalse(zoom.isAnchored());
        assertEquals(2.5F, zoom.current());
        assertEquals(2.5F, zoom.target());
    }

    @Test
    void staleFrameSnapsAndBackwardTimeIsIgnored() {
        WorldMapZoom zoom = begin(4.0F, 1.0F);
        WorldMapZoom.Camera backward = zoom.advance(0.0, 0.0, 1280, 720, true, -50_000_000L);
        assertEquals(4.0F, backward.pixelsPerChunk());
        assertTrue(zoom.isAnimating());
        WorldMapZoom.Camera stale = zoom.advance(0.0, 0.0, 1280, 720, true, 3_000_000_000L);
        assertEquals(1.0F, stale.pixelsPerChunk());
        assertFalse(zoom.isAnimating());
    }

    @Test
    void targetCenterPredictsSettledAnchorCenter() {
        WorldMapZoom zoom = new WorldMapZoom(4.0F, 0.05F, 12.0F);
        zoom.scroll(100.0, 200.0, 1000, 600, 250.0, 150.0, 0.5, true, 0L);
        double worldX = 100.0 + (250.0 - 500.0) / 4.0;
        double worldZ = 200.0 + (150.0 - 300.0) / 4.0;
        assertEquals(worldX - (250.0 - 500.0) / 2.0, zoom.targetCenterX(100.0, 1000), 1.0E-6);
        assertEquals(worldZ - (150.0 - 300.0) / 2.0, zoom.targetCenterZ(200.0, 600), 1.0E-6);
    }

    private static WorldMapZoom begin(float from, float to) {
        WorldMapZoom zoom = new WorldMapZoom(from, 0.05F, 12.0F);
        zoom.scroll(0.0, 0.0, 1280, 720, 640.0, 360.0, to / from, true, 0L);
        return zoom;
    }
}
