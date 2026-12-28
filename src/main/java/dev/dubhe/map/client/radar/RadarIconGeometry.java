package dev.dubhe.map.client.radar;

import com.mojang.blaze3d.vertex.VertexConsumer;
import net.minecraft.client.renderer.MultiBufferSource;
import net.minecraft.client.renderer.RenderType;
import org.joml.Matrix4f;
import org.joml.Vector3f;

/// 记录实体首遍提交时的所有顶点投影边界，在真正离屏绘制前自动缩放居中。
final class RadarIconGeometry implements MultiBufferSource {
    private final Vector3f min = new Vector3f(Float.POSITIVE_INFINITY);
    private final Vector3f max = new Vector3f(Float.NEGATIVE_INFINITY);
    private boolean hasVertices;

    private final VertexConsumer recorder = new VertexConsumer() {
        @Override
        public VertexConsumer addVertex(float x, float y, float z) {
            hasVertices = true;
            if (x < min.x) min.x = x;
            if (y < min.y) min.y = y;
            if (z < min.z) min.z = z;
            if (x > max.x) max.x = x;
            if (y > max.y) max.y = y;
            if (z > max.z) max.z = z;
            return this;
        }

        @Override
        public VertexConsumer setColor(int r, int g, int b, int a) {
            return this;
        }

        @Override
        public VertexConsumer setUv(float u, float v) {
            return this;
        }

        @Override
        public VertexConsumer setUv1(int u, int v) {
            return this;
        }

        @Override
        public VertexConsumer setUv2(int u, int v) {
            return this;
        }

        @Override
        public VertexConsumer setNormal(float x, float y, float z) {
            return this;
        }
    };

    @Override
    public VertexConsumer getBuffer(RenderType renderType) {
        return recorder;
    }

    boolean isEmpty() {
        return !hasVertices;
    }

    Matrix4f fit(Matrix4f base, float centerX, float centerY, float size) {
        float extent = Math.max(max.x - min.x, max.y - min.y);
        if (!Float.isFinite(extent) || extent < 0.001F) return base;
        float scale = size / extent;
        return base.translate(centerX, centerY, 0.0F)
                .scale(scale, scale, 1.0F)
                .translate(-(max.x + min.x) / 2.0F, -(max.y + min.y) / 2.0F, 0.0F);
    }
}
