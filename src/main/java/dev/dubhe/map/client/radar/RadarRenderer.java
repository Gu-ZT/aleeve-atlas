package dev.dubhe.map.client.radar;

import dev.dubhe.map.AtlasSession;
import dev.dubhe.map.client.map.MapMarkerRenderer;
import dev.dubhe.map.client.map.MinimapLayout;
import dev.dubhe.map.client.map.WorldMapScreen;
import dev.dubhe.map.config.AtlasClientConfig;
import dev.dubhe.map.config.MinimapShape;
import dev.dubhe.map.config.ConfigBounds;
import dev.dubhe.map.config.NonTeamVisibility;
import dev.dubhe.map.config.RadarDotShape;
import dev.dubhe.map.config.RadarDisplayMode;
import dev.dubhe.map.config.RadarIconStyle;
import dev.dubhe.map.map.MapPalette;
import dev.dubhe.map.sync.ClientPlayerPositions;
import dev.dubhe.map.team.TeamProviders;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.GuiGraphicsExtractor;
import net.minecraft.client.multiplayer.ClientLevel;
import net.minecraft.client.player.AbstractClientPlayer;
import net.minecraft.client.player.LocalPlayer;
import net.minecraft.client.renderer.RenderPipelines;
import net.minecraft.client.resources.DefaultPlayerSkin;
import net.minecraft.resources.Identifier;
import net.minecraft.resources.ResourceKey;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.EntityType;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.SpawnEggItem;
import net.minecraft.world.level.Level;
import net.minecraft.world.phys.Vec3;

import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.UUID;
import java.util.function.Function;
import java.util.function.Supplier;

/// 实体雷达的小地图与世界地图标记渲染。
///
/// 圆点模式下按类别配色绘制；玩家列表按住模式下按住玩家列表键时，
/// 玩家标记切换为皮肤头像和实体图标。四种模式共用分类、距离、可见性与渐隐规则。
public final class RadarRenderer {
    /// 玩家头像尺寸（GUI 像素）。
    private static final int HEAD_SIZE = 6;
    private static final int EGG_SIZE = 8;
    private static final int MODEL_SIZE = 12;
    /// 掉落物合并粒度（像素），同格内只绘制一个圆点。
    private static final double ITEM_MERGE_PIXELS = 4.0;
    /// 相差 12 格时，标记的不透明度降至上下限的中点。
    private static final double HALF_FADE_HEIGHT = 12.0;
    private static final float NEAR_ALPHA = 0.88F;
    private static final float FAR_ALPHA = 0.16F;

    private RadarRenderer() {
    }

    /// 在小地图上绘制雷达标记。
    public static void render(GuiGraphicsExtractor graphics, AtlasClientConfig config,
            MinimapLayout layout, Minecraft minecraft, double rotationDegrees) {
        if (minecraft.level == null) {
            return;
        }
        boolean circular = config.minimap.shape == MinimapShape.CIRCLE;
        renderMarkers(graphics, config, minecraft, minecraft.level.dimension(), new MarkerProjection() {
            @Override
            public double[] project(Vec3 position) {
                return layout.rotatedScreenPoint(position.x, position.y, position.z, rotationDegrees);
            }

            @Override
            public boolean contains(double screenX, double screenY, double margin) {
                return layout.contains(screenX, screenY, circular, margin);
            }

        });
    }

    /// 在世界地图上绘制雷达标记，坐标换算与全屏地图一致。
    public static void renderOnWorldMap(GuiGraphicsExtractor graphics, AtlasClientConfig config,
            Minecraft minecraft, double centerX, double centerZ, float pixelsPerChunk,
            int viewWidth, int viewHeight) {
        if (minecraft.level == null) {
            return;
        }
        renderOnWorldMap(graphics, config, minecraft, minecraft.level.dimension(),
                centerX, centerZ, pixelsPerChunk, viewWidth, viewHeight);
    }

    /// 在指定维度的世界地图上绘制雷达标记；跨维度时仅展示该维度的远端玩家。
    public static void renderOnWorldMap(GuiGraphicsExtractor graphics, AtlasClientConfig config,
            Minecraft minecraft, ResourceKey<Level> viewedDimension, double centerX, double centerZ,
            float pixelsPerChunk, int viewWidth, int viewHeight) {
        renderOnWorldMap(graphics, config, minecraft, viewedDimension, centerX, centerZ,
                pixelsPerChunk, viewWidth, viewHeight, false);
    }

