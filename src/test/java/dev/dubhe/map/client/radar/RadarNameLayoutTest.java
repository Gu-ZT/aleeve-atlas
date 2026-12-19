package dev.dubhe.map.client.radar;

import org.junit.jupiter.api.Assertions;
import org.junit.jupiter.api.Test;

/// 实体名称缩放范围与亚像素定位测试。
class RadarNameLayoutTest {
    @Test
    void nameScaleIsClampedToSupportedRange() {
        Assertions.assertEquals(0.5F, RadarRenderer.nameScale(0.1), 1.0E-6F);
        Assertions.assertEquals(2.0F, RadarRenderer.nameScale(3.5), 1.0E-6F);
        Assertions.assertEquals(1.25F, RadarRenderer.nameScale(1.25), 1.0E-6F);
    }

    @Test
    void layoutPreservesSubPixelCoordinatesAndScalesDimensions() {
        RadarRenderer.NameBox box = RadarRenderer.layoutNameBox(
                100.35, 50.625, 4.25, 20, 9, 1.5);
        Assertions.assertEquals(1.5F, box.scale(), 1.0E-6F);
        Assertions.assertEquals(1.5, box.pad(), 1.0E-6);
        Assertions.assertEquals(85.35, box.left(), 1.0E-6);
        Assertions.assertEquals(115.35, box.right(), 1.0E-6);
        Assertions.assertEquals(55.875, box.top(), 1.0E-6);
        Assertions.assertEquals(69.375, box.bottom(), 1.0E-6);
    }

    @Test
    void layoutClampsOutOfRangeScaleBeforeComputingBounds() {
        RadarRenderer.NameBox small = RadarRenderer.layoutNameBox(10.0, 20.0, 3.0, 40, 10, 0.2);
        Assertions.assertEquals(0.5F, small.scale(), 1.0E-6F);
        Assertions.assertEquals(0.0, small.left(), 1.0E-6);
        Assertions.assertEquals(20.0, small.right(), 1.0E-6);
        Assertions.assertEquals(24.0, small.top(), 1.0E-6);
        Assertions.assertEquals(29.0, small.bottom(), 1.0E-6);
    }
}
