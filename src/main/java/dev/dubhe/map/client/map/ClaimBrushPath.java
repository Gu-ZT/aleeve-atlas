package dev.dubhe.map.client.map;

import net.minecraft.world.level.ChunkPos;

import java.util.ArrayList;
import java.util.List;
import java.util.Objects;

/// 区块画笔轨迹插值工具。
///
/// 使用 Bresenham 直线算法补齐相邻鼠标拖拽事件间的区块坐标，避免快速移动时出现断层。
final class ClaimBrushPath {
    private ClaimBrushPath() {
    }

    /// 返回从 {@code from} 到 {@code to}（含首尾）的连续区块坐标列表。
    static List<ChunkPos> lineBetween(ChunkPos from, ChunkPos to) {
        Objects.requireNonNull(from, "from");
        Objects.requireNonNull(to, "to");
        int x = from.x();
        int z = from.z();
        int targetX = to.x();
        int targetZ = to.z();
        long dx = Math.abs((long) targetX - x);
        long dz = Math.abs((long) targetZ - z);
        int stepX = Integer.compare(targetX, x);
        int stepZ = Integer.compare(targetZ, z);
        long error = dx - dz;
        List<ChunkPos> path = new ArrayList<>((int) Math.min(Integer.MAX_VALUE, Math.max(dx, dz) + 1));
        while (true) {
            path.add(new ChunkPos(x, z));
            if (x == targetX && z == targetZ) {
                break;
            }
            long twiceError = error * 2L;
            if (twiceError > -dz) {
                error -= dz;
                x += stepX;
            }
            if (twiceError < dx) {
                error += dx;
                z += stepZ;
            }
        }
        return path;
    }
}
