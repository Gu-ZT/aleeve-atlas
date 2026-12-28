package dev.dubhe.map.client.map;

import com.mojang.blaze3d.vertex.BufferBuilder;
import com.mojang.blaze3d.vertex.ByteBufferBuilder;
import com.mojang.blaze3d.vertex.VertexFormat;
import com.mojang.blaze3d.vertex.VertexFormatElement;
import dev.dubhe.map.AleeveAtlas;
import org.joml.Matrix4f;
import org.junit.jupiter.api.Assertions;
import org.junit.jupiter.api.Test;

/// 使用游戏的顶点写入器校验着色器输入，不需要图形上下文。
class MinimapRenderStateTest {
    @Test
    void vertexFormatPreservesBorderAlphaAndFractionalWidthIndependently() {
        var layout = new MinimapLayout(12, 7, 129, 0, 0, 1.5, 4.25);
        var id = AleeveAtlas.id("test");
        var state = new MinimapRenderState(id, id, layout,
                MinimapRenderState.terrainUv(104, 104, layout.coveredBlocks(), 37),
                0.75F, true, 0, 0x80123456, ~IsoLighting.fromSunAngle(45));
        var format = AtlasRenderPipelines.MINIMAP_FORMAT;
        try (var buffer = new ByteBufferBuilder(4 * format.getVertexSize())) {
            var builder = new BufferBuilder(buffer, VertexFormat.Mode.QUADS, format);
            state.buildVertices(builder, new Matrix4f());
            try (var mesh = builder.buildOrThrow()) {
                Assertions.assertEquals(4, mesh.drawState().vertexCount());
                var vertices = mesh.vertexBuffer();
                for (int i = 0; i < 4; i++) {
                    int start = i * format.getVertexSize();
                    int local = start + format.getOffset(VertexFormatElement.UV1);
                    Assertions.assertEquals(i < 2 ? -129 : 129, vertices.getShort(local));
                    Assertions.assertEquals(i == 1 || i == 2 ? 129 : -129, vertices.getShort(local + 2));
                    int color = start + format.getOffset(VertexFormatElement.COLOR);
                    Assertions.assertEquals(128, Byte.toUnsignedInt(vertices.get(color + 3)));
                    int uv2 = start + format.getOffset(VertexFormatElement.UV2);
                    int packed = Short.toUnsignedInt(vertices.getShort(uv2));
                    Assertions.assertEquals(1, packed & 7);
                    Assertions.assertEquals(0.75F, ((packed >> 3) & 63) / 63.0F, 0.02F);
                    Assertions.assertEquals(0, (packed >> 9) & 63);
                    int lighting = vertices.getShort(uv2 + 2);
                    Assertions.assertTrue(lighting < 0);
                    Assertions.assertEquals(IsoLighting.fromSunAngle(45), ~lighting);
                    int normal = start + format.getOffset(VertexFormatElement.NORMAL);
                    Assertions.assertEquals(4.25F, vertices.get(normal) * (31.75F / 127.0F), 0.01F);
                }
            }
        }
    }
}
