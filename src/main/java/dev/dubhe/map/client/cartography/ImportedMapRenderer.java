package dev.dubhe.map.client.cartography;

import com.mojang.blaze3d.platform.NativeImage;
import com.mojang.blaze3d.systems.RenderSystem;
import com.mojang.renderpearl.api.textures.FilterMode;
import dev.dubhe.map.AleeveAtlas;
import dev.dubhe.map.cartography.MapSnapshot;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.GuiGraphicsExtractor;
import net.minecraft.client.gui.GuiPipeline;
import net.minecraft.client.renderer.texture.ExternalTextureProvider;
import net.minecraft.client.renderer.texture.TextureResources;
import net.minecraft.resources.Identifier;

import java.util.HashMap;
import java.util.HashSet;
import java.util.Map;
import net.minecraft.world.level.material.MapColor;

/// 大比例导入地图超出高清画布时，仍显示完整轮廓；高清画布随后覆盖此底层。
public final class ImportedMapRenderer {
    private static final Map<MapSnapshot, TextureEntry> TEXTURES = new HashMap<>();

    private record TextureEntry(Identifier id, TextureResources resources) {
        void release() {
            Minecraft.getInstance().getTextureManager().release(this.id);
            this.resources.close();
        }
    }

    private ImportedMapRenderer() { }

    public static void draw(GuiGraphicsExtractor graphics, double centerX, double centerZ, float zoom, int width, int height) {
        draw(graphics, centerX, centerZ, zoom, width, height, null);
    }

    public static void draw(GuiGraphicsExtractor graphics, double centerX, double centerZ, float zoom, int width, int height, String dimensionId) {
        draw(graphics, centerX, centerZ, zoom, width, height, dimensionId, GuiPipeline.TEXTURED, -1);
    }

    public static void draw(GuiGraphicsExtractor graphics, double centerX, double centerZ, float zoom,
            int width, int height, String dimensionId, GuiPipeline pipeline, int color) {
        var store = dimensionId == null ? ClientCartography.currentStore() : ClientCartography.store(dimensionId);
        if (store == null) return;
        var maps = store.intersecting((int) Math.floor(centerX - width / (2.0 * zoom)),
                (int) Math.floor(centerZ - height / (2.0 * zoom)), (int) Math.ceil(centerX + width / (2.0 * zoom)),
                (int) Math.ceil(centerZ + height / (2.0 * zoom)));
        var visible = new HashSet<>(maps);
        TEXTURES.entrySet().removeIf(entry -> {
            if (visible.contains(entry.getKey())) return false;
            entry.getValue().release();
            return true;
        });
        for (int i = maps.size() - 1; i >= 0; i--) {
            var map = maps.get(i);
            Identifier texture = TEXTURES.computeIfAbsent(map, ImportedMapRenderer::create).id();
            graphics.pose().pushMatrix();
            graphics.pose().translate((float) (width / 2.0 + (map.minX() - centerX) * zoom),
                    (float) (height / 2.0 + (map.minZ() - centerZ) * zoom));
            graphics.pose().scale(zoom * (1 << map.scale()), zoom * (1 << map.scale()));
            graphics.blit(pipeline, texture, 0, 0, 0, 0, 128, 128, 128, 128, color);
            graphics.pose().popMatrix();
        }
    }

    private static TextureEntry create(MapSnapshot map) {
        try (var image = new NativeImage(128, 128, false)) {
            byte[] colors = map.colors();
            for (int z = 0; z < 128; z++) for (int x = 0; x < 128; x++)
                image.setPixel(x, z, MapColor.getColorFromPackedId(colors[z * 128 + x]));
            var resources = TextureResources.from2dImage(
                    () -> "Imported vanilla map",
                    image,
                    RenderSystem.getSamplerCache().getClampToEdge(FilterMode.NEAREST));
            Identifier id = AleeveAtlas.id("imported_map/" + map.mapId());
            Minecraft.getInstance().getTextureManager().registerProvider(id, new ExternalTextureProvider(resources));
            return new TextureEntry(id, resources);
        }
    }

    public static void clear() {
        for (TextureEntry entry : TEXTURES.values()) entry.release();
        TEXTURES.clear();
    }
}
