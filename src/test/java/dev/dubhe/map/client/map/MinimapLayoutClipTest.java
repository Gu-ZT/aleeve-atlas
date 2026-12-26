package dev.dubhe.map.client.map;

import dev.dubhe.map.config.AtlasClientConfig;
import dev.dubhe.map.config.MinimapBorderStyle;
import dev.dubhe.map.util.ColorUtil;
import org.junit.jupiter.api.Assertions;
import org.junit.jupiter.api.Test;

/// 标记中心在圆形与方形地图边界内的约束测试。
class MinimapLayoutClipTest {
    private final MinimapLayout layout = new MinimapLayout(10, 20, 100, 0.0, 0.0);

    @Test
    void defaultBorderUsesVanillaWithOriginalInnerAndOuterEdges() {
        var config = new AtlasClientConfig.Minimap();
        Assertions.assertEquals(MinimapBorderStyle.VANILLA, config.borderStyle);
        Assertions.assertEquals(0xFF0F0F0F, ColorUtil.parseRgba(config.solidBorderColor, 0));
        Assertions.assertEquals(3.5, config.borderWidth);
        Assertions.assertEquals(46.0, layout.contentRadius());
        Assertions.assertEquals(49.5, layout.contentRadius() + config.borderWidth);
    }

    @Test
    void customBorderReservesTheSameSpaceForMarkersAndOverlays() {
        var custom = new MinimapLayout(0, 0, 129, 0.0, 0.0, 1.5, 12.25);
        Assertions.assertEquals(51.75, custom.contentRadius());
        Assertions.assertEquals(13, custom.clipInset());
        for (boolean circular : new boolean[] { true, false }) {
            Assertions.assertTrue(custom.contains(116.25, 64.5, circular));
            Assertions.assertFalse(custom.contains(116.5, 64.5, circular));
            Assertions.assertFalse(custom.contains(116.25, 64.5, circular, 1));
            Assertions.assertArrayEquals(new double[] { 110.25, 64.5 },
                    custom.fitInside(500, 64.5, circular, 6, 0), 1.0E-6);
        }
    }

    @Test
    void widthStaysInGuiPixelsAndNeverConsumesTheWholeMap() {
        for (int size : new int[] { 64, 128, 512, 1080 }) {
            var custom = new MinimapLayout(0, 0, size, 0, 0, 1, 8);
            Assertions.assertEquals(size / 2.0 - 8.5, custom.contentRadius());
        }
        Assertions.assertEquals(0, new MinimapLayout(0, 0, 128, 0, 0, 1, -1).borderWidth());
        Assertions.assertEquals(3.5, new MinimapLayout(0, 0, 128, 0, 0, 1, Double.NaN).borderWidth());
        Assertions.assertEquals(32, new MinimapLayout(0, 0, 128, 0, 0, 1, 100).borderWidth());
        Assertions.assertEquals(16, new MinimapLayout(0, 0, 64, 0, 0, 1, 32).contentRadius());
    }

    @Test
    void circularBoundaryKeepsMarkerInsideWithMargin() {
        double[] point = this.layout.fitInside(10 + 49, 20 + 50, true, 6.0);
        double dx = point[0] - 60.0;
        double dy = point[1] - 70.0;
        Assertions.assertTrue(Math.sqrt(dx * dx + dy * dy)
                <= this.layout.contentRadius() - 6.0 + 1.0E-6);
    }

    @Test
    void squareBoundaryClampsBothAxes() {
        double[] point = this.layout.fitInside(-100.0, 500.0, false, 5.0);
        Assertions.assertTrue(point[0] >= 15.0 && point[0] <= 105.0);
        Assertions.assertTrue(point[1] >= 25.0 && point[1] <= 115.0);
    }

    @Test
    void squareBoundaryPreservesTargetDirection() {
        double[] point = this.layout.fitInside(60.0 + 100.0, 70.0 + 50.0, false, 6.0, 0.0);
        double dx = point[0] - 60.0;
        double dy = point[1] - 70.0;
        Assertions.assertEquals(100.0 / 50.0, dx / dy, 1.0E-6);
        Assertions.assertTrue(Math.max(Math.abs(dx), Math.abs(dy)) <= 44.0 + 1.0E-6);
    }

    @Test
    void rotatedSquareUsesPostRotationBounds() {
        double[] point = this.layout.fitInside(60.0 + 58.0, 70.0 + 58.0, false, 6.0, 45.0);
        double dx = point[0] - 60.0;
        double dy = point[1] - 70.0;
        double radians = Math.toRadians(45.0);
        double rotatedX = dx * Math.cos(radians) - dy * Math.sin(radians);
        double rotatedY = dx * Math.sin(radians) + dy * Math.cos(radians);
        Assertions.assertTrue(Math.max(Math.abs(rotatedX), Math.abs(rotatedY))
                <= this.layout.contentRadius() - 6.0 + 1.0E-6);
        Assertions.assertEquals(1.0, dx / dy, 1.0E-6);
    }

    @Test
    void rotatedSquareClassifiesVisibilityWithSameRotation() {
        MinimapLayout square = new MinimapLayout(0, 0, 128, 0.0, 0.0);
        Assertions.assertTrue(square.containsRotated(64.0 + 80.0, 64.0, false, 45.0));
        Assertions.assertTrue(!square.containsRotated(64.0 + 60.0, 64.0 + 60.0, false, 45.0));
    }
}
