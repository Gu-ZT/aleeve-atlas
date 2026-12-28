package dev.dubhe.map.client.map;

import com.mojang.renderpearl.api.pipeline.RenderPipeline;
import dev.dubhe.map.AleeveAtlas;
import dev.dubhe.map.api.map.MinimapInfoLinesEvent;
import dev.dubhe.map.client.profiling.AtlasProfiling;
import dev.dubhe.map.client.radar.RadarRenderer;
import dev.dubhe.map.client.territory.TerritoryRenderer;
import dev.dubhe.map.client.waypoint.WaypointRenderer;
import dev.dubhe.map.config.AtlasClientConfig;
import dev.dubhe.map.config.AtlasClientConfigs;
import dev.dubhe.map.config.MinimapPosition;
import dev.dubhe.map.config.MinimapShape;
import dev.dubhe.map.ping.PingRenderer;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.GuiGraphicsExtractor;
import net.minecraft.client.player.LocalPlayer;
import net.minecraft.network.chat.Component;
import net.minecraft.util.Mth;
import net.neoforged.api.distmarker.Dist;
import net.neoforged.bus.api.SubscribeEvent;
import net.neoforged.fml.common.EventBusSubscriber;
import net.neoforged.neoforge.client.event.RenderGuiEvent;
import net.neoforged.neoforge.common.NeoForge;

import java.util.List;

/// 小地图 HUD 渲染。
///
/// 地形和边框在同一个面板内绘制；其余覆层和标记共用边框内沿作为裁剪范围。
@EventBusSubscriber(modid = AleeveAtlas.MOD_ID, value = Dist.CLIENT)
public final class MinimapRenderer {
    private static final int TEXT_COLOR = 0xFFFFFFFF;

    private MinimapRenderer() {
    }

    @SubscribeEvent
    public static void onRenderGui(RenderGuiEvent.Post event) {
        AtlasClientConfig config = AtlasClientConfigs.CONFIG;
        Minecraft minecraft = Minecraft.getInstance();
        if (minecraft.player == null || minecraft.level == null) {
            return;
        }
        if (!config.minimap.enabled || minecraft.gui.hud.isHidden()) {
            return;
        }
        ClientMapManager manager = AtlasClientMap.manager();
        if (manager == null) {
            return;
        }
        MapTexture texture = manager.texture();
        if (!texture.ready()) {
            return;
        }
        final long startedAt = System.nanoTime();

        MinimapLayout layout = MinimapLayout.of(config, minecraft);
        if (layout == null) {
            return;
        }
        GuiGraphicsExtractor graphics = event.getGuiGraphics();
        int x = layout.x();
        int y = layout.y();
        int size = layout.size();

        boolean circular = config.minimap.shape == MinimapShape.CIRCLE;
        LocalPlayer player = minecraft.player;
        boolean isometric = manager.is25DActive() && manager.isoTiles().minimapTexture().ready();
        // 2.5D 模式下仅提供南向北单视角，地表和地下都锁定北向。
        boolean effectiveLockNorth = isometric || config.minimap.lockNorth;
        // 北向锁定：地图固定北朝上、指示器随视角转；
        // 视角随动：地图绕中心旋转到玩家朝向、指示器固定朝上。
        float rotationDegrees = mapRotationDegrees(player.getYRot(), effectiveLockNorth);
        float centerX = x + size / 2.0F;
        float centerY = y + size / 2.0F;

        float brightness = lightBrightness(minecraft, config);
        var dimension = minecraft.level.dimension();
        int lighting = IsoLighting.forView(minecraft, dimension, manager.displaySlice().cave());
        if (isometric) {
            var tiles = manager.isoTiles();
            float progress = tiles.transition();
            var previous = tiles.previousMinimap();
            if (previous != null && progress < 1) {
                graphics.submitGuiElementRenderState(MinimapRenderState.createIso(graphics, previous, layout,
                        config.minimap, circular, brightness, IsoLighting.forView(minecraft, dimension, tiles.previousCave()),
                        1 - progress * progress * progress));
            }
            graphics.submitGuiElementRenderState(MinimapRenderState.createIso(graphics, tiles.minimapTexture(), layout,
                    config.minimap, circular, brightness, lighting, progress));
        } else {
            graphics.submitGuiElementRenderState(MinimapRenderState.create(graphics, texture, layout,
                    config.minimap, circular, rotationDegrees, brightness, lighting));
        }

        // 裁剪必须在旋转前启用，确保方形覆层与屏幕上的边框对齐。
        if (!circular) {
            int inset = layout.clipInset();
            graphics.enableScissor(x + inset, y + inset, x + size - inset, y + size - inset);
        }
        graphics.pose().pushMatrix();
        if (rotationDegrees != 0.0F) {
            graphics.pose().translate(centerX, centerY);
            graphics.pose().rotate((float) Math.toRadians(rotationDegrees));
            graphics.pose().translate(-centerX, -centerY);
        }

        if (!isometric) {
            TerritoryRenderer.renderOnMinimap(graphics, layout, circular);
            ChunkOverlayRenderer.renderOnMinimap(graphics, config, layout, circular);
        }
        graphics.pose().popMatrix();

        // 标记位置随地图旋转，图标与文字在屏幕坐标中保持正向。
        RadarRenderer.render(graphics, config, layout, minecraft, rotationDegrees);
        dev.dubhe.map.client.structure.StructureRenderer.minimap(graphics, layout, circular, rotationDegrees);
        WaypointRenderer.renderOnMinimap(graphics, layout, circular, rotationDegrees);
        PingRenderer.renderOnMinimap(graphics, layout, circular, rotationDegrees);
        if (!circular) {
            graphics.disableScissor();
        }

        PlayerIndicatorRenderer.draw(graphics, config.map.playerIndicator,
                x + size / 2d, y + size / 2d, player.getYRot(), rotationDegrees,
                PlayerIndicatorRenderer.minimapScale(layout));

        CompassRenderer.renderOnMinimap(graphics, layout, rotationDegrees);
        if (!isometric) {
            TerritoryRenderer.renderLabelsOnMinimap(graphics, layout, circular, rotationDegrees);
        }
        if (!MinimapLayout.focused(minecraft)) {
            drawInfo(graphics, config, minecraft, size, x, y);
        }
        // 记录渲染耗时，供性能验收读取。
        AtlasProfiling.recordMinimap(
                System.nanoTime() - startedAt);
    }

