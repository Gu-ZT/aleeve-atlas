package dev.dubhe.map.client.map;

import com.mojang.blaze3d.platform.GlStateManager;
import com.mojang.blaze3d.systems.RenderSystem;
import com.mojang.blaze3d.vertex.BufferUploader;
import com.mojang.blaze3d.vertex.Tesselator;
import com.mojang.blaze3d.vertex.VertexConsumer;
import com.mojang.blaze3d.vertex.VertexFormat;
import dev.dubhe.map.config.AtlasClientConfig;
import dev.dubhe.map.config.MinimapBorderStyle;
import dev.dubhe.map.util.ColorUtil;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.GuiGraphics;
import net.minecraft.resources.ResourceLocation;
import org.joml.Matrix3x2f;
import org.joml.Matrix3x2fc;
import org.joml.Matrix4f;
import org.joml.Vector2f;

/// 固定在屏幕上的四边形。仅反向旋转地形 UV，边框和渐隐距离始终使用面板局部坐标。
record MinimapRenderState(ResourceLocation mapTextureId, ResourceLocation frameTextureId,
        MinimapLayout layout, Matrix3x2fc terrainUv, float brightness,
        boolean circular, int style, int borderColor, int sky) {
    private static final ResourceLocation WINDOW = ResourceLocation.withDefaultNamespace("textures/gui/advancements/window.png");

    MinimapRenderState(ResourceLocation mapTextureId, ResourceLocation frameTextureId,
            MinimapLayout layout, Matrix3x2fc terrainUv, float brightness,
            boolean circular, int style, int borderColor) {
        this(mapTextureId, frameTextureId, layout, terrainUv, brightness, circular, style, borderColor,
                IsoLighting.FLAT_MAP);
    }

    static MinimapRenderState create(MapTexture texture,
            MinimapLayout layout, AtlasClientConfig.Minimap config, boolean circular,
            float rotationDegrees, float brightness) {
        ResourceLocation frameId = config.borderStyle == MinimapBorderStyle.VANILLA ? WINDOW : texture.textureId();
        var uv = terrainUv(texture.uvStartX(layout.centerWorldX(), 0),
                texture.uvStartZ(layout.centerWorldZ(), 0), layout.coveredBlocks(), rotationDegrees);
        int style = styleCode(config);
        int color = borderColor(config);
        return new MinimapRenderState(texture.textureId(), frameId, layout, uv, brightness, circular, style, color);
    }

    /// 2.5D 模式小地图绘制状态：强制固定北向（旋转角为 0），复用同一套圆/方遮罩与边框管线。
    static MinimapRenderState createIso(dev.dubhe.map.client.iso.IsoMinimapTexture texture, MinimapLayout layout,
            AtlasClientConfig.Minimap config, boolean circular, float brightness) {
        ResourceLocation frameId = config.borderStyle == MinimapBorderStyle.VANILLA ? WINDOW : texture.textureId();
        double centerU = dev.dubhe.map.iso.IsoProjection.u(layout.centerWorldX());
        double centerV = dev.dubhe.map.iso.IsoProjection.v(layout.centerWorldY(), layout.centerWorldZ());
        double coveredPixels = layout.coveredBlocks() * dev.dubhe.map.iso.IsoProjection.PIXELS_PER_UNIT;
        var uv = new Matrix3x2f()
                .translation((float) (texture.uvCenterX(centerU) / dev.dubhe.map.client.iso.IsoMinimapTexture.PIXELS),
                        (float) (texture.uvCenterY(centerV) / dev.dubhe.map.client.iso.IsoMinimapTexture.PIXELS))
                .scale((float) (coveredPixels / (2.0 * dev.dubhe.map.client.iso.IsoMinimapTexture.PIXELS)));
        int style = styleCode(config);
        int color = borderColor(config);
        return new MinimapRenderState(texture.textureId(), frameId, layout, uv, brightness, circular, style, color,
                IsoLighting.current(Minecraft.getInstance()));
    }

    private static int styleCode(AtlasClientConfig.Minimap config) {
        return switch (config.borderStyle) {
            case SOLID -> 0;
            case VANILLA -> 1;
            case FADE -> 2;
        };
    }

    private static int borderColor(AtlasClientConfig.Minimap config) {
        return config.borderStyle == MinimapBorderStyle.SOLID
                ? ColorUtil.parseRgba(config.solidBorderColor, MinimapBorderStyle.DEFAULT_COLOR)
                : MinimapBorderStyle.DEFAULT_COLOR;
    }

    /// 将面板上的 [-1, 1] 坐标变换到地图纹理，保留玩家位置和缩放的小数部分。
    static Matrix3x2f terrainUv(double centerX, double centerZ, double coveredBlocks, float rotationDegrees) {
        return new Matrix3x2f()
                .translation((float) (centerX / MapTexture.PIXELS), (float) (centerZ / MapTexture.PIXELS))
                .rotate((float) Math.toRadians(-rotationDegrees))
                .scale((float) (coveredBlocks / (2 * MapTexture.PIXELS)));
    }

    void draw(GuiGraphics graphics) {
        Matrix4f pose = new Matrix4f(graphics.pose().last().pose());
        graphics.drawSpecial(buffers -> {
            var textures = Minecraft.getInstance().getTextureManager();
            int mapTex = textures.getTexture(this.mapTextureId).getId();
            var frameTexture = textures.getTexture(this.frameTextureId);
            if (this.style == 1) {
                frameTexture.setFilter(true, false);
            }
            int frameTex = frameTexture.getId();
            RenderSystem.enableBlend();
            RenderSystem.blendFuncSeparate(
                    GlStateManager.SourceFactor.ONE,
                    GlStateManager.DestFactor.ONE_MINUS_SRC_ALPHA,
                    GlStateManager.SourceFactor.ONE,
                    GlStateManager.DestFactor.ONE_MINUS_SRC_ALPHA);
            RenderSystem.disableDepthTest();
            RenderSystem.disableCull();
            RenderSystem.setShader(AtlasRenderPipelines.MINIMAP);
            RenderSystem.setShaderTexture(0, mapTex);
            RenderSystem.setShaderTexture(1, frameTex);
            var builder = Tesselator.getInstance().begin(VertexFormat.Mode.QUADS, AtlasRenderPipelines.MINIMAP_FORMAT);
            this.buildVertices(builder, pose);
            BufferUploader.drawWithShader(builder.buildOrThrow());
            RenderSystem.defaultBlendFunc();
            RenderSystem.enableCull();
            RenderSystem.enableDepthTest();
        });
    }

    void buildVertices(VertexConsumer vertices, Matrix4f pose) {
        vertex(vertices, pose, -1, -1);
        vertex(vertices, pose, -1, 1);
        vertex(vertices, pose, 1, 1);
        vertex(vertices, pose, 1, -1);
    }

    private void vertex(VertexConsumer vertices, Matrix4f pose, int dx, int dy) {
        int size = layout.size();
        Vector2f uv = terrainUv.transformPosition(dx, dy, new Vector2f());
        int x = dx < 0 ? layout.x() : layout.x() + size;
        int y = dy < 0 ? layout.y() : layout.y() + size;
        int brightnessByte = Math.round(Math.clamp(brightness, 0.0F, 1.0F) * 255.0F);
        int packedFlags = (style << 1) | (circular ? 1 : 0) | (brightnessByte << 3);
        float packedBorder = (float) Math.clamp((layout.borderWidth() * 4.0 + 0.5) / 127.0, 0.0, 1.0);
        vertices.addVertex(pose, x, y, 0.0F)
                .setColor(borderColor).setUv(uv.x, uv.y)
                .setUv1(dx * size, dy * size).setUv2(packedFlags, sky)
                .setNormal(packedBorder, 0.0F, 0.0F);
    }
}
