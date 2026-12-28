package dev.dubhe.map.client.map;

import dev.dubhe.map.client.AtlasKeyMappings;
import dev.dubhe.map.config.AtlasClientConfig;
import dev.dubhe.map.config.AtlasClientConfigs;
import dev.dubhe.map.config.ConfigBounds;
import dev.dubhe.map.config.MinimapBorderStyle;
import dev.dubhe.map.config.MinimapPosition;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.screens.inventory.EffectRenderingInventoryScreen;
import net.minecraft.client.player.LocalPlayer;
import net.neoforged.neoforge.client.extensions.common.IClientMobEffectExtensions;

/// 小地图在屏幕上的布局。
///
/// 同时供 HUD 渲染与实体雷达使用，保证地图像素与实体标记共用同一套坐标映射。
public record MinimapLayout(int x, int y, int size, double centerWorldX, double centerWorldY,
        double centerWorldZ, double zoom, double borderWidth, boolean isometric) {
    public MinimapLayout {
        zoom = ConfigBounds.clamp(zoom, MIN_ZOOM, MAX_ZOOM);
        // 小尺寸下为玩家指示器、方向文字和标点波纹保留足够的绘制空间。
        double maxWidth = Math.min(MinimapBorderStyle.MAX_WIDTH, Math.max(0, outerRadius(size) - 16));
        borderWidth = ConfigBounds.clamp(Double.isFinite(borderWidth) ? borderWidth
                : MinimapBorderStyle.DEFAULT_WIDTH, 0, maxWidth);
    }

    public MinimapLayout(int x, int y, int size, double centerWorldX, double centerWorldZ,
            double zoom, double borderWidth) {
        this(x, y, size, centerWorldX, 64.0, centerWorldZ, zoom, borderWidth, false);
    }

    public MinimapLayout(int x, int y, int size, double centerWorldX, double centerWorldZ, double zoom) {
        this(x, y, size, centerWorldX, 64.0, centerWorldZ, zoom, MinimapBorderStyle.DEFAULT_WIDTH, false);
    }

    public MinimapLayout(int x, int y, int size, double centerWorldX, double centerWorldZ) {
        this(x, y, size, centerWorldX, 64.0, centerWorldZ, 1.0, MinimapBorderStyle.DEFAULT_WIDTH, false);
    }

    public static final double MIN_ZOOM = 1.0;
    public static final double MAX_ZOOM = 4.0;
    public static final double DEFAULT_ZOOM = 1.5;
    /// 1.0 倍界面缩放时的小地图边长（GUI 像素）。
    public static final int BASE_SIZE = 128;
    /// 小地图与屏幕边缘的间距（GUI 像素）。
    static final int MARGIN = 6;
    /// 小地图可见基准范围；纹理额外覆盖旋转余量。
    public static final int COVERED_BLOCKS = 16 * 9;

    private static double focusProgress;
    private static long lastFocusUpdate;
    private static final MinimapZoom VIEW_ZOOM = new MinimapZoom();

    /// 根据配置与屏幕尺寸计算布局；玩家为空时返回 {@code null}。
    public static MinimapLayout of(AtlasClientConfig config, Minecraft minecraft) {
        LocalPlayer player = minecraft.player;
        if (player == null) {
            focusProgress = 0.0;
            lastFocusUpdate = 0L;
            return null;
        }
        int screenWidth = minecraft.getWindow().getGuiScaledWidth();
        int screenHeight = minecraft.getWindow().getGuiScaledHeight();
        int[] normal = computeBox(config.minimap.position, config.minimap.scale,
                config.minimap.offsetX, config.minimap.offsetY, screenWidth, screenHeight);
        int effects = effectBottom(minecraft, player, screenWidth - normal[0] - normal[2]);
        if (effects > 0) {
            avoidEffects(normal, config.minimap.position, screenHeight, effects,
                    MinimapRenderer.countInfoLines(config, minecraft));
        }
        boolean focused = focused(minecraft);
        long now = System.nanoTime();
        double elapsed = lastFocusUpdate == 0L ? 0.0 : (now - lastFocusUpdate) / 1.0E9;
        lastFocusUpdate = now;
        double delta = Math.min(elapsed, 0.1) * 8.0;
        focusProgress = focused ? Math.min(1.0, focusProgress + delta)
                : Math.max(0.0, focusProgress - delta);
        int[] box = normal;
        if (focusProgress > 0.0) {
            int[] expanded = focusedBox(screenWidth, screenHeight);
            box = new int[3];
            for (int index = 0; index < box.length; index++) {
                box[index] = (int) Math.round(normal[index]
                        + (expanded[index] - normal[index]) * focusProgress);
            }
        }
        var position = player.getPosition(minecraft.getTimer().getGameTimeDeltaPartialTick(false));
        ClientMapManager manager = AtlasClientMap.manager();
        boolean cave = manager != null && manager.displaySlice().cave();
        boolean isometric = manager != null ? manager.is25DActive() : config.map.enable25D;
        double zoom = VIEW_ZOOM.sample(MinimapZoom.target(config, cave), config.map.smoothZoom, now);
        return new MinimapLayout(box[0], box[1], box[2],
                position.x, position.y, position.z, zoom, config.minimap.borderWidth, isometric);
    }

    /// 计算小地图的尺寸与左上角坐标：`[x, y, size]`。
    ///
    /// 尺寸受限不超过屏幕短边可用空间，原点统一钳制到屏幕内，
    /// 避免极端缩放与自定义偏移下算出负坐标或溢出屏幕。
    static int[] computeBox(MinimapPosition position, double configuredScale, int offsetX,
            int offsetY, int screenWidth, int screenHeight) {
        float scale = (float) ConfigBounds.clamp(configuredScale, 0.5, 4.0);
        int margin = MARGIN;
        int maxSize = Math.max(BASE_SIZE / 2, Math.min(screenWidth, screenHeight) - margin * 2);
        int size = Math.min(Math.round(BASE_SIZE * scale), maxSize);
        int[] origin = switch (position) {
            case TOP_LEFT -> new int[] { margin, margin };
            case TOP_RIGHT -> new int[] { screenWidth - size - margin, margin };
            case BOTTOM_LEFT -> new int[] { margin, screenHeight - size - margin };
            case BOTTOM_RIGHT ->
                new int[] { screenWidth - size - margin, screenHeight - size - margin };
            case CUSTOM -> new int[] {
                    clamp(offsetX, 0, Math.max(0, screenWidth - size)),
                    clamp(offsetY, 0, Math.max(0, screenHeight - size)) };
        };
        origin[0] = clamp(origin[0], 0, Math.max(0, screenWidth - size));
        origin[1] = clamp(origin[1], 0, Math.max(0, screenHeight - size));
        return new int[] { origin[0], origin[1], size };
    }

    /// 与 Hud.extractEffects 使用相同的可见性和分行规则，背包自行显示效果时不占用 HUD。
    private static int effectBottom(Minecraft minecraft, LocalPlayer player, int rightGap) {
        var effects = player.getActiveEffects();
        var screen = minecraft.screen;
        if (effects.isEmpty() || (screen instanceof EffectRenderingInventoryScreen<?> inv && inv.canSeeEffects())) return 0;
        int beneficial = 0;
        int other = 0;
        for (var effect : effects) {
            if (!effect.showIcon() || !IClientMobEffectExtensions.of(effect).isVisibleInGui(effect)) continue;
            if (effect.getEffect().value().isBeneficial()) beneficial++;
            else other++;
        }
        return effectBottom(rightGap, beneficial, other, minecraft.isDemo());
    }

    static int effectBottom(int rightGap, int beneficial, int other, boolean demo) {
        // 每行从右向左按 25 像素排列。即使第一行为空，非增益效果仍在第二行。
        int top = demo ? 16 : 1;
        if (other * 25 > rightGap) return top + 26 + 24;
        return beneficial * 25 > rightGap ? top + 24 : 0;
    }

    static void avoidEffects(int[] box, MinimapPosition position, int screenHeight, int bottom, int infoLines) {
        boolean above = position == MinimapPosition.BOTTOM_LEFT || position == MinimapPosition.BOTTOM_RIGHT;
        int infoHeight = infoLines == 0 ? 0 : 4 + infoLines * 10;
        int top = bottom + MARGIN + (above ? infoHeight : 0);
        if (bottom == 0 || box[1] >= top) return;
        // 极大缩放时给信息栏也留出空间，右侧预设保持右边缘不动。
        int available = Math.max(1, screenHeight - bottom - 2 * MARGIN - infoHeight);
        int size = Math.min(box[2], available);
        if (position == MinimapPosition.TOP_RIGHT || position == MinimapPosition.BOTTOM_RIGHT) {
            box[0] += box[2] - size;
        }
        box[1] = Math.min(top, screenHeight - size);
        box[2] = size;
    }

    public static boolean focused(Minecraft minecraft) {
        return minecraft.screen == null && AtlasKeyMappings.FOCUS_MINIMAP.isDown();
    }

    static int[] focusedBox(int screenWidth, int screenHeight) {
        int size = Math.max(1, Math.min(screenWidth, screenHeight));
        return new int[] { (screenWidth - size) / 2, (screenHeight - size) / 2, size };
    }

    public double coveredBlocks() {
        return COVERED_BLOCKS / this.zoom;
    }

    /// 旧边框的外沿在面板内半个 GUI 像素处，与 minimap.vsh 一致。
    private static double outerRadius(int size) {
        return (size - 1) / 2.0;
    }

    /// 标记和覆层都限制在边框或渐隐区以内。
    public double contentRadius() {
        return outerRadius(this.size) - this.borderWidth;
    }

    /// 方形裁剪只能用整数坐标，向内取整以免覆层盖住边框。
    public int clipInset() {
        return (int) Math.ceil(this.size / 2.0 - this.contentRadius());
    }

    /// 方形旋转前的绘制边长，保证旋转后的可视方形四角均有地形。
    public static int squareDrawSize(int visibleSize) {
        return (int) Math.ceil(visibleSize * Math.sqrt(2.0));
    }

    /// 世界坐标 → 小地图屏幕坐标（X 轴）。
    public double worldToScreenX(double worldX) {
        double centerScreenX = this.x + this.size / 2.0;
        return centerScreenX + (worldX - this.centerWorldX) / this.coveredBlocks() * this.size;
    }

    /// 世界坐标 → 小地图屏幕坐标（Z 轴；2.5D 模式下以玩家当前高度作为参考平面）。
    public double worldToScreenZ(double worldZ) {
        return this.worldToScreenY(this.centerWorldY, worldZ);
    }

    /// 世界坐标 `(worldY, worldZ)` → 小地图屏幕垂直坐标；2.5D 模式下应用南向北正交斜投影。
    public double worldToScreenY(double worldY, double worldZ) {
        double centerScreenZ = this.y + this.size / 2.0;
        if (this.isometric) {
            double centerV = dev.dubhe.map.iso.IsoProjection.v(this.centerWorldY, this.centerWorldZ);
            double v = dev.dubhe.map.iso.IsoProjection.v(worldY, worldZ);
            return centerScreenZ + (v - centerV) / this.coveredBlocks() * this.size;
        }
        return centerScreenZ + (worldZ - this.centerWorldZ) / this.coveredBlocks() * this.size;
    }

    /// 标记位置随地图旋转，调用方在旋转后的坐标上绘制不旋转的图标。
    public double[] rotatedScreenPoint(double worldX, double worldZ, double rotationDegrees) {
        return this.rotatedScreenPoint(worldX, this.centerWorldY, worldZ, rotationDegrees);
    }

    /// 3D 标记位置随地图旋转（2.5D 模式下按真实 Y 高度投影）。
    public double[] rotatedScreenPoint(double worldX, double worldY, double worldZ, double rotationDegrees) {
        return rotatePoint(this.worldToScreenX(worldX), this.worldToScreenY(worldY, worldZ),
                this.x + this.size / 2.0, this.y + this.size / 2.0, rotationDegrees);
    }

    public static double[] rotatePoint(double screenX, double screenZ,
            double centerX, double centerZ, double rotationDegrees) {
        double dx = screenX - centerX;
        double dz = screenZ - centerZ;
        double radians = Math.toRadians(rotationDegrees);
        return new double[] {
            centerX + dx * Math.cos(radians) - dz * Math.sin(radians),
            centerZ + dx * Math.sin(radians) + dz * Math.cos(radians)
        };
    }

    /// 判断屏幕坐标是否落在小地图范围内（圆形形态下按圆形判定）。
    public boolean contains(double screenX, double screenZ, boolean circular) {
        return this.contains(screenX, screenZ, circular, 0.0);
    }

    public boolean contains(double screenX, double screenZ, boolean circular, double margin) {
        double centerX = this.x + this.size / 2.0;
        double centerZ = this.y + this.size / 2.0;
        double dx = screenX - centerX;
        double dz = screenZ - centerZ;
        double half = this.contentRadius() - margin;
        if (circular) {
            return Math.sqrt(dx * dx + dz * dz) <= half;
        }
        return Math.abs(dx) <= half && Math.abs(dz) <= half;
    }

    /// 按当前地图旋转角判断坐标是否落在可视范围内，供标记分类使用。
    public boolean containsRotated(double screenX, double screenZ, boolean circular) {
        return this.containsRotated(screenX, screenZ, circular, currentRotationDegrees());
    }

    /// 按指定地图旋转角判断坐标是否落在可视范围内。
    public boolean containsRotated(double screenX, double screenZ, boolean circular,
            double rotationDegrees) {
        double centerX = this.x + this.size / 2.0;
        double centerZ = this.y + this.size / 2.0;
        double dx = screenX - centerX;
        double dz = screenZ - centerZ;
        double half = this.contentRadius();
        if (circular) {
            return Math.sqrt(dx * dx + dz * dz) <= half;
        }
        double radians = Math.toRadians(rotationDegrees);
        double rotatedX = dx * Math.cos(radians) - dz * Math.sin(radians);
        double rotatedZ = dx * Math.sin(radians) + dz * Math.cos(radians);
        return Math.abs(rotatedX) <= half && Math.abs(rotatedZ) <= half;
    }

    /// 把标记中心限制在地图边界内，并为标记半径预留边距。
    ///
    /// 圆形地图按半径缩放，方形地图按旋转后的最大坐标轴等比缩放；
    /// 标记方向保持不变，旋转后的中心仍落在可视方框内。
    public double[] fitInside(double screenX, double screenZ, boolean circular, double margin) {
        return this.fitInside(screenX, screenZ, circular, margin, currentRotationDegrees());
    }

    /// 按指定地图旋转角约束标记中心，供方向与旋转边界测试使用。
    public double[] fitInside(double screenX, double screenZ, boolean circular, double margin,
            double rotationDegrees) {
        double centerX = this.x + this.size / 2.0;
        double centerZ = this.y + this.size / 2.0;
        double dx = screenX - centerX;
        double dz = screenZ - centerZ;
        double limit = Math.max(0.0, this.contentRadius() - margin);
        if (circular) {
            double length = Math.sqrt(dx * dx + dz * dz);
            if (length > limit && length > 0.0) {
                double scale = limit / length;
                dx *= scale;
                dz *= scale;
            }
        } else {
            double radians = Math.toRadians(rotationDegrees);
            double rotatedX = dx * Math.cos(radians) - dz * Math.sin(radians);
            double rotatedZ = dx * Math.sin(radians) + dz * Math.cos(radians);
            double maxAxis = Math.max(Math.abs(rotatedX), Math.abs(rotatedZ));
            if (maxAxis > limit && maxAxis > 0.0) {
                double scale = limit / maxAxis;
                dx *= scale;
                dz *= scale;
            }
        }
        return new double[] { centerX + dx, centerZ + dz };
    }

    private static double currentRotationDegrees() {
        Minecraft minecraft = Minecraft.getInstance();
        if (minecraft == null || minecraft.player == null) {
            return 0.0;
        }
        return MinimapRenderer.mapRotationDegrees(minecraft.player.getYRot(),
                AtlasClientConfigs.CONFIG.minimap.lockNorth);
    }

    private static int clamp(int value, int min, int max) {
        if (max < min) {
            return min;
        }
        return Math.max(min, Math.min(max, value));
    }
}
