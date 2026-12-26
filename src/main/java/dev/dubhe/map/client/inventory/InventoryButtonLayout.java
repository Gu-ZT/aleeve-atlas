package dev.dubhe.map.client.inventory;

import java.util.ArrayList;
import java.util.List;

/// 玩家背包左上角快捷按钮的排布求解器。
///
/// 保持纯坐标计算、不依赖 Minecraft 运行时类，以便直接做单元测试，
/// 并与同系列模组（如 `bonded_peaks`）共用完全一致的格子尺寸与步进契约。
public final class InventoryButtonLayout {
    public static final int ORIGIN_X = 4;
    public static final int ORIGIN_Y = 4;
    public static final int SIZE = 20;
    public static final int GAP = 4;
    public static final int STEP = SIZE + GAP;
    public static final int ICON_PADDING = 2;

    private InventoryButtonLayout() {
    }

    /// 已有控件的屏幕边界与可见状态。
    public record WidgetBounds(int x, int y, int width, int height, boolean visible) {
        public WidgetBounds(int x, int y, int width, int height) {
            this(x, y, width, height, true);
        }

        boolean intersects(int rx, int ry, int rw, int rh) {
            return rx < this.x + this.width
                    && rx + rw > this.x
                    && ry < this.y + this.height
                    && ry + rh > this.y;
        }
    }

    /// 求解得到的按钮左上角坐标。
    public record Position(int x, int y) {
    }

    /// 在屏幕左上角按水平网格查找第一个不与可见非全屏控件重叠的按钮位置。
    ///
    /// 从 `(ORIGIN_X, ORIGIN_Y)` 开始，每次碰撞后右移 `STEP`；超出 `screenWidth - ORIGIN_X` 时
    /// 换行到 `(ORIGIN_X, y + STEP)`。若屏幕内无空闲格子则回退到原点。
    public static Position resolve(int screenWidth, int screenHeight, List<WidgetBounds> existingWidgets) {
        if (screenWidth <= 0 || screenHeight <= 0 || existingWidgets.isEmpty()) {
            return new Position(ORIGIN_X, ORIGIN_Y);
        }
        List<WidgetBounds> obstacles = filterObstacles(screenWidth, screenHeight, existingWidgets);
        if (obstacles.isEmpty()) {
            return new Position(ORIGIN_X, ORIGIN_Y);
        }

        int maxLeft = screenWidth - ORIGIN_X - SIZE;
        int maxTop = screenHeight - SIZE;
        int x = ORIGIN_X;
        int y = ORIGIN_Y;
        while (true) {
            if (!collides(x, y, obstacles)) {
                return new Position(x, y);
            }
            x += STEP;
            if (x > maxLeft) {
                x = ORIGIN_X;
                y += STEP;
                if (y > maxTop) {
                    return new Position(ORIGIN_X, ORIGIN_Y);
                }
            }
        }
    }

    /// 过滤掉不可见、尺寸无效以及覆盖半屏以上的背景型控件。
    public static boolean isObstacle(WidgetBounds widget, int screenWidth, int screenHeight) {
        if (!widget.visible() || widget.width() <= 0 || widget.height() <= 0) {
            return false;
        }
        return !(widget.width() >= screenWidth / 2 && widget.height() >= screenHeight / 2);
    }

    private static List<WidgetBounds> filterObstacles(
            int screenWidth, int screenHeight, List<WidgetBounds> widgets) {
        List<WidgetBounds> result = new ArrayList<>(widgets.size());
        for (WidgetBounds widget : widgets) {
            if (isObstacle(widget, screenWidth, screenHeight)) {
                result.add(widget);
            }
        }
        return result;
    }

    private static boolean collides(int x, int y, List<WidgetBounds> obstacles) {
        for (WidgetBounds obstacle : obstacles) {
            if (obstacle.intersects(x, y, SIZE, SIZE)) {
                return true;
            }
        }
        return false;
    }
}
