package dev.dubhe.map.client.radar;

import com.mojang.blaze3d.vertex.PoseStack;
import com.mojang.blaze3d.vertex.VertexConsumer;
import net.minecraft.client.model.Model;
import net.minecraft.client.model.geom.ModelPart;
import net.minecraft.client.renderer.SubmitNodeCollector;
import net.minecraft.client.renderer.SubmitNodeStorage;
import net.minecraft.client.renderer.block.dispatch.BlockStateModelPart;
import net.minecraft.client.renderer.feature.ModelFeatureRenderer;
import net.minecraft.client.renderer.rendertype.RenderType;
import net.minecraft.client.renderer.texture.TextureAtlasSprite;
import net.minecraft.client.resources.model.geometry.BakedQuad;
import net.minecraft.core.Direction;
import net.neoforged.neoforge.client.model.pipeline.VertexConsumerWrapper;
import org.joml.Matrix4f;
import org.joml.Vector3f;
import org.jspecify.annotations.Nullable;

import java.util.ArrayList;
import java.util.List;

/// 碰撞箱经常不包含头、角或翅膀。记录模型提交时的变换，在原版摆好姿势后测量各部件的投影。
final class RadarIconGeometry extends SubmitNodeStorage {
    private final List<Layer> layers = new ArrayList<>();
    private final Vector3f min = new Vector3f(Float.POSITIVE_INFINITY);
    private final Vector3f max = new Vector3f(Float.NEGATIVE_INFINITY);

    @Override
    public <S> void submitModel(Model<? super S> model, S state, PoseStack pose, RenderType renderType,
            int light, int overlay, int tint, @Nullable TextureAtlasSprite sprite, int outline,
            ModelFeatureRenderer.@Nullable CrumblingOverlay crumblingOverlay) {
        layers.add(new Layer(model.root(), pose.last().copy()));
        super.submitModel(model, state, pose, renderType, light, overlay, tint, sprite, outline, crumblingOverlay);
    }

    /// 展示框及矿车的载物使用方块模型，实际顶点与实体碰撞箱的中心和尺寸都可能不同。
    @Override
    public void submitBlockModel(PoseStack pose, RenderType renderType, List<BlockStateModelPart> parts,
            int[] tints, int light, int overlay, int outline) {
        Matrix4f transform = pose.last().pose();
        for (BlockStateModelPart part : parts) {
            includeQuads(transform, part.getQuads(null));
            for (Direction side : Direction.values()) {
                includeQuads(transform, part.getQuads(side));
            }
        }
        super.submitBlockModel(pose, renderType, parts, tints, light, overlay, outline);
    }

    private void includeQuads(Matrix4f transform, List<BakedQuad> quads) {
        if (quads.isEmpty()) return;
        var point = new Vector3f();
        for (BakedQuad quad : quads) {
            for (int i = 0; i < 4; i++) {
                transform.transformPosition(quad.position(i), point);
                min.min(point);
                max.max(point);
            }
        }
    }

    /// 画、经验球和部分模组直接提交顶点，在生成顶点时同步记录边界。
    @Override
    public void submitCustomGeometry(PoseStack pose, RenderType renderType,
            SubmitNodeCollector.CustomGeometryRenderer renderer) {
        super.submitCustomGeometry(pose, renderType, (transform, buffer) ->
                renderer.render(transform, new VertexConsumerWrapper(buffer) {
                    @Override
                    public VertexConsumer addVertex(float x, float y, float z) {
                        min.x = Math.min(min.x, x);
                        min.y = Math.min(min.y, y);
                        max.x = Math.max(max.x, x);
                        max.y = Math.max(max.y, y);
                        return super.addVertex(x, y, z);
                    }
                }));
    }

    /// 只改投影，不重复提交实体或运行模型动画。无法测量的自定义几何沿用碰撞箱取景。
    Matrix4f fit(Matrix4f projection, float centerX, float centerY, float size) {
        var low = new Vector3f();
        var high = new Vector3f();
        var stack = new PoseStack();
        for (Layer layer : layers) {
            stack.last().set(layer.pose);
            layer.root.visit(stack, (pose, path, index, cube) -> {
                pose.pose().transformAab(cube.minX / 16, cube.minY / 16, cube.minZ / 16,
                        cube.maxX / 16, cube.maxY / 16, cube.maxZ / 16, low, high);
                min.min(low);
                max.max(high);
            });
        }
        float extent = Math.max(max.x - min.x, max.y - min.y);
        if (!Float.isFinite(extent) || extent < 0.001F) return projection;
        float scale = size / extent;
        return projection.translate(centerX, centerY, 0.0F)
                .scale(scale, scale, 1.0F)
                .translate(-(max.x + min.x) / 2, -(max.y + min.y) / 2, 0.0F);
    }

    private record Layer(ModelPart root, PoseStack.Pose pose) {
    }
}