    public static void renderOnWorldMap(GuiGraphicsExtractor graphics, AtlasClientConfig config,
            Minecraft minecraft, ResourceKey<Level> viewedDimension, double centerX, double centerZ,
            float pixelsPerChunk, int viewWidth, int viewHeight, boolean isometric) {
        renderOnWorldMap(graphics, config, minecraft, viewedDimension, centerX, centerZ,
                pixelsPerChunk, viewWidth, viewHeight, isometric, 64.0);
    }

    public static void renderOnWorldMap(GuiGraphicsExtractor graphics, AtlasClientConfig config,
            Minecraft minecraft, ResourceKey<Level> viewedDimension, double centerX, double centerZ,
            float pixelsPerChunk, int viewWidth, int viewHeight, boolean isometric, double referenceY) {
        double centerV = isometric ? dev.dubhe.map.iso.IsoProjection.v(referenceY, centerZ) : centerZ;
        renderMarkers(graphics, config, minecraft, viewedDimension, new MarkerProjection() {
            @Override
            public double[] project(Vec3 position) {
                double v = isometric ? dev.dubhe.map.iso.IsoProjection.v(position.y, position.z) : position.z;
                return new double[] { viewWidth / 2.0 + (position.x - centerX) * pixelsPerChunk,
                        viewHeight / 2.0 + (v - centerV) * pixelsPerChunk };
            }

            @Override
            public boolean contains(double x, double y, double margin) {
                return x >= margin && x <= viewWidth - margin
                        && y >= margin && y <= viewHeight - margin;
            }
        });
    }

