package dev.dubhe.map.client.map;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

class WorldMapOpenAnimationTest {
    @Test
    void clampsBeforeStartAndAfterCompletion() {
        assertEquals(0.0F, WorldMapScreen.openAnimationProgress(-10_000_000L));
        assertEquals(0.8F, WorldMapScreen.openAnimationScale(-10_000_000L), 1.0E-6F);
        assertEquals(0.0F, WorldMapScreen.openAnimationProgress(0L));
        assertEquals(0.8F, WorldMapScreen.openAnimationScale(0L), 1.0E-6F);

        long duration = WorldMapScreen.OPEN_ANIMATION_DURATION_NANOS;
        assertEquals(1.0F, WorldMapScreen.openAnimationProgress(duration));
        assertEquals(1.0F, WorldMapScreen.openAnimationScale(duration), 1.0E-6F);
        assertEquals(1.0F, WorldMapScreen.openAnimationProgress(duration + 250_000_000L));
        assertEquals(1.0F, WorldMapScreen.openAnimationScale(duration + 250_000_000L), 1.0E-6F);
    }

    @Test
    void advancesSmoothlyEveryFrameWithinASingleClientTick() {
        long frameNanos = 6_944_444L; // 144 FPS (~7 frames per 50ms client tick)
        float previous = WorldMapScreen.openAnimationScale(0L);
        for (long elapsed = frameNanos; elapsed <= 50_000_000L; elapsed += frameNanos) {
            float current = WorldMapScreen.openAnimationScale(elapsed);
            assertTrue(current > previous,
                    "Scale must increase on every rendered frame within a 50ms tick");
            previous = current;
        }
    }

    @Test
    void usesCubicEaseOutCurve() {
        long half = WorldMapScreen.OPEN_ANIMATION_DURATION_NANOS / 2L;
        assertEquals(0.5F, WorldMapScreen.openAnimationProgress(half), 1.0E-6F);
        // 0.8 + 0.2 * (1 - 0.5^3) = 0.8 + 0.2 * 0.875 = 0.975
        assertEquals(0.975F, WorldMapScreen.openAnimationScale(half), 1.0E-5F);
    }
}
