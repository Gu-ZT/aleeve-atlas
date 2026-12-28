package dev.dubhe.map.client.map;

import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;

class MapCanvasResolutionTest {
    @Test void coversViewportEvenAtMinimumZoomAndUltrawideSizes() {
        for (int width : new int[] {427, 1280, 3840, 7680}) {
            for (float zoom : new float[] {0.05F, 0.1F, 0.5F, 0.79F, 0.8F, 1.0F, 12.0F}) {
                var layout = MapCanvas.Layout.forViewport(width, 2160, zoom, 1);
                int stride = layout.stride();
                assertTrue((layout.width() - 64) * stride * (double) zoom >= width);
                assertTrue((layout.height() - 64) * stride * (double) zoom >= 2160);
                assertTrue(layout.width() <= 4096 && layout.height() <= 4096);
                assertTrue(layout.width() * layout.height() <= 4096 * 2304);
                assertEquals(0, stride & (stride - 1));
            }
        }
        assertEquals(MapCanvas.Layout.NEAR, MapCanvas.Layout.forViewport(640, 360, 1.0F, 1));
    }

    @Test
    void maintainsBlockDetailOnHighDpiScreensUntilSubpixelZoom() {
        // 3840×2036，GUI 缩放 5。第八次缩小时一格仍约占 3.36 个物理像素。
        for (float zoom : new float[]{1.31072F, 0.67108864F, 0.42949673F, 0.2748779F, 0.21990232F}) {
            var layout = MapCanvas.Layout.forViewport(768, 408, zoom, 5);
            assertEquals(1, layout.stride());
            assertTrue(layout.width() * zoom >= 768 && layout.height() * zoom >= 408);
        }
        assertEquals(2, MapCanvas.Layout.forViewport(768, 408, 0.17592186F, 5).stride());
        assertEquals(2, MapCanvas.Layout.forViewport(768, 408, 0.67108864F, 1).stride());
    }
}
