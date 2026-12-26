package dev.dubhe.map.client.map;

import com.mojang.blaze3d.pipeline.RenderPipeline;
import com.mojang.blaze3d.vertex.DefaultVertexFormat;
import com.mojang.blaze3d.vertex.VertexFormat;
import com.mojang.renderpearl.api.GpuFormat;
import com.mojang.renderpearl.api.pipeline.BlendFunction;
import com.mojang.renderpearl.api.pipeline.ColorTargetState;
import com.mojang.renderpearl.api.pipeline.PrimitiveTopology;
import dev.dubhe.map.AleeveAtlas;
import net.minecraft.client.gui.GuiPipeline;
import net.minecraft.client.renderer.BindGroupLayouts;
import net.minecraft.client.renderer.RenderPassLayouts;
import net.minecraft.client.renderer.pipeline.RenderPipelines;
import net.neoforged.api.distmarker.Dist;
import net.neoforged.bus.api.SubscribeEvent;
import net.neoforged.fml.common.EventBusSubscriber;
import net.neoforged.neoforge.client.event.RegisterRenderPipelinesEvent;

/// 小地图叠加层渲染管线。
///
/// 圆形遮罩、圆形/方形边框与水滴形玩家指示器全部由片元着色器解析式绘制，
/// 避免逐行填充几何体，满足 HUD 帧耗要求。
@EventBusSubscriber(modid = AleeveAtlas.MOD_ID, value = Dist.CLIENT)
public final class AtlasRenderPipelines {
    private static final RenderPipeline.Snippet GUI_TEXTURED_SNIPPET = RenderPipeline
            .builder(RenderPipelines.GLOBALS_SNIPPET)
            .withBindGroupLayout(BindGroupLayouts.PROJECTION)
            .withBindGroupLayout(BindGroupLayouts.DYNAMIC_TRANSFORMS)
            .withBindGroupLayout(BindGroupLayouts.SAMPLER0)
            .withVertexShader("core/position_tex_color")
            .withFragmentShader("core/position_tex_color")
            .withColorTargetState(new ColorTargetState(BlendFunction.TRANSLUCENT))
            .withVertexBinding(0, DefaultVertexFormat.POSITION_TEX_COLOR)
            .withPrimitiveTopology(PrimitiveTopology.QUADS)
            .buildSnippet();

    /// 地形和边框共用一次绘制，避免裁剪半径量化和两个半透明边缘叠加产生的缝隙。
    public static final RenderPipeline MINIMAP = RenderPipeline
            .builder(RenderPipelines.GLOBALS_SNIPPET)
            .withLocation(AleeveAtlas.id("pipeline/minimap"))
            .withBindGroupLayout(BindGroupLayouts.PROJECTION)
            .withBindGroupLayout(BindGroupLayouts.DYNAMIC_TRANSFORMS)
            .withBindGroupLayout(BindGroupLayouts.SAMPLER0_SAMPLER1)
            .withVertexShader(AleeveAtlas.id("core/minimap"))
            .withFragmentShader(AleeveAtlas.id("core/minimap"))
            .withColorTargetState(new ColorTargetState(BlendFunction.TRANSLUCENT_PREMULTIPLIED_ALPHA))
            .withVertexBinding(0, VertexFormat.builder(0)
                    .addAttribute("Position", GpuFormat.RGB32_FLOAT)
                    .addAttribute("Color", GpuFormat.RGBA8_UNORM)
                    .addAttribute("UV0", GpuFormat.RG32_FLOAT)
                    .addAttribute("UV1", GpuFormat.RG16_SINT)
                    .addAttribute("UV2", GpuFormat.RG16_SINT)
                    .addAttribute("UV3", GpuFormat.RG32_FLOAT)
                    .build())
            .withPrimitiveTopology(PrimitiveTopology.QUADS)
            .build();
    public static final GuiPipeline MINIMAP_GUI = GuiPipeline.of(() -> MINIMAP);

    public static final RenderPipeline ISO_TERRAIN = RenderPipeline.builder(GUI_TEXTURED_SNIPPET)
            .withLocation(AleeveAtlas.id("pipeline/iso_terrain"))
            .withVertexShader(AleeveAtlas.id("core/iso_terrain"))
            .withFragmentShader(AleeveAtlas.id("core/iso_terrain"))
            .build();
    public static final GuiPipeline ISO_TERRAIN_GUI = GuiPipeline.of(() -> ISO_TERRAIN);

    /// 世界地图光滑四角方向标，逆时针半臂使用空心轮廓。
    public static final RenderPipeline WORLD_COMPASS = markerPipeline(
            "world_compass", "core/world_compass");
    public static final GuiPipeline WORLD_COMPASS_GUI = GuiPipeline.of(() -> WORLD_COMPASS);

    /// 玩家水滴指示器以距离场绘制抗锯齿轮廓和黑色描边。
    public static final RenderPipeline PLAYER_DROPLET = markerPipeline(
            "player_droplet", "core/player_droplet");
    public static final GuiPipeline PLAYER_DROPLET_GUI = GuiPipeline.of(() -> PLAYER_DROPLET);

