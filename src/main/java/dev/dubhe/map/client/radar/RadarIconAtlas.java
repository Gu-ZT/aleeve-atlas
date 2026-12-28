package dev.dubhe.map.client.radar;

import com.mojang.blaze3d.ProjectionType;
import com.mojang.blaze3d.pipeline.TextureTarget;
import com.mojang.blaze3d.platform.Lighting;
import com.mojang.blaze3d.systems.RenderSystem;
import com.mojang.blaze3d.vertex.BufferBuilder;
import com.mojang.blaze3d.vertex.BufferUploader;
import com.mojang.blaze3d.vertex.ByteBufferBuilder;
import com.mojang.blaze3d.vertex.MeshData;
import com.mojang.blaze3d.vertex.PoseStack;
import com.mojang.blaze3d.vertex.VertexConsumer;
import dev.dubhe.map.AleeveAtlas;
import dev.dubhe.map.client.map.AtlasRenderPipelines;
import dev.dubhe.map.client.map.ManagedGpuTexture;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.GuiGraphics;
import net.minecraft.client.renderer.FogParameters;
import net.minecraft.client.renderer.LightTexture;
import net.minecraft.client.renderer.MultiBufferSource;
import net.minecraft.client.renderer.RenderType;
import net.minecraft.client.renderer.entity.EntityRenderer;
import net.minecraft.client.renderer.entity.state.EntityRenderState;
import net.minecraft.resources.ResourceLocation;
import org.joml.Matrix4f;
import org.joml.Quaternionf;
import org.lwjgl.opengl.GL11;
import org.lwjgl.opengl.GL30;

import java.util.LinkedHashMap;
import java.util.Map;

/// 单张 512×512 OpenGL 图集，配合 32×32 离屏 FBO 渲染后翻转 Y 轴复制到槽位。
final class RadarIconAtlas implements AutoCloseable {
    private static final int COLUMNS = 16;
    private static final int TILE = 32;
    private static final int SIZE = COLUMNS * TILE;
    static final int CAPACITY = COLUMNS * COLUMNS;
    private static final ResourceLocation ATLAS_ID = AleeveAtlas.id("radar_icon_atlas");

    private final TextureTarget tileTarget = new TextureTarget(TILE, TILE, true);
    private final ManagedGpuTexture atlasTexture;

    RadarIconAtlas() {
        this.atlasTexture = ManagedGpuTexture.createEmpty(SIZE, SIZE, true, true);
        this.atlasTexture.clear();
        this.atlasTexture.register(ATLAS_ID);
    }

    void draw(GuiGraphics graphics, int index, double x, double y, int size) {
        int left = (index % COLUMNS) * TILE;
        int top = (index / COLUMNS) * TILE;
        int half = size / 2;
        graphics.pose().pushPose();
        graphics.pose().translate((float) x, (float) y, 0.0F);
        graphics.blit(AtlasRenderPipelines.GUI_TEXTURED, ATLAS_ID,
                -half, -half, (float) left, (float) top,
                size, size, TILE, TILE, SIZE, SIZE);
        graphics.pose().popPose();
    }

    @SuppressWarnings("unchecked")
    boolean bake(EntityRenderer<?, ?> renderer, EntityRenderState state, int index) {
        EntityRenderer<?, EntityRenderState> typedRenderer = (EntityRenderer<?, EntityRenderState>) renderer;
        float extent = Math.max(state.boundingBoxHeight + 0.2F * state.boundingBoxWidth,
                1.35F * state.boundingBoxWidth);
        if (!Float.isFinite(extent)) return false;
        int left = (index % COLUMNS) * TILE;
        int top = (index / COLUMNS) * TILE;
        float scale = (TILE - 4) / Math.max(0.1F, extent);
        PoseStack pose = new PoseStack();
        pose.translate(TILE / 2.0F, TILE / 2.0F, 0.0F);
        pose.scale(scale, scale, -scale);
        Quaternionf view = new Quaternionf().rotateX(-0.24F).rotateY(0.58F);
        pose.mulPose(new Quaternionf().rotateZ((float) Math.PI).mul(view));
        pose.translate(0.0F, -state.boundingBoxHeight / 2.0F, 0.0F);

        Minecraft minecraft = Minecraft.getInstance();
        var dispatcher = minecraft.getEntityRenderDispatcher();
        RenderSystem.backupProjectionMatrix();
        FogParameters prevFog = RenderSystem.getShaderFog();
        var modelView = RenderSystem.getModelViewStack();
        modelView.pushMatrix();
        boolean scissorWasEnabled = GL11.glIsEnabled(GL11.GL_SCISSOR_TEST);
        try (TileBuffers buffers = new TileBuffers()) {
            dispatcher.overrideCameraOrientation(view.conjugate().rotateY((float) Math.PI));
            dispatcher.setRenderShadow(false);
            RadarIconGeometry measure = new RadarIconGeometry();
            typedRenderer.render(state, pose, measure, LightTexture.FULL_BRIGHT);
            if (measure.isEmpty()) return false;
            Matrix4f fit = measure.fit(new Matrix4f(), TILE / 2.0F, TILE / 2.0F, TILE - 4);

            if (scissorWasEnabled) GL11.glDisable(GL11.GL_SCISSOR_TEST);
            tileTarget.setClearColor(0.0F, 0.0F, 0.0F, 0.0F);
            tileTarget.clear();
            tileTarget.bindWrite(true);
            Matrix4f ortho = new Matrix4f().setOrtho(0.0F, TILE, TILE, 0.0F, -1000.0F, 1000.0F);
            RenderSystem.setProjectionMatrix(ortho, ProjectionType.ORTHOGRAPHIC);
            RenderSystem.setShaderFog(FogParameters.NO_FOG);
            modelView.identity().mul(fit);
            Lighting.setupForEntityInInventory();
            typedRenderer.render(state, pose, buffers, LightTexture.FULL_BRIGHT);
            buffers.drawTo(tileTarget);
            blitTileFlipped(tileTarget.frameBufferId, atlasTexture.glId(), left, top);
            return true;
        } finally {
            dispatcher.setRenderShadow(true);
            minecraft.getMainRenderTarget().bindWrite(true);
            if (scissorWasEnabled) GL11.glEnable(GL11.GL_SCISSOR_TEST);
            modelView.popMatrix();
            RenderSystem.setShaderFog(prevFog);
            RenderSystem.restoreProjectionMatrix();
            Lighting.setupFor3DItems();
        }
    }

