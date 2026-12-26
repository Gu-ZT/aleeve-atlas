package dev.dubhe.map.client.map;

import com.mojang.blaze3d.vertex.DefaultVertexFormat;
import com.mojang.blaze3d.vertex.VertexFormat;
import com.mojang.blaze3d.vertex.VertexFormatElement;
import dev.dubhe.map.AleeveAtlas;
import net.minecraft.client.renderer.GameRenderer;
import net.minecraft.client.renderer.RenderType;
import net.minecraft.client.renderer.ShaderInstance;
import net.minecraft.resources.ResourceLocation;
import net.neoforged.api.distmarker.Dist;
import net.neoforged.bus.api.SubscribeEvent;
import net.neoforged.fml.common.EventBusSubscriber;
import net.neoforged.neoforge.client.event.RegisterShadersEvent;

import java.io.IOException;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.function.Function;
import java.util.function.Supplier;

/// 1.21.1 着色器与 RenderType 接入，保留统一小地图着色器、2.5D 地形着色器及解析式 SDF 按钮/标记。
@EventBusSubscriber(modid = AleeveAtlas.MOD_ID, value = Dist.CLIENT)
public final class AtlasRenderPipelines extends RenderType {
    private static final Map<String, ShaderInstance> SHADERS = new HashMap<>();
    private static final List<String> NAMES = new ArrayList<>();
    private static ShaderInstance minimapShader;

    public static final VertexFormat MINIMAP_FORMAT = VertexFormat.builder()
            .add("Position", VertexFormatElement.POSITION)
            .add("Color", VertexFormatElement.COLOR)
            .add("UV0", VertexFormatElement.UV0)
            .add("UV1", VertexFormatElement.UV1)
            .add("UV2", VertexFormatElement.UV2)
            .add("Normal", VertexFormatElement.NORMAL)
            .build();

    public static final Function<ResourceLocation, RenderType> GUI_TEXTURED = textured("gui",
            GameRenderer::getPositionTexColorShader);
    public static final Function<ResourceLocation, RenderType> ISO_TERRAIN = marker("iso_terrain");
    public static final Function<ResourceLocation, RenderType> WORLD_COMPASS = marker("world_compass");
    public static final Function<ResourceLocation, RenderType> PLAYER_DROPLET = marker("player_droplet");
    public static final Function<ResourceLocation, RenderType> MAP_MARKER_DOT = marker("map_marker_dot");
    public static final Function<ResourceLocation, RenderType> MAP_MARKER_DIAMOND = marker("map_marker_diamond");
    public static final Function<ResourceLocation, RenderType> MAP_MARKER_CROSS = marker("map_marker_cross");
    public static final Function<ResourceLocation, RenderType> MAP_PING_RIPPLE = marker("map_ping_ripple");
    public static final Function<ResourceLocation, RenderType> MAP_MARKER_ARROW = marker("map_marker_arrow");
    public static final Function<ResourceLocation, RenderType> WORLD_MAP_BUTTON_BG = marker("world_map_button_bg");
    public static final Function<ResourceLocation, RenderType> WORLD_MAP_ICON_SDF = marker("world_map_icon_sdf");
    public static final Function<ResourceLocation, RenderType> INVENTORY_BUTTON_BG = marker("inventory_button_bg");
    public static final Function<ResourceLocation, RenderType> INVENTORY_ICON_SDF = marker("inventory_icon_sdf");

    private AtlasRenderPipelines() {
        super("atlas_shaders", DefaultVertexFormat.POSITION_TEX_COLOR, VertexFormat.Mode.QUADS,
                1536, false, false, () -> {}, () -> {});
    }

    public static ShaderInstance minimapShader() {
        return minimapShader;
    }

    private static Function<ResourceLocation, RenderType> marker(String name) {
        NAMES.add(name);
        return textured(name, () -> SHADERS.get(name));
    }

    private static Function<ResourceLocation, RenderType> textured(String name, Supplier<ShaderInstance> shader) {
        Map<ResourceLocation, RenderType> textures = new HashMap<>();
        return texture -> textures.computeIfAbsent(texture, key -> create("atlas_" + name,
                DefaultVertexFormat.POSITION_TEX_COLOR, VertexFormat.Mode.QUADS, 1536, false, false,
                CompositeState.builder().setShaderState(new ShaderStateShard(shader))
                        .setTextureState(new TextureStateShard(key, false, false))
                        .setTransparencyState(TRANSLUCENT_TRANSPARENCY)
                        .setDepthTestState(NO_DEPTH_TEST).setWriteMaskState(COLOR_WRITE)
                        .setCullState(NO_CULL).createCompositeState(false)));
    }

    @SubscribeEvent
    public static void register(RegisterShadersEvent event) throws IOException {
        event.registerShader(new ShaderInstance(event.getResourceProvider(), AleeveAtlas.id("minimap"),
                MINIMAP_FORMAT), shader -> minimapShader = shader);
        for (String name : NAMES) {
            event.registerShader(new ShaderInstance(event.getResourceProvider(), AleeveAtlas.id(name),
                    DefaultVertexFormat.POSITION_TEX_COLOR), shader -> SHADERS.put(name, shader));
        }
    }
}