    /// 实体圆点标记管线。
    public static final RenderPipeline MAP_MARKER_DOT = markerPipeline(
            "map_marker_dot", "core/map_marker_dot");
    public static final GuiPipeline MAP_MARKER_DOT_GUI = GuiPipeline.of(() -> MAP_MARKER_DOT);

    /// 光滑菱形标记管线。
    public static final RenderPipeline MAP_MARKER_DIAMOND = markerPipeline(
            "map_marker_diamond", "core/map_marker_diamond");
    public static final GuiPipeline MAP_MARKER_DIAMOND_GUI = GuiPipeline.of(() -> MAP_MARKER_DIAMOND);

    /// 光滑叉形标记管线，供死亡点和危险标点复用。
    public static final RenderPipeline MAP_MARKER_CROSS = markerPipeline(
            "map_marker_cross", "core/map_marker_cross");
    public static final GuiPipeline MAP_MARKER_CROSS_GUI = GuiPipeline.of(() -> MAP_MARKER_CROSS);

    /// 临时标点波纹管线，使用解析圆环实现抗锯齿。
    public static final RenderPipeline MAP_PING_RIPPLE = markerPipeline(
            "map_ping_ripple", "core/map_ping_ripple");
    public static final GuiPipeline MAP_PING_RIPPLE_GUI = GuiPipeline.of(() -> MAP_PING_RIPPLE);

    /// 地图边缘方向箭头管线。
    public static final RenderPipeline MAP_MARKER_ARROW = markerPipeline(
            "map_marker_arrow", "core/map_marker_arrow");
    public static final GuiPipeline MAP_MARKER_ARROW_GUI = GuiPipeline.of(() -> MAP_MARKER_ARROW);

    /// 世界地图工具按钮圆角矩形背景（解析 SDF）。
    public static final RenderPipeline WORLD_MAP_BUTTON_BG = markerPipeline(
            "world_map_button_bg", "core/world_map_button_bg");
    public static final GuiPipeline WORLD_MAP_BUTTON_BG_GUI = GuiPipeline.of(() -> WORLD_MAP_BUTTON_BG);

    /// 世界地图工具按钮图标（双通道 SDF 图集）。
    public static final RenderPipeline WORLD_MAP_ICON_SDF = markerPipeline(
            "world_map_icon_sdf", "core/world_map_icon_sdf");
    public static final GuiPipeline WORLD_MAP_ICON_SDF_GUI = GuiPipeline.of(() -> WORLD_MAP_ICON_SDF);

    /// 背包快捷按钮圆角矩形背景（解析 SDF）。
    public static final RenderPipeline INVENTORY_BUTTON_BG = markerPipeline(
            "inventory_button_bg", "core/inventory_button_bg");
    public static final GuiPipeline INVENTORY_BUTTON_BG_GUI = GuiPipeline.of(() -> INVENTORY_BUTTON_BG);

    /// 背包快捷按钮图标（单图双通道 SDF）。
    public static final RenderPipeline INVENTORY_ICON_SDF = markerPipeline(
            "inventory_icon_sdf", "core/inventory_icon_sdf");
    public static final GuiPipeline INVENTORY_ICON_SDF_GUI = GuiPipeline.of(() -> INVENTORY_ICON_SDF);

    private static RenderPipeline markerPipeline(String name, String fragmentShader) {
        return RenderPipeline.builder(GUI_TEXTURED_SNIPPET)
                .withLocation(AleeveAtlas.id("pipeline/" + name))
                .withVertexShader(AleeveAtlas.id("core/minimap_overlay"))
                .withFragmentShader(AleeveAtlas.id(fragmentShader))
                .build();
    }

    private AtlasRenderPipelines() {
    }

    @SubscribeEvent
    public static void register(RegisterRenderPipelinesEvent event) {
        event.registerStaticPipeline(MINIMAP, RenderPassLayouts.COLOR_ONLY);
        event.registerStaticPipeline(ISO_TERRAIN, RenderPassLayouts.COLOR_ONLY);
        event.registerStaticPipeline(WORLD_COMPASS, RenderPassLayouts.COLOR_ONLY);
        event.registerStaticPipeline(PLAYER_DROPLET, RenderPassLayouts.COLOR_ONLY);
        event.registerStaticPipeline(MAP_MARKER_DOT, RenderPassLayouts.COLOR_ONLY);
        event.registerStaticPipeline(MAP_MARKER_DIAMOND, RenderPassLayouts.COLOR_ONLY);
        event.registerStaticPipeline(MAP_MARKER_CROSS, RenderPassLayouts.COLOR_ONLY);
        event.registerStaticPipeline(MAP_PING_RIPPLE, RenderPassLayouts.COLOR_ONLY);
        event.registerStaticPipeline(MAP_MARKER_ARROW, RenderPassLayouts.COLOR_ONLY);
        event.registerStaticPipeline(WORLD_MAP_BUTTON_BG, RenderPassLayouts.COLOR_ONLY);
        event.registerStaticPipeline(WORLD_MAP_ICON_SDF, RenderPassLayouts.COLOR_ONLY);
        event.registerStaticPipeline(INVENTORY_BUTTON_BG, RenderPassLayouts.COLOR_ONLY);
        event.registerStaticPipeline(INVENTORY_ICON_SDF, RenderPassLayouts.COLOR_ONLY);
    }
}
