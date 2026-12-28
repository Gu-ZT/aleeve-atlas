package dev.dubhe.map.client.radar;

import com.mojang.blaze3d.GpuFormat;
import com.mojang.blaze3d.ProjectionType;
import com.mojang.blaze3d.pipeline.TextureTarget;
import com.mojang.blaze3d.platform.Lighting;
import com.mojang.blaze3d.systems.RenderSystem;
import com.mojang.blaze3d.textures.FilterMode;
import com.mojang.blaze3d.textures.GpuTexture;
import com.mojang.blaze3d.textures.GpuTextureView;
import com.mojang.blaze3d.vertex.PoseStack;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.GuiGraphicsExtractor;
import net.minecraft.client.gui.render.GuiRenderer;
import net.minecraft.client.gui.render.TextureSetup;
import net.minecraft.client.renderer.Projection;
import net.minecraft.client.renderer.ProjectionMatrixBuffer;
import net.minecraft.client.renderer.RenderPipelines;
import net.minecraft.client.renderer.entity.state.EntityRenderState;
import net.minecraft.client.renderer.feature.FeatureRenderDispatcher;
import net.minecraft.client.renderer.state.gui.BlitRenderState;
import net.minecraft.client.renderer.state.level.CameraRenderState;
import org.joml.Matrix3x2f;
import org.joml.Matrix4f;
import org.joml.Quaternionf;
import org.jspecify.annotations.Nullable;

/// 单张 512×512 图集，配合 32×32 离屏瓦片渲染后复制入对应槽位，无 GPU 回读或逐实体纹理。
final class RadarIconAtlas implements AutoCloseable {
    private static final int COLUMNS = 16;
    private static final int TILE = 32;
    private static final int SIZE = COLUMNS * TILE;
    static final int CAPACITY = COLUMNS * COLUMNS;

    private final TextureTarget tileTarget = new TextureTarget("Atlas radar tile", TILE, TILE,
            true, GpuFormat.RGBA8_UNORM);
    private final GpuTexture atlasTexture;
    private final GpuTextureView atlasView;
    private final TextureSetup texture;
    private final Projection projection = new Projection();
    private final ProjectionMatrixBuffer projectionBuffer = new ProjectionMatrixBuffer("Atlas radar icons");
    private @Nullable FeatureRenderDispatcher features;

    RadarIconAtlas() {
        var device = RenderSystem.getDevice();
        this.atlasTexture = device.createTexture("Atlas radar icons",
                GpuTexture.USAGE_COPY_DST | GpuTexture.USAGE_TEXTURE_BINDING | GpuTexture.USAGE_RENDER_ATTACHMENT,
                GpuFormat.RGBA8_UNORM, SIZE, SIZE, 1, 1);
        device.createCommandEncoder().clearColorTexture(this.atlasTexture, GuiRenderer.CLEAR_COLOR);
        this.atlasView = device.createTextureView(this.atlasTexture);
        this.texture = TextureSetup.singleTexture(this.atlasView,
                RenderSystem.getSamplerCache().getClampToEdge(FilterMode.LINEAR));
        this.projection.setupOrtho(-1000.0F, 1000.0F, TILE, TILE, true);
    }

    void draw(GuiGraphicsExtractor graphics, int index, double x, double y, int size) {
        float step = 1.0F / COLUMNS;
        // 线性采样只到本格最外侧像素的中心，避免混入相邻实体的颜色。
        float inset = 0.5F / SIZE;
        float u = (index % COLUMNS) * step;
        float v = 1.0F - (index / COLUMNS) * step;
        int half = size / 2;
        graphics.submitGuiElementRenderState(new BlitRenderState(RenderPipelines.GUI_TEXTURED_PREMULTIPLIED_ALPHA,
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
        pose.translate(TILE / 2.0F, TILE / 2.0F, 0.0F);
        pose.scale(scale, scale, -scale);
        Quaternionf view = new Quaternionf().rotateX(-0.24F).rotateY(0.58F);
        pose.mulPose(new Quaternionf().rotateZ((float) Math.PI).mul(view));
        pose.translate(0.0F, -state.boundingBoxHeight / 2.0F, 0.0F);
        CameraRenderState camera = new CameraRenderState();
        camera.orientation = view.conjugate().rotateY((float) Math.PI);

        Minecraft minecraft = Minecraft.getInstance();
        var gameRenderer = minecraft.gameRenderer;
        var lights = RenderSystem.getShaderLights();
        RenderSystem.backupProjectionMatrix();
        RenderSystem.getModelViewStack().pushMatrix();
        var prevColor = RenderSystem.outputColorTextureOverride;
        var prevDepth = RenderSystem.outputDepthTextureOverride;
        try {
            gameRenderer.lighting().setupFor(Lighting.Entry.ENTITY_IN_UI);
            RadarIconGeometry nodes = new RadarIconGeometry();
            minecraft.getEntityRenderDispatcher().submit(state, camera, 0, 0, 0, pose, nodes);
            if (nodes.getSubmitsPerOrder().isEmpty()) return false;
            // 模组模型可能在准备顶点时抛异常，隔离其 FeatureRenderDispatcher，避免污染原版下一次绘制。
            if (features == null) {
                features = new FeatureRenderDispatcher(gameRenderer.renderBuffers(), minecraft.getModelManager(),
                        minecraft.getAtlasManager(), minecraft.font, gameRenderer.gameRenderState());
            }
            var matrix = nodes.fit(projection.getMatrix(new Matrix4f()),
                    TILE / 2.0F, TILE / 2.0F, TILE - 4);
            var encoder = RenderSystem.getDevice().createCommandEncoder();
            encoder.clearColorAndDepthTextures(tileTarget.getColorTexture(), GuiRenderer.CLEAR_COLOR,
                    tileTarget.getDepthTexture(), 0.0);
            RenderSystem.setProjectionMatrix(projectionBuffer.getBuffer(matrix), ProjectionType.ORTHOGRAPHIC);
            RenderSystem.outputColorTextureOverride = tileTarget.getColorTextureView();
            RenderSystem.outputDepthTextureOverride = tileTarget.getDepthTextureView();
            features.renderAllFeatures(nodes);
            encoder.copyTextureToTexture(tileTarget.getColorTexture(), atlasTexture,
                    0, left, SIZE - top - TILE, 0, 0, TILE, TILE);
            return true;
        } catch (RuntimeException exception) {
            closeFeatures();
            throw exception;
        } finally {
            RenderSystem.outputColorTextureOverride = prevColor;
            RenderSystem.outputDepthTextureOverride = prevDepth;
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
        atlasView.close();
        atlasTexture.close();
        tileTarget.destroyBuffers();
    }
}
