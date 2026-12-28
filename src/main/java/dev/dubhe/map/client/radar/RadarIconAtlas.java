package dev.dubhe.map.client.radar;

import com.mojang.blaze3d.pipeline.TextureTarget;
import com.mojang.blaze3d.platform.Lighting;
import com.mojang.blaze3d.systems.RenderSystem;
import com.mojang.blaze3d.vertex.PoseStack;
import com.mojang.blaze3d.vertex.VertexSorting;
import dev.dubhe.map.AleeveAtlas;
import dev.dubhe.map.client.map.AtlasGui;
import dev.dubhe.map.client.map.AtlasRenderPipelines;
import dev.dubhe.map.client.map.ManagedGpuTexture;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.GuiGraphics;
import net.minecraft.client.renderer.LightTexture;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.world.entity.Entity;
import org.joml.Matrix4f;
import org.joml.Quaternionf;
import org.lwjgl.opengl.GL11;
import org.lwjgl.opengl.GL30;

/// 单张 512×512 OpenGL 图集，配合 32×32 离屏 FBO 渲染后翻转 Y 轴复制到槽位。
final class RadarIconAtlas implements AutoCloseable {
    private static final int COLUMNS = 16;
    private static final int TILE = 32;
    private static final int SIZE = COLUMNS * TILE;
    static final int CAPACITY = COLUMNS * COLUMNS;
    private static final ResourceLocation ATLAS_ID = AleeveAtlas.id("radar_icon_atlas");

    private final TextureTarget tileTarget = new TextureTarget(TILE, TILE, true, Minecraft.ON_OSX);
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
        AtlasGui.blit(graphics, AtlasRenderPipelines.GUI_TEXTURED, ATLAS_ID,
                -half, -half, (float) left, (float) top,
                size, size, TILE, TILE, SIZE, SIZE);
        graphics.pose().popPose();
    }

    boolean bake(Entity entity, int index) {
        float bbHeight = entity.getBbHeight();
        float bbWidth = entity.getBbWidth();
        float extent = Math.max(bbHeight + 0.2F * bbWidth, 1.35F * bbWidth);
        if (!Float.isFinite(extent)) return false;
        int left = (index % COLUMNS) * TILE;
        int top = (index / COLUMNS) * TILE;
        float scale = (TILE - 4) / Math.max(0.1F, extent);
        PoseStack pose = new PoseStack();
        pose.translate(TILE / 2.0F, TILE / 2.0F, 0.0F);
        pose.scale(scale, scale, -scale);
        Quaternionf view = new Quaternionf().rotateX(-0.24F).rotateY(0.58F);
        pose.mulPose(new Quaternionf().rotateZ((float) Math.PI).mul(view));
        pose.translate(0.0F, -bbHeight / 2.0F, 0.0F);

        Minecraft minecraft = Minecraft.getInstance();
        var dispatcher = minecraft.getEntityRenderDispatcher();
        var buffers = minecraft.renderBuffers();
        RenderSystem.backupProjectionMatrix();
        var modelView = RenderSystem.getModelViewStack();
        modelView.pushMatrix();
        boolean scissorWasEnabled = GL11.glIsEnabled(GL11.GL_SCISSOR_TEST);
        try {
            dispatcher.overrideCameraOrientation(view.conjugate().rotateY((float) Math.PI));
            dispatcher.setRenderShadow(false);
            RadarIconGeometry measure = new RadarIconGeometry();
            dispatcher.render(entity, 0.0, 0.0, 0.0, 0.0F, 0.0F, pose, measure, LightTexture.FULL_BRIGHT);
            if (measure.isEmpty()) return false;
            Matrix4f fit = measure.fit(new Matrix4f(), TILE / 2.0F, TILE / 2.0F, TILE - 4);

            if (scissorWasEnabled) GL11.glDisable(GL11.GL_SCISSOR_TEST);
            tileTarget.setClearColor(0.0F, 0.0F, 0.0F, 0.0F);
            tileTarget.clear(Minecraft.ON_OSX);
            tileTarget.bindWrite(true);
            Matrix4f ortho = new Matrix4f().setOrtho(0.0F, TILE, TILE, 0.0F, -1000.0F, 1000.0F);
            RenderSystem.setProjectionMatrix(ortho, VertexSorting.ORTHOGRAPHIC_Z);
            modelView.identity().mul(fit);
            RenderSystem.applyModelViewMatrix();
            Lighting.setupForEntityInInventory();
            dispatcher.render(entity, 0.0, 0.0, 0.0, 0.0F, 0.0F, pose, buffers.bufferSource(), LightTexture.FULL_BRIGHT);
            buffers.bufferSource().endBatch();
            blitTileFlipped(tileTarget.frameBufferId, atlasTexture.glId(), left, top);
            return true;
        } finally {
            dispatcher.setRenderShadow(true);
            minecraft.getMainRenderTarget().bindWrite(true);
            if (scissorWasEnabled) GL11.glEnable(GL11.GL_SCISSOR_TEST);
            modelView.popMatrix();
            RenderSystem.applyModelViewMatrix();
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

    @Override
    public void close() {
        Minecraft.getInstance().getTextureManager().release(ATLAS_ID);
        atlasTexture.close();
        tileTarget.destroyBuffers();
    }
}
