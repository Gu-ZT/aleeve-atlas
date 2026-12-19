package dev.dubhe.map.client.territory;

import java.util.ArrayList;
import java.util.List;

/// 矩形与圆形求交后的填充行段计算。
///
/// 逐行计算矩形与圆的交集区间，并把裁剪区间一致的相邻行合并为一段，
/// 减少 HUD 绘制调用；线段数量与圆半径成线性关系，与面积无关。
public final class CircleClip {
    private CircleClip() {
    }

    /// 一段待填充的区域：左闭右开。
    ///
    /// @param left  左边界（含）
    /// @param top   上边界（含）
    /// @param right 右边界（不含）
    /// @param bottom 下边界（不含）
    public record Band(int left, int top, int right, int bottom) {
    }

    /// 计算矩形与圆的交集填充段。
    ///
    /// @param x       矩形左边界
    /// @param y       矩形上边界
    /// @param width   矩形宽度
    /// @param height  矩形高度
    /// @param centerX 圆心 X
    /// @param centerZ 圆心 Y
    /// @param radius  圆半径
    /// @return 覆盖交集的填充段，按行序排列
    public static List<Band> bands(int x, int y, int width, int height,
            double centerX, double centerZ, double radius) {
        List<Band> result = new ArrayList<>();
        int runStartRow = -1;
        int runLeft = 0;
        int runRight = 0;
        for (int row = y; row <= y + height; row++) {
            int left = 0;
            int right = 0;
            boolean visible = false;
            if (row < y + height) {
                double dy = row + 0.5 - centerZ;
                double spanSq = radius * radius - dy * dy;
                if (spanSq > 0.0) {
                    double span = Math.sqrt(spanSq);
                    left = Math.max(x, (int) Math.floor(centerX - span));
                    right = Math.min(x + width, (int) Math.ceil(centerX + span));
                    visible = right > left;
                }
            }
            // 与上一行裁剪区间一致则继续累积，否则冲刷上一段。
            if (visible && runStartRow >= 0 && left == runLeft && right == runRight) {
                continue;
            }
            if (runStartRow >= 0) {
                result.add(new Band(runLeft, runStartRow, runRight, row));
                runStartRow = -1;
            }
            if (visible) {
                runStartRow = row;
                runLeft = left;
                runRight = right;
            }
        }
        return result;
    }

    /// 亚像素精度的圆形裁剪水平行段。
    public record FloatBand(double left, double top, double right, double bottom) {
    }

    /// 计算亚像素矩形与圆的交集填充段，避免相邻区块取整产生接缝。
    public static List<FloatBand> clipRect(double left, double top, double right, double bottom,
            double centerX, double centerZ, double radius) {
        if (radius <= 0.0 || right <= left || bottom <= top) {
            return List.of();
        }
        double yMin = Math.max(top, centerZ - radius);
        double yMax = Math.min(bottom, centerZ + radius);
        if (yMax <= yMin || right <= centerX - radius || left >= centerX + radius) {
            return List.of();
        }
        double maxDx = Math.max(Math.abs(left - centerX), Math.abs(right - centerX));
        double maxDz = Math.max(Math.abs(top - centerZ), Math.abs(bottom - centerZ));
        if (maxDx * maxDx + maxDz * maxDz <= radius * radius) {
            return List.of(new FloatBand(left, top, right, bottom));
        }
        List<FloatBand> result = new ArrayList<>();
        double y = yMin;
        while (y < yMax) {
            double nextY = Math.min(yMax, Math.floor(y) + 1.0);
            if (nextY <= y) {
                nextY = Math.min(yMax, y + 1.0);
            }
            double dy = (y + nextY) * 0.5 - centerZ;
            double spanSq = radius * radius - dy * dy;
            if (spanSq > 0.0) {
                double span = Math.sqrt(spanSq);
                double bandLeft = Math.max(left, centerX - span);
                double bandRight = Math.min(right, centerX + span);
                if (bandRight > bandLeft) {
                    int lastIndex = result.size() - 1;
                    if (lastIndex >= 0) {
                        FloatBand previous = result.get(lastIndex);
                        if (previous.bottom() == y && previous.left() == bandLeft
                                && previous.right() == bandRight) {
                            result.set(lastIndex, new FloatBand(bandLeft, previous.top(), bandRight, nextY));
                            y = nextY;
                            continue;
                        }
                    }
                    result.add(new FloatBand(bandLeft, y, bandRight, nextY));
                }
            }
            y = nextY;
        }
        return result;
    }
}
