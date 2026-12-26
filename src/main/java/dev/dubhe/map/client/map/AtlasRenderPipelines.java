package dev.dubhe.map.client.map;

import com.mojang.blaze3d.pipeline.BlendFunction;
import com.mojang.blaze3d.pipeline.RenderPipeline;
import com.mojang.blaze3d.platform.DepthTestFunction;
import com.mojang.blaze3d.vertex.DefaultVertexFormat;
import com.mojang.blaze3d.vertex.VertexFormat;
import com.mojang.blaze3d.vertex.VertexFormatElement;
import dev.dubhe.map.AleeveAtlas;
import net.minecraft.client.renderer.RenderPipelines;
import net.neoforged.api.distmarker.Dist;
import net.neoforged.bus.api.SubscribeEvent;
import net.neoforged.fml.common.EventBusSubscriber;
import net.neoforged.neoforge.client.event.RegisterRenderPipelinesEvent;

/// 小地图叠加层渲染管线。
@EventBusSubscriber(modid = AleeveAtlas.MOD_ID, value = Dist.CLIENT)
public final class AtlasRenderPipelines {
    /// 地形和边框共用一次绘制，避免裁剪半径量化和两个半透明边缘叠加产生的缝隙。
    public static final RenderPipeline MINIMAP = RenderPipeline
            .builder(RenderPipelines.MATRICES_PROJECTION_SNIPPET)
            .withLocation(AleeveAtlas.id("pipeline/minimap"))
            .withVertexShader(AleeveAtlas.id("core/minimap"))
            .withFragmentShader(AleeveAtlas.id("core/minimap"))
            .withSampler("Sampler0")
            .withSampler("Sampler1")
            .withBlend(BlendFunction.TRANSLUCENT_PREMULTIPLIED_ALPHA)
            .withVertexFormat(VertexFormat.builder()
                    .add("Position", VertexFormatElement.POSITION)
                    .add("Color", VertexFormatElement.COLOR)
                    .add("UV0", VertexFormatElement.UV0)
                    .add("UV1", VertexFormatElement.UV1)
                    .add("UV2", VertexFormatElement.UV2)
                    .add("LineWidth", VertexFormatElement.LINE_WIDTH)
                    .build(), VertexFormat.Mode.QUADS)
            .withDepthTestFunction(DepthTestFunction.NO_DEPTH_TEST)
            .build();

    public static final RenderPipeline ISO_TERRAIN = RenderPipeline
            .builder(RenderPipelines.MATRICES_PROJECTION_SNIPPET)
            .withLocation(AleeveAtlas.id("pipeline/iso_terrain"))
            .withVertexShader(AleeveAtlas.id("core/iso_terrain"))
            .withFragmentShader(AleeveAtlas.id("core/iso_terrain"))
            .withSampler("Sampler0")
            .withBlend(BlendFunction.TRANSLUCENT)
            .withVertexFormat(DefaultVertexFormat.POSITION_TEX_COLOR, VertexFormat.Mode.QUADS)
            .withDepthTestFunction(DepthTestFunction.NO_DEPTH_TEST)
            .build();

    /// 世界地图光滑四角方向标，逆时针半臂使用空心轮廓。
    public static final RenderPipeline WORLD_COMPASS = markerPipeline(
            "world_compass", "core/world_compass");

    /// 玩家水滴指示器以距离场绘制抗锯齿轮廓和黑色描边。
    public static final RenderPipeline PLAYER_DROPLET = markerPipeline(
            "player_droplet", "core/player_droplet");

    /// 实体圆点标记管线。
    public static final RenderPipeline MAP_MARKER_DOT = markerPipeline(
            "map_marker_dot", "core/map_marker_dot");

    /// 光滑菱形标记管线。
    public static final RenderPipeline MAP_MARKER_DIAMOND = markerPipeline(
            "map_marker_diamond", "core/map_marker_diamond");

    /// 光滑叉形标记管线，供死亡点和危险标点复用。
    public static final RenderPipeline MAP_MARKER_CROSS = markerPipeline(
            "map_marker_cross", "core/map_marker_cross");

    /// 临时标点波纹管线，使用解析圆环实现抗锯齿。
    public static final RenderPipeline MAP_PING_RIPPLE = markerPipeline(
            "map_ping_ripple", "core/map_ping_ripple");

    /// 地图边缘方向箭头管线。
    public static final RenderPipeline MAP_MARKER_ARROW = markerPipeline(
            "map_marker_arrow", "core/map_marker_arrow");

    /// 世界地图工具按钮圆角矩形背景（解析 SDF）。
    public static final RenderPipeline WORLD_MAP_BUTTON_BG = markerPipeline(
            "world_map_button_bg", "core/world_map_button_bg");

    /// 世界地图工具按钮图标（双通道 SDF 图集）。
    public static final RenderPipeline WORLD_MAP_ICON_SDF = markerPipeline(
            "world_map_icon_sdf", "core/world_map_icon_sdf");

    /// 背包快捷按钮圆角矩形背景（解析 SDF）。
    public static final RenderPipeline INVENTORY_BUTTON_BG = markerPipeline(
            "inventory_button_bg", "core/inventory_button_bg");

    /// 背包快捷按钮图标（单图双通道 SDF）。
    public static final RenderPipeline INVENTORY_ICON_SDF = markerPipeline(
            "inventory_icon_sdf", "core/inventory_icon_sdf");

    private static RenderPipeline markerPipeline(String name, String fragmentShader) {
        return RenderPipeline.builder(RenderPipelines.MATRICES_PROJECTION_SNIPPET)
                .withLocation(AleeveAtlas.id("pipeline/" + name))
                .withVertexShader(AleeveAtlas.id("core/minimap_overlay"))
                .withFragmentShader(AleeveAtlas.id(fragmentShader))
                .withSampler("Sampler0")
                .withBlend(BlendFunction.TRANSLUCENT)
                .withVertexFormat(DefaultVertexFormat.POSITION_TEX_COLOR, VertexFormat.Mode.QUADS)
                .withDepthTestFunction(DepthTestFunction.NO_DEPTH_TEST)
                .build();
    }

    private AtlasRenderPipelines() {
    }

    @SubscribeEvent
    public static void register(RegisterRenderPipelinesEvent event) {
        event.registerPipeline(MINIMAP);
        event.registerPipeline(ISO_TERRAIN);
        event.registerPipeline(WORLD_COMPASS);
        event.registerPipeline(PLAYER_DROPLET);
        event.registerPipeline(MAP_MARKER_DOT);
        event.registerPipeline(MAP_MARKER_DIAMOND);
        event.registerPipeline(MAP_MARKER_CROSS);
        event.registerPipeline(MAP_PING_RIPPLE);
        event.registerPipeline(MAP_MARKER_ARROW);
        event.registerPipeline(WORLD_MAP_BUTTON_BG);
        event.registerPipeline(WORLD_MAP_ICON_SDF);
        event.registerPipeline(INVENTORY_BUTTON_BG);
        event.registerPipeline(INVENTORY_ICON_SDF);
    }
}