    private static void renderMarkers(GuiGraphicsExtractor graphics, AtlasClientConfig config,
            Minecraft minecraft, ResourceKey<Level> targetDimension, MarkerProjection projection) {
        ClientLevel level = minecraft.level;
        LocalPlayer player = minecraft.player;
        if (level == null || player == null || targetDimension == null) {
            return;
        }
        if (!RadarStyle.anyCategoryActive(config.radar)) {
            return;
        }
        boolean sameDimension = targetDimension.equals(level.dimension());
        boolean playerListDown = playerListHeld(minecraft);
        boolean modelMobs = config.radar.iconStyle == RadarIconStyle.MODEL;
        int guiScale = Math.max(1, minecraft.getWindow().getGuiScale());
        int borderPixels = Math.max(1, guiScale / 2);
        double headMargin = Math.sqrt(2.0) * (HEAD_SIZE / 2.0 + (double) borderPixels / guiScale) + 1.0;
        Set<Long> itemDots = new HashSet<>();
        int maxDistance = AtlasSession.maxRadarDistance();
        double maxDistanceSq = (double) maxDistance * maxDistance;

        var remote = ClientPlayerPositions.remotePlayersIn(targetDimension);
        Set<UUID> seen = remote.isEmpty() ? null : new HashSet<>();
        float partialTick = minecraft.getDeltaTracker().getGameTimeDeltaPartialTick(false);
        double playerY = player.getPosition(partialTick).y;
        RadarStyle.ResolvedCategory[] styles = new RadarStyle.ResolvedCategory[RadarCategory.values().length];
        for (int pass = sameDimension ? 0 : 1; pass < (remote.isEmpty() ? 1 : 2); pass++) {
            boolean loaded = pass == 0;
            Iterable<? extends Entity> entities = loaded ? level.entitiesForRendering() : remote;
            for (Entity entity : entities) {
                if (seen != null && !seen.add(entity.getUUID()) && !loaded) continue;
                boolean sharedPlayer = entity instanceof Player
                        && (RadarStyle.isTeammate(entity)
                                || ClientPlayerPositions.sharedVisible(entity.getUUID(), targetDimension));
                if (entity == player || entity.isRemoved()
                        || (sameDimension && !sharedPlayer && entity.distanceToSqr(player) > maxDistanceSq)) {
                    continue;
                }
                RadarCategory category = RadarCategory.classify(entity);
                if (category == null
                        || !RadarStyle.visible(config.radar.categories, category)) {
                    continue;
                }
                RadarStyle.ResolvedCategory resolved = styles[category.ordinal()];
                if (resolved == null) {
                    resolved = RadarStyle.resolve(config.radar, category);
                    styles[category.ordinal()] = resolved;
                }
                RadarDisplayMode mode = resolved.displayMode();
                if (mode == RadarDisplayMode.OFF) {
                    continue;
                }
                boolean expandAllIcons = mode == RadarDisplayMode.ICON
                        || (mode == RadarDisplayMode.HYBRID && playerListDown);
                boolean showNames = resolved.nameDisplay().visible(playerListDown);
                int dotSize = category.dotDiameter(resolved.dotSize());
                RadarDotShape dotShape = resolved.dotShape();

                float opacity = 1.0F;
                if (category == RadarCategory.PLAYER && !RadarStyle.isTeammate(entity)) {
                    if (sameDimension) {
                        opacity = VisibilityGate.opacity(level, player, entity);
                        if (opacity <= 0.0F) {
                            continue;
                        }
                    } else {
                        NonTeamVisibility policy = AtlasSession.nonTeamVisibility();
                        if (policy == NonTeamVisibility.NEVER
                                || (policy == NonTeamVisibility.VISIBLE_ONLY
                                        && !ClientPlayerPositions.sharedVisible(entity.getUUID(), targetDimension))) {
                            continue;
                        }
                    }
                }
                // 已加载实体与小地图中心使用同一帧插值；同步代理不参与世界 tick，不能使用其旧坐标插值。
                Vec3 position = loaded ? entity.getPosition(partialTick) : entity.position();
                double[] screen = projection.project(position);
                double screenX = screen[0];
                double screenY = screen[1];
                boolean drawHead = opacity >= 1.0F && category == RadarCategory.PLAYER
                        && shouldDrawPlayerHead(mode, playerListDown);
                boolean drawIcon = opacity >= 1.0F && expandAllIcons
                        && category != RadarCategory.ITEM && category != RadarCategory.PLAYER;
                // 载具、展示框和盔甲架等不依赖刷怪蛋；展开时始终显示其模型。
                boolean modelIcons = modelMobs || category == RadarCategory.MISC;
                int iconSize = modelIcons ? MODEL_SIZE : EGG_SIZE;
                double margin = drawHead ? headMargin
                        : drawIcon ? Math.sqrt(2.0) * iconSize / 2.0 + 1.0 : (dotSize + 2) / 2.0 + 1.0;
                if (!projection.contains(screenX, screenY, margin)) {
                    continue;
                }
                // 头像和物品图标没有透明度参数，渐隐阶段改用圆点保持同样的衰减规则。
                if (drawHead) {
                    drawPlayerHead(graphics, entity, screenX, screenY, guiScale, borderPixels);
                } else if (!drawIcon || !drawEntityIcon(graphics, entity.getType(), screenX, screenY, modelIcons)) {
                    if (category == RadarCategory.ITEM
                            && !itemDots.add(packScreen(screenX, screenY))) {
                        continue;
                    }
                    // 同维度的同步玩家没有本地方块光，退回当前天光。跨维度不比较高度或套用本地光照。
                    int light = loaded ? level.getMaxLocalRawBrightness(entity.blockPosition())
                            : sameDimension ? 15 - level.getSkyDarken() : 15;
                    double deltaY = sameDimension ? position.y - playerY : 0.0;
                    if (category == RadarCategory.PLAYER && RadarStyle.isTeammate(entity)) {
                        var team = TeamProviders.active().teamIdOf(entity.getUUID());
                        int outline = dotColor(TeamProviders.active().teamColor(team), light, deltaY, opacity);
                        drawDot(graphics, screenX, screenY, dotSize + 2, outline, dotShape);
                    }
                    int color = dotColor(RadarStyle.color(config.radar.categories, category, entity),
                            light, deltaY, opacity);
                    drawDot(graphics, screenX, screenY, dotSize, color, dotShape);
                }
                if (showNames) {
                    drawName(graphics, minecraft, projection, entity, screenX, screenY, margin, opacity,
                            config.radar.nameScale);
                }
            }
        }
    }

    record RadarTarget<T>(T entity, boolean loaded) {
    }

