package dev.dubhe.map.client.map;

import com.mojang.blaze3d.vertex.BufferBuilder;
import com.mojang.blaze3d.vertex.ByteBufferBuilder;
import net.minecraft.client.gui.navigation.ScreenRectangle;
import net.minecraft.client.gui.render.TextureSetup;
import org.joml.Matrix3x2f;
import org.junit.jupiter.api.Assertions;
import org.junit.jupiter.api.Test;

/// 使用游戏的顶点写入器校验着色器输入，不需要图形上下文。
class MinimapRenderStateTest {
    @Test
    void vertexFormatPreservesBorderAlphaAndFractionalWidthIndependently() {
        var layout = new MinimapLayout(12, 7, 129, 0, 0, 1.5, 4.25);
        var state = new MinimapRenderState(TextureSetup.noTexture(), new Matrix3x2f(), null,
                new ScreenRectangle(12, 7, 129, 129), layout,
                MinimapRenderState.terrainUv(104, 104, layout.coveredBlocks(), 37),
                0.75F, true, 0, 0x80123456, ~IsoLighting.fromSunAngle(45));
        var pipeline = state.pipeline().pipeline();
        var format = pipeline.getVertexFormatBinding(0);
        try (var buffer = ByteBufferBuilder.exactlySized(4 * format.getVertexSize())) {
            var builder = new BufferBuilder(buffer, pipeline.getPrimitiveTopology(), format);
            state.buildVertices(builder);
            try (var mesh = builder.buildOrThrow()) {
                Assertions.assertEquals(4, mesh.drawState().vertexCount());
                var vertices = mesh.vertexBuffer();
                for (int i = 0; i < 4; i++) {
                    int start = i * format.getVertexSize();
                    int local = start + format.getElement("UV1").offset();
                    Assertions.assertEquals(i < 2 ? -129 : 129, vertices.getShort(local));
                    Assertions.assertEquals(i == 1 || i == 2 ? 129 : -129, vertices.getShort(local + 2));
                    int color = start + format.getElement("Color").offset();
                    Assertions.assertEquals(128, Byte.toUnsignedInt(vertices.get(color + 3)));
                    int lighting = vertices.getShort(start + format.getElement("UV2").offset() + 2);
                    Assertions.assertTrue(lighting < 0);
                    Assertions.assertEquals(IsoLighting.fromSunAngle(45), ~lighting);
                    int metrics = start + format.getElement("UV3").offset();
                    Assertions.assertEquals(4.25F, vertices.getFloat(metrics));
                    Assertions.assertEquals(0.75F, vertices.getFloat(metrics + 4));
                }
            }
        }
    }
}