    /// 地图旋转角：视角随动时把玩家朝向旋转到屏幕上方。
    /// Minecraft yaw=0 朝南，因此需要包含 180° 的南北基准。
    static float mapRotationDegrees(float playerYaw, boolean lockNorth) {
        return lockNorth ? 0.0F : 180.0F - playerYaw;
    }

    private static float lightBrightness(Minecraft minecraft, AtlasClientConfig config) {
        if (!config.minimap.lightBrightness || minecraft.level == null
                || minecraft.player == null) {
            return 1.0F;
        }
        int light = minecraft.level.getMaxLocalRawBrightness(minecraft.player.blockPosition());
        float normalized = Mth.clamp(light / 15.0F, 0.0F, 1.0F);
        return 0.35F + 0.65F * normalized;
    }

    /// 小地图是否贴屏幕底部：此时信息覆层改画在其上方。
    ///
    /// 按小地图底边到屏幕底部的距离判断，兼容四角预设与自定义偏移。
    private static boolean isBottomPosition(MinimapPosition position, int y, int size,
            Minecraft minecraft) {
        if (position == MinimapPosition.BOTTOM_LEFT || position == MinimapPosition.BOTTOM_RIGHT) {
            return true;
        }
        int screenHeight = minecraft.getWindow().getGuiScaledHeight();
        return y + size + 4 + 10 > screenHeight;
    }

    /// 当前配置下将绘制多少行信息。
    static int countInfoLines(AtlasClientConfig config, Minecraft minecraft) {
        int lines = 0;
        if (config.minimap.showCoords) {
            lines++;
        }
        if (config.minimap.showBiome && minecraft.level != null) {
            lines++;
        }
        if (config.minimap.showLight && minecraft.level != null) {
            lines++;
        }
        if (config.minimap.showTime && minecraft.level != null) {
            lines++;
        }
        return lines;
    }

    private static List<Component> collectExtraInfoLines(Minecraft minecraft, int size) {
        if (minecraft.level == null || minecraft.player == null) {
            return List.of();
        }
        MinimapInfoLinesEvent event = new MinimapInfoLinesEvent(
                minecraft.level.dimension(),
                minecraft.player.blockPosition(),
                minecraft.player.chunkPosition(),
                Math.max(size, 64));
        NeoForge.EVENT_BUS.post(event);
        return event.lines();
    }

    private static void drawInfo(GuiGraphicsExtractor graphics, AtlasClientConfig config, Minecraft minecraft,
            int size, int x, int y) {
        LocalPlayer player = minecraft.player;
        if (player == null) {
            return;
        }
        List<Component> extraLines = collectExtraInfoLines(minecraft, size);
        // 小地图贴屏幕底部时把信息绘制在其上方，否则文字会超出屏幕下边界。
        boolean above = isBottomPosition(config.minimap.position, y, size, minecraft);
        int lineCount = countInfoLines(config, minecraft) + extraLines.size();
        int line = above
                ? y - 4 - lineCount * 10
                : y + size + 4;
        int textX = x + size / 2;
        if (config.minimap.showCoords) {
            Component text = Component.translatable("aleeve_atlas.hud.coords",
                    (int) Math.floor(player.getX()),
                    (int) Math.floor(player.getY()),
                    (int) Math.floor(player.getZ()));
            graphics.centeredText(minecraft.font, text, textX, line, TEXT_COLOR);
            line += 10;
        }
        if (config.minimap.showBiome && minecraft.level != null) {
            var biome = minecraft.level.getBiome(player.blockPosition());
            Component name = biome.unwrapKey()
                    .<Component>map(key -> Component.translatable(
                            "biome." + key.identifier().toLanguageKey()))
                    .orElseGet(() -> Component.translatable(
                            "aleeve_atlas.hud.biome_unknown"));
            graphics.centeredText(minecraft.font, name, textX, line, TEXT_COLOR);
            line += 10;
        }
        if (config.minimap.showLight && minecraft.level != null) {
            int light = minecraft.level.getMaxLocalRawBrightness(player.blockPosition());
            graphics.centeredText(minecraft.font,
                    Component.translatable("aleeve_atlas.hud.light", light), textX, line,
                    TEXT_COLOR);
            line += 10;
        }
        if (config.minimap.showTime && minecraft.level != null) {
            long dayTime = minecraft.level.getOverworldClockTime() % 24000L;
            int hours = (int) ((dayTime / 1000L + 6L) % 24L);
            int minutes = (int) ((dayTime % 1000L) * 60L / 1000L);
            graphics.centeredText(minecraft.font,
                    Component.translatable("aleeve_atlas.hud.time",
                            "%02d".formatted(hours), "%02d".formatted(minutes)),
                    textX, line, TEXT_COLOR);
            line += 10;
        }
        for (Component extra : extraLines) {
            graphics.centeredText(minecraft.font, extra, textX, line, TEXT_COLOR);
            line += 10;
        }
    }
}
