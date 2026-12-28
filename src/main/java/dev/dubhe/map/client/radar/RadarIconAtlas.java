package dev.dubhe.map.client.radar;

import com.mojang.blaze3d.ProjectionType;
import com.mojang.blaze3d.pipeline.TextureTarget;
import com.mojang.blaze3d.platform.Lighting;
import com.mojang.blaze3d.systems.RenderSystem;
import com.mojang.blaze3d.textures.AddressMode;
import com.mojang.blaze3d.textures.FilterMode;
import com.mojang.blaze3d.textures.GpuTexture;
import com.mojang.blaze3d.textures.GpuTextureView;
import com.mojang.blaze3d.textures.TextureFormat;
import com.mojang.blaze3d.vertex.PoseStack;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.GuiGraphics;
import net.minecraft.client.gui.render.TextureSetup;
import net.minecraft.client.gui.render.state.BlitRenderState;
import net.minecraft.client.renderer.CachedOrthoProjectionMatrixBuffer;
import net.minecraft.client.renderer.LightTexture;
import net.minecraft.client.renderer.RenderPipelines;
import net.minecraft.client.renderer.entity.state.EntityRenderState;
import org.joml.Matrix3x2f;
import org.joml.Matrix4f;
import org.joml.Quaternionf;

/// 单张 512×512 图集，配合 32×32 离屏瓦片渲染后复制入对应槽位，无 GPU 回读或逐实体纹理。
final class RadarIconAtlas implements AutoCloseable {
    private static final int COLUMNS = 16;
    private static final int TILE = 32;
    private static final int SIZE = COLUMNS * TILE;
    static final int CAPACITY = COLUMNS * COLUMNS;

    private final TextureTarget tileTarget = new TextureTarget("Atlas radar tile", TILE, TILE, true);
    private final GpuTexture atlasTexture;
    private final GpuTextureView atlasView;
    private final TextureSetup texture;
    private final CachedOrthoProjectionMatrixBuffer projectionBuffer =
            new CachedOrthoProjectionMatrixBuffer("Atlas radar icons", -1000.0F, 1000.0F, true);

    RadarIconAtlas() {
        var device = RenderSystem.getDevice();
        this.atlasTexture = device.createTexture("Atlas radar icons",
                GpuTexture.USAGE_COPY_DST | GpuTexture.USAGE_TEXTURE_BINDING | GpuTexture.USAGE_RENDER_ATTACHMENT,
                TextureFormat.RGBA8, SIZE, SIZE, 1, 1);
        this.atlasTexture.setAddressMode(AddressMode.CLAMP_TO_EDGE);
        this.atlasTexture.setTextureFilter(FilterMode.LINEAR, false);
        device.createCommandEncoder().clearColorTexture(this.atlasTexture, 0);
        this.atlasView = device.createTextureView(this.atlasTexture);
        this.texture = TextureSetup.singleTexture(this.atlasView);
    }

    void draw(GuiGraphics graphics, int index, double x, double y, int size) {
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

        Minecraft minecraft = Minecraft.getInstance();
        var dispatcher = minecraft.getEntityRenderDispatcher();
        var gameRenderer = minecraft.gameRenderer;
        var buffers = minecraft.renderBuffers();
        var lights = RenderSystem.getShaderLights();
        RenderSystem.backupProjectionMatrix();
        var modelView = RenderSystem.getModelViewStack();
        modelView.pushMatrix();
        var prevColor = RenderSystem.outputColorTextureOverride;
        var prevDepth = RenderSystem.outputDepthTextureOverride;
        try {
            dispatcher.overrideCameraOrientation(view.conjugate().rotateY((float) Math.PI));
            dispatcher.setRenderShadow(false);
            RadarIconGeometry measure = new RadarIconGeometry();
            dispatcher.render(state, 0.0, 0.0, 0.0, pose, measure, LightTexture.FULL_BRIGHT);
            if (measure.isEmpty()) return false;
            Matrix4f fit = measure.fit(new Matrix4f(), TILE / 2.0F, TILE / 2.0F, TILE - 4);

            gameRenderer.getLighting().setupFor(Lighting.Entry.ENTITY_IN_UI);
            var encoder = RenderSystem.getDevice().createCommandEncoder();
            encoder.clearColorAndDepthTextures(tileTarget.getColorTexture(), 0,
                    tileTarget.getDepthTexture(), 1.0);
            modelView.identity().mul(fit);
            RenderSystem.setProjectionMatrix(projectionBuffer.getBuffer(TILE, TILE), ProjectionType.ORTHOGRAPHIC);
            RenderSystem.outputColorTextureOverride = tileTarget.getColorTextureView();
            RenderSystem.outputDepthTextureOverride = tileTarget.getDepthTextureView();
            dispatcher.render(state, 0.0, 0.0, 0.0, pose, buffers.bufferSource(), LightTexture.FULL_BRIGHT);
            buffers.bufferSource().endBatch();
            encoder.copyTextureToTexture(tileTarget.getColorTexture(), atlasTexture,
                    0, left, SIZE - top - TILE, 0, 0, TILE, TILE);
            return true;
        } finally {
            dispatcher.setRenderShadow(true);
            RenderSystem.outputColorTextureOverride = prevColor;
            RenderSystem.outputDepthTextureOverride = prevDepth;
            modelView.popMatrix();
            RenderSystem.restoreProjectionMatrix();
            RenderSystem.setShaderLights(lights);
        }
    }

    @Override
    public void close() {
        projectionBuffer.close();
        atlasView.close();
        atlasTexture.close();
        tileTarget.destroyBuffers();
    }
}