    static <T> List<RadarTarget<T>> collectTargets(
            Iterable<? extends T> loadedEntities,
            Iterable<? extends T> remotePlayers,
            Function<T, UUID> uuidExtractor) {
        List<RadarTarget<T>> targets = new ArrayList<>();
        Set<UUID> loadedIds = new HashSet<>();
        for (T entity : loadedEntities) {
            targets.add(new RadarTarget<>(entity, true));
            loadedIds.add(uuidExtractor.apply(entity));
        }
        for (T remote : remotePlayers) {
            if (loadedIds.add(uuidExtractor.apply(remote))) {
                targets.add(new RadarTarget<>(remote, false));
            }
        }
        return targets;
    }

    static Vec3 selectPosition(boolean loaded, Supplier<Vec3> interpolated, Supplier<Vec3> current) {
        return loaded ? interpolated.get() : current.get();
    }

    private static boolean playerListHeld(Minecraft minecraft) {
        if (minecraft.gui.screen() instanceof WorldMapScreen map) {
            return map.playerListKeyHeld();
        }
        return minecraft.gui.screen() == null && minecraft.options.keyPlayerList.isDown();
    }

    static final double MIN_NAME_SCALE = 0.5;
    static final double MAX_NAME_SCALE = 2.0;

    record NameBox(double left, double top, double right, double bottom, double pad, float scale) {
    }

    static float nameScale(double configured) {
        return (float) ConfigBounds.clamp(configured, MIN_NAME_SCALE, MAX_NAME_SCALE);
    }

    static NameBox layoutNameBox(double x, double y, double radius,
            int textWidth, int textHeight, double configuredScale) {
        float scale = nameScale(configuredScale);
        double scaledWidth = textWidth * (double) scale;
        double scaledHeight = textHeight * (double) scale;
        double left = x - scaledWidth / 2.0;
        double top = y + radius + 1.0;
        return new NameBox(left, top, left + scaledWidth, top + scaledHeight, scale, scale);
    }

    /// 名称必须完整落在地图内；圆形地图逐角检查，避免长标签穿过黑色边框。
    /// 保留亚像素坐标并通过 pose 平移/缩放绘制，避免平移与缩放地图时名称逐像素抖动。
    private static void drawName(GuiGraphicsExtractor graphics, Minecraft minecraft, MarkerProjection projection,
            Entity entity, double x, double y, double radius, float opacity, double configuredScale) {
        // 旧版字体渲染会把极低 alpha 视为未指定颜色，渐隐末尾不再提交文字。
        if (opacity <= 0.02F) return;
        String name = minecraft.font.plainSubstrByWidth(entity.getName().getString(), 120);
        int textWidth = minecraft.font.width(name);
        NameBox box = layoutNameBox(x, y, radius, textWidth, minecraft.font.lineHeight, configuredScale);
        if (!projection.contains(box.left() - box.pad(), box.top() - box.pad(), 0)
                || !projection.contains(box.right() + box.pad(), box.top() - box.pad(), 0)
                || !projection.contains(box.left() - box.pad(), box.bottom() + box.pad(), 0)
                || !projection.contains(box.right() + box.pad(), box.bottom() + box.pad(), 0)) return;
        graphics.pose().pushMatrix();
        graphics.pose().translate((float) box.left(), (float) box.top());
        graphics.pose().scale(box.scale(), box.scale());
        graphics.fill(-1, -1, textWidth + 1, minecraft.font.lineHeight + 1, applyOpacity(0x88000000, opacity));
        graphics.text(minecraft.font, name, 0, 0, applyOpacity(0xFFFFFFFF, opacity), false);
        graphics.pose().popMatrix();
    }

    /// 地图坐标转换与视口裁剪。
    private interface MarkerProjection {
        double[] project(Vec3 position);

        boolean contains(double x, double y, double margin);
    }

    /// 光照只调明暗，高差只调透明度。上下对称的曲线让小幅跳跃不闪烁，远处仍保留淡点。
    static int dotColor(int argb, int light, double deltaY, float visibility) {
        int brightness = 70 + 2 * Math.clamp(light, 0, 15);
        double distance = deltaY / HALF_FADE_HEIGHT;
        float alpha = FAR_ALPHA + (NEAR_ALPHA - FAR_ALPHA) / (float) (1.0 + distance * distance);
        return applyOpacity(MapPalette.scale(argb, brightness), visibility * alpha);
    }

