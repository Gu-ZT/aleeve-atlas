package dev.dubhe.map.client.radar;

import com.mojang.blaze3d.ProjectionType;
import com.mojang.blaze3d.pipeline.TextureTarget;
import com.mojang.blaze3d.platform.Lighting;
import com.mojang.blaze3d.systems.RenderSystem;
import com.mojang.blaze3d.vertex.PoseStack;
import com.mojang.renderpearl.api.GpuFormat;
import com.mojang.renderpearl.api.commands.RenderPass;
import com.mojang.renderpearl.api.textures.FilterMode;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.GuiGraphicsExtractor;
import net.minecraft.client.gui.GuiPipeline;
import net.minecraft.client.gui.render.GuiRenderer;
import net.minecraft.client.gui.render.TextureSetup;
import net.minecraft.client.renderer.Projection;
import net.minecraft.client.renderer.ProjectionMatrixBuffer;
import net.minecraft.client.renderer.RenderPassLayouts;
import net.minecraft.client.renderer.entity.state.EntityRenderState;
import net.minecraft.client.renderer.feature.FeatureRenderDispatcher;
import net.minecraft.client.renderer.state.gui.BlitRenderState;
import net.minecraft.client.renderer.state.level.CameraRenderState;
import org.joml.Matrix3x2f;
import org.joml.Matrix4f;
import org.joml.Quaternionf;
import org.jspecify.annotations.Nullable;

import java.util.Optional;
import java.util.OptionalDouble;

/// 单张 512×512 图集，含深度共占 2 MiB。模型直接画入所属区域，无 GPU 回读或逐实体纹理。
final class RadarIconAtlas implements AutoCloseable {
    private static final int COLUMNS = 16;
    private static final int TILE = 32;
    private static final int SIZE = COLUMNS * TILE;
    static final int CAPACITY = COLUMNS * COLUMNS;

    private final TextureTarget target = new TextureTarget("Atlas radar icons", SIZE, SIZE,
            GpuFormat.RGBA8_UNORM, GpuFormat.D32_FLOAT);
    private final TextureSetup texture = TextureSetup.singleTexture(target.getColorTextureView(),
            RenderSystem.getSamplerCache().getClampToEdge(FilterMode.LINEAR));
    private final Projection projection = new Projection();
    private final ProjectionMatrixBuffer projectionBuffer = new ProjectionMatrixBuffer("Atlas radar icons");
    private @Nullable FeatureRenderDispatcher features;

    RadarIconAtlas() {
        projection.setupOrtho(-1000.0F, 1000.0F, SIZE, SIZE, true);
    }

    void draw(GuiGraphicsExtractor graphics, int index, double x, double y, int size) {
        float step = 1.0F / COLUMNS;
        // 线性采样只到本格最外侧像素的中心，避免混入相邻实体的颜色。
        float inset = 0.5F / SIZE;
        float u = (index % COLUMNS) * step;
        float v = 1.0F - (index / COLUMNS) * step;
        int half = size / 2;
        graphics.submitGuiElementRenderState(new BlitRenderState(GuiPipeline.TEXTURED_PREMULTIPLIED_ALPHA,
                texture, new Matrix3x2f(graphics.pose()).translate((float) x, (float) y),
                -half, -half, half, half, u + inset, u + step - inset, v - inset, v - step + inset,
                -1, graphics.peekScissorStack()));
    }

    boolean bake(EntityRenderState state, int index) {
        float extent = Math.max(state.boundingBoxHeight + 0.2F * state.boundingBoxWidth,
                1.35F * state.boundingBoxWidth);
        if (!Float.isFinite(extent)) return false;
        int left = index % COLUMNS * TILE;
        int top = index / COLUMNS * TILE;
        float scale = (TILE - 4) / Math.max(0.1F, extent);
        PoseStack pose = new PoseStack();
        pose.translate(left + TILE / 2.0F, top + TILE / 2.0F, 0.0F);
        pose.scale(scale, scale, -scale);
        Quaternionf view = new Quaternionf().rotateX(-0.24F).rotateY(0.58F);
        pose.rotate(new Quaternionf().rotateZ((float) Math.PI).mul(view));
        pose.translate(0.0F, -state.boundingBoxHeight / 2.0F, 0.0F);
        CameraRenderState camera = new CameraRenderState();
        camera.orientation = view.conjugate().rotateY((float) Math.PI);

        Minecraft minecraft = Minecraft.getInstance();
        var gameRenderer = minecraft.gameRenderer;
        var lights = RenderSystem.getShaderLights();
        RenderSystem.backupProjectionMatrix();
        RenderSystem.getModelViewStack().pushMatrix();
        try {
            gameRenderer.lighting().setupFor(Lighting.Entry.ENTITY_IN_UI);
            RadarIconGeometry nodes = new RadarIconGeometry();
            minecraft.getEntityRenderDispatcher().submit(state, camera, 0, 0, 0, pose, nodes);
            // 模组模型可能在准备顶点时抛异常，隔离其 PreparedFrame，避免污染原版下一次绘制。
            if (features == null) {
                features = new FeatureRenderDispatcher(gameRenderer.renderBuffers(), minecraft.getModelManager(),
                        minecraft.getAtlasManager(), minecraft.font, gameRenderer.gameRenderState());
            }
            try (var frame = features.prepareFrame(nodes)) {
                if (frame.isEmpty()) return false;
                var matrix = nodes.fit(projection.getMatrix(new Matrix4f()),
                        left + TILE / 2.0F, top + TILE / 2.0F, TILE - 4);
                RenderSystem.setProjectionMatrix(projectionBuffer.getBuffer(matrix), ProjectionType.ORTHOGRAPHIC);
                var area = new RenderPass.RenderArea(left, SIZE - top - TILE, TILE, TILE);
                try (var pass = RenderSystem.getDevice().createCommandEncoder().createRenderPass(
                        () -> "Bake radar icon", RenderPassLayouts.COLOR_DEPTH,
                        target.getColorTextureView(), Optional.of(GuiRenderer.CLEAR_COLOR),
                        target.getDepthTextureView(), OptionalDouble.of(0.0), area)) {
                    RenderSystem.bindDefaultUniforms(pass);
                    FeatureRenderDispatcher.renderAllFeatures(pass, frame);
                }
                return true;
            }
        } catch (RuntimeException exception) {
            gameRenderer.renderBuffers().stagedVertexBuffer().endDraw();
            closeFeatures();
            throw exception;
        } finally {
            RenderSystem.getModelViewStack().popMatrix();
            RenderSystem.restoreProjectionMatrix();
            RenderSystem.setShaderLights(lights);
        }
    }

    private void closeFeatures() {
        if (features != null) {
            features.close();
            features = null;
        }
    }

    @Override
    public void close() {
        closeFeatures();
        projectionBuffer.close();
        target.destroyBuffers();
    }
}