    private static void blitTileFlipped(int srcFbo, int dstTexId, int dstX, int dstY) {
        int drawFbo = GL30.glGenFramebuffers();
        int prevRead = GL11.glGetInteger(GL30.GL_READ_FRAMEBUFFER_BINDING);
        int prevDraw = GL11.glGetInteger(GL30.GL_DRAW_FRAMEBUFFER_BINDING);
        try {
            GL30.glBindFramebuffer(GL30.GL_READ_FRAMEBUFFER, srcFbo);
            GL30.glBindFramebuffer(GL30.GL_DRAW_FRAMEBUFFER, drawFbo);
            GL30.glFramebufferTexture2D(GL30.GL_DRAW_FRAMEBUFFER, GL30.GL_COLOR_ATTACHMENT0,
                    GL11.GL_TEXTURE_2D, dstTexId, 0);
            // OpenGL FBO 原点在左下角，翻转源 Y 坐标使图集与 top-down GUI UV 一致。
            GL30.glBlitFramebuffer(0, TILE, TILE, 0,
                    dstX, dstY, dstX + TILE, dstY + TILE,
                    GL11.GL_COLOR_BUFFER_BIT, GL11.GL_NEAREST);
            GL30.glFramebufferTexture2D(GL30.GL_DRAW_FRAMEBUFFER, GL30.GL_COLOR_ATTACHMENT0,
                    GL11.GL_TEXTURE_2D, 0, 0);
        } finally {
            GL30.glBindFramebuffer(GL30.GL_READ_FRAMEBUFFER, prevRead);
            GL30.glBindFramebuffer(GL30.GL_DRAW_FRAMEBUFFER, prevDraw);
            GL30.glDeleteFramebuffers(drawFbo);
        }
    }

    /// 1.21.4 的 MAIN_TARGET 会在 setupRenderState 时重新绑定主窗口 FBO，因此手动提交并在其后重新绑定离屏 FBO。
    private static final class TileBuffers implements MultiBufferSource, AutoCloseable {
        private final Map<RenderType, Entry> entries = new LinkedHashMap<>();

        @Override
        public VertexConsumer getBuffer(RenderType type) {
            return entries.computeIfAbsent(type, t -> {
                ByteBufferBuilder allocator = new ByteBufferBuilder(t.bufferSize());
                return new Entry(allocator, new BufferBuilder(allocator, t.mode(), t.format()));
            }).builder;
        }

        void drawTo(TextureTarget target) {
            for (var item : entries.entrySet()) {
                RenderType type = item.getKey();
                Entry entry = item.getValue();
                MeshData mesh = entry.builder.build();
                if (mesh == null) continue;
                if (type.sortOnUpload()) {
                    mesh.sortQuads(entry.allocator, RenderSystem.getProjectionType().vertexSorting());
                }
                type.setupRenderState();
                target.bindWrite(true);
                BufferUploader.drawWithShader(mesh);
                type.clearRenderState();
            }
        }

        @Override
        public void close() {
            for (Entry entry : entries.values()) {
                entry.allocator.close();
            }
            entries.clear();
        }

        private record Entry(ByteBufferBuilder allocator, BufferBuilder builder) {
        }
    }

    @Override
    public void close() {
        Minecraft.getInstance().getTextureManager().release(ATLAS_ID);
        atlasTexture.close();
        tileTarget.destroyBuffers();
    }
}