    /// 把屏幕坐标按 4 像素粒度打包，用于合并同格掉落物。
    private static long packScreen(double screenX, double screenZ) {
        long gx = Math.round(screenX / ITEM_MERGE_PIXELS);
        long gz = Math.round(screenZ / ITEM_MERGE_PIXELS);
        return (gx << 32) ^ (gz & 0xFFFFFFFFL);
    }

    /// 按不透明度缩放颜色的 alpha 通道。
    private static int applyOpacity(int argb, float opacity) {
        if (opacity >= 1.0F) {
            return argb;
        }
        int alpha = Math.round(((argb >>> 24) & 0xFF) * Math.max(0.0F, opacity));
        return (alpha << 24) | (argb & 0xFFFFFF);
    }

    private static void drawDot(GuiGraphicsExtractor graphics, double screenX, double screenZ,
            int size, int color, RadarDotShape shape) {
        if (shape == RadarDotShape.DIAMOND) {
            MapMarkerRenderer.drawDiamond(graphics, screenX, screenZ, size, color);
        } else {
            MapMarkerRenderer.drawDot(graphics, screenX, screenZ, size, color);
        }
    }

    /// 模型等待烘焙、渲染器不兼容或没有对应刷怪蛋时，仍保留该实体的雷达点。
    private static boolean drawEntityIcon(GuiGraphicsExtractor graphics, EntityType<?> type, double screenX,
            double screenZ, boolean modelIcons) {
        if (modelIcons) {
            return RadarModelIcons.draw(graphics, type, screenX, screenZ, MODEL_SIZE);
        }
        var egg = SpawnEggItem.byId(type).orElse(null);
        if (egg == null) {
            return false;
        }
        graphics.pose().pushMatrix();
        graphics.pose().translate((float) screenX, (float) screenZ);
        graphics.pose().scale(EGG_SIZE / 16.0F, EGG_SIZE / 16.0F);
        graphics.item(new ItemStack(egg), -8, -8);
        graphics.pose().popMatrix();
        return true;
    }

    /// 是否以玩家头像渲染玩家标记。
    ///
    /// 图标模式下恒为头像；混合联动模式下仅在按住玩家列表键时切换为头像。
    static boolean shouldDrawPlayerHead(RadarDisplayMode mode, boolean playerListDown) {
        return mode == RadarDisplayMode.ICON
                || (mode == RadarDisplayMode.HYBRID && playerListDown);
    }

    /// 玩家头像按黑边、皮肤、帽子层的顺序绘制。
    private static void drawPlayerHead(GuiGraphicsExtractor graphics, Entity entity, double screenX,
            double screenZ, int guiScale, int borderPixels) {
        Identifier skinTexture = resolveSkinTexture(entity);
        graphics.pose().pushMatrix();
        graphics.pose().translate((float) (screenX - HEAD_SIZE / 2.0),
                (float) (screenZ - HEAD_SIZE / 2.0));
        // 按物理像素绘制细边，在较大的 GUI 缩放下也不会挤占头像。
        graphics.pose().scale(1.0F / guiScale);
        int size = HEAD_SIZE * guiScale;
        graphics.fill(-borderPixels, -borderPixels, size + borderPixels, size + borderPixels, 0xFF000000);
        // 玩家皮肤纹理中头部正面区域为 (8, 8, 8, 8)，帽子层为 (40, 8, 8, 8)。
        graphics.blit(RenderPipelines.GUI_TEXTURED, skinTexture, 0, 0, 8.0F, 8.0F,
                size, size, 8, 8, 64, 64);
        graphics.blit(RenderPipelines.GUI_TEXTURED, skinTexture, 0, 0, 40.0F, 8.0F,
                size, size, 8, 8, 64, 64);
        graphics.pose().popMatrix();
    }

    /// 解析皮肤纹理；纹理不可用时返回默认皮肤。
    private static Identifier resolveSkinTexture(Entity entity) {
        if (entity instanceof AbstractClientPlayer player) {
            var texture = player.getSkin().body();
            if (texture != null && texture.texturePath() != null) {
                return texture.texturePath();
            }
        }
        return DefaultPlayerSkin.get(entity.getUUID()).body().texturePath();
    }
}
