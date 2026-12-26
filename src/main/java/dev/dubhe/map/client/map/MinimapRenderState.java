package dev.dubhe.map.client.map;

import com.mojang.blaze3d.systems.RenderSystem;
import com.mojang.blaze3d.vertex.VertexConsumer;
import com.mojang.blaze3d.pipeline.RenderPipeline;
import com.mojang.blaze3d.textures.FilterMode;
import dev.dubhe.map.config.AtlasClientConfig;
import dev.dubhe.map.config.MinimapBorderStyle;
import dev.dubhe.map.util.ColorUtil;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.GuiGraphicsExtractor;
import net.minecraft.client.gui.navigation.ScreenRectangle;
import net.minecraft.client.gui.render.TextureSetup;
import net.minecraft.client.renderer.state.gui.GuiElementRenderState;
import net.minecraft.resources.Identifier;
import org.joml.Matrix3x2f;
import org.joml.Matrix3x2fc;
import org.joml.Vector2f;

/// 固定在屏幕上的四边形。仅反向旋转地形 UV，边框和渐隐距离始终使用面板局部坐标。
record MinimapRenderState(TextureSetup textureSetup, Matrix3x2fc pose, ScreenRectangle scissorArea,
        ScreenRectangle bounds, MinimapLayout layout, Matrix3x2fc terrainUv, float brightness,
        boolean circular, int style, int borderColor, int sky) implements GuiElementRenderState {
    private static final Identifier WINDOW = Identifier.withDefaultNamespace("textures/gui/advancements/window.png");

    MinimapRenderState(TextureSetup textureSetup, Matrix3x2fc pose, ScreenRectangle scissorArea,
            ScreenRectangle bounds, MinimapLayout layout, Matrix3x2fc terrainUv, float brightness,
            boolean circular, int style, int borderColor) {
        this(textureSetup, pose, scissorArea, bounds, layout, terrainUv, brightness, circular, style, borderColor,
                IsoLighting.FLAT_MAP);
    }

    static MinimapRenderState create(GuiGraphicsExtractor graphics, MapTexture texture,
            MinimapLayout layout, AtlasClientConfig.Minimap config, boolean circular,
            float rotationDegrees, float brightness) {
        var textures = Minecraft.getInstance().getTextureManager();
        var map = textures.getTexture(texture.textureId());
        // 双采样器管线要求两个槽位都有绑定；非原版风格不必加载进度窗口。
        var frame = config.borderStyle == MinimapBorderStyle.VANILLA ? textures.getTexture(WINDOW) : map;
        var setup = TextureSetup.doubleTexture(map.getTextureView(), map.getSampler(), frame.getTextureView(),
                RenderSystem.getSamplerCache().getClampToEdge(FilterMode.LINEAR));
        var pose = new Matrix3x2f(graphics.pose());
        var scissor = graphics.peekScissorStack();
        var bounds = new ScreenRectangle(layout.x(), layout.y(), layout.size(), layout.size())
                .transformMaxBounds(pose);
        var uv = terrainUv(texture.uvStartX(layout.centerWorldX(), 0),
                texture.uvStartZ(layout.centerWorldZ(), 0), layout.coveredBlocks(), rotationDegrees);
        int style = switch (config.borderStyle) {
            case SOLID -> 0;
            case VANILLA -> 1;
            case FADE -> 2;
        };
        int color = config.borderStyle == MinimapBorderStyle.SOLID
                ? ColorUtil.parseRgba(config.solidBorderColor, MinimapBorderStyle.DEFAULT_COLOR)
                : MinimapBorderStyle.DEFAULT_COLOR;
        return new MinimapRenderState(setup, pose, scissor, scissor == null ? bounds : scissor.intersection(bounds),
                layout, uv, brightness, circular, style, color);
    }

    /// 2.5D 模式小地图绘制状态：强制固定北向（旋转角为 0），复用同一套圆/方遮罩与边框管线。
    static MinimapRenderState createIso(GuiGraphicsExtractor graphics,
            dev.dubhe.map.client.iso.IsoMinimapTexture texture, MinimapLayout layout,
            AtlasClientConfig.Minimap config, boolean circular, float brightness) {
        var textures = Minecraft.getInstance().getTextureManager();
        var map = textures.getTexture(texture.textureId());
        var frame = config.borderStyle == MinimapBorderStyle.VANILLA ? textures.getTexture(WINDOW) : map;
        var setup = TextureSetup.doubleTexture(map.getTextureView(), map.getSampler(), frame.getTextureView(),
                RenderSystem.getSamplerCache().getClampToEdge(FilterMode.LINEAR));
        var pose = new Matrix3x2f(graphics.pose());
        var scissor = graphics.peekScissorStack();
        var bounds = new ScreenRectangle(layout.x(), layout.y(), layout.size(), layout.size())
                .transformMaxBounds(pose);
        double centerU = dev.dubhe.map.iso.IsoProjection.u(layout.centerWorldX());
        double centerV = dev.dubhe.map.iso.IsoProjection.v(layout.centerWorldY(), layout.centerWorldZ());
        double coveredPixels = layout.coveredBlocks() * dev.dubhe.map.iso.IsoProjection.PIXELS_PER_UNIT;
        var uv = new Matrix3x2f()
                .translation((float) (texture.uvCenterX(centerU) / dev.dubhe.map.client.iso.IsoMinimapTexture.PIXELS),
                        (float) (texture.uvCenterY(centerV) / dev.dubhe.map.client.iso.IsoMinimapTexture.PIXELS))
                .scale((float) (coveredPixels / (2.0 * dev.dubhe.map.client.iso.IsoMinimapTexture.PIXELS)));
        int style = switch (config.borderStyle) {
            case SOLID -> 0;
            case VANILLA -> 1;
            case FADE -> 2;
        };
        int color = config.borderStyle == MinimapBorderStyle.SOLID
                ? ColorUtil.parseRgba(config.solidBorderColor, MinimapBorderStyle.DEFAULT_COLOR)
                : MinimapBorderStyle.DEFAULT_COLOR;
        return new MinimapRenderState(setup, pose, scissor, scissor == null ? bounds : scissor.intersection(bounds),
                layout, uv, brightness, circular, style, color, IsoLighting.current(Minecraft.getInstance()));
    }

    /// 将面板上的 [-1, 1] 坐标变换到地图纹理，保留玩家位置和缩放的小数部分。
    static Matrix3x2f terrainUv(double centerX, double centerZ, double coveredBlocks, float rotationDegrees) {
        return new Matrix3x2f()
                .translation((float) (centerX / MapTexture.PIXELS), (float) (centerZ / MapTexture.PIXELS))
                .rotate((float) Math.toRadians(-rotationDegrees))
                .scale((float) (coveredBlocks / (2 * MapTexture.PIXELS)));
    }

    @Override
    public RenderPipeline pipeline() {
        return AtlasRenderPipelines.MINIMAP;
    }

    @Override
    public void buildVertices(VertexConsumer vertices) {
        vertex(vertices, -1, -1);
        vertex(vertices, -1, 1);
        vertex(vertices, 1, 1);
        vertex(vertices, 1, -1);
    }

    private void vertex(VertexConsumer vertices, int dx, int dy) {
        int size = layout.size();
        Vector2f uv = terrainUv.transformPosition(dx, dy, new Vector2f());
        int x = dx < 0 ? layout.x() : layout.x() + size;
        int y = dy < 0 ? layout.y() : layout.y() + size;
        int brightnessByte = Math.round(Math.clamp(brightness, 0.0F, 1.0F) * 255.0F);
        int packedFlags = (style << 1) | (circular ? 1 : 0) | (brightnessByte << 3);
        vertices.addVertexWith2DPose(pose, x, y)
                .setColor(borderColor).setUv(uv.x, uv.y)
                .setUv1(dx * size, dy * size).setUv2(packedFlags, sky)
                .setLineWidth((float) layout.borderWidth());
    }
}
