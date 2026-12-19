package dev.dubhe.map.territory;

import net.minecraft.world.level.ChunkPos;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

/// 领地区块的横向路段与二维矩形压缩。
///
/// 大面积领地的区块集合通常成片连续，逐区块 `fill` 会产生冗余绘制调用和内部接缝。
/// 本工具先按行合并为横向路段，再将相邻 Z 行上起止 X 相同的路段合并为二维矩形。
public final class TerritoryRuns {
    private TerritoryRuns() {
    }

    /// 一条横向连续路段：`z` 行上 `[startX, endX]`（含两端）全部属于领地。
    public record Run(int startX, int endX, int z) {
        /// 该段包含的区块数。
        public int length() {
            return this.endX - this.startX + 1;
        }
    }

    /// 合并后的二维连续区块矩形：`[startX, endX] × [startZ, endZ]`（含两端）。
    public record Rect(int startX, int endX, int startZ, int endZ) {
        public int width() {
            return this.endX - this.startX + 1;
        }

        public int height() {
            return this.endZ - this.startZ + 1;
        }

        public int area() {
            return this.width() * this.height();
        }
    }

    /// 把区块集合压缩为横向路段列表。
    ///
    /// 输出按 `z` 升序、再按 `startX` 升序排列，保证绘制顺序稳定。
    public static List<Run> of(Set<ChunkPos> chunks) {
        Map<Integer, List<Integer>> rows = new HashMap<>();
        for (ChunkPos pos : chunks) {
            rows.computeIfAbsent(pos.z(), ignored -> new ArrayList<>()).add(pos.x());
        }
        List<Run> runs = new ArrayList<>();
        List<Integer> sortedZ = new ArrayList<>(rows.keySet());
        sortedZ.sort(Integer::compareTo);
        for (int z : sortedZ) {
            List<Integer> xs = rows.get(z);
            xs.sort(Integer::compareTo);
            int start = xs.get(0);
            int previous = start;
            for (int index = 1; index < xs.size(); index++) {
                int current = xs.get(index);
                if (current == previous + 1) {
                    previous = current;
                    continue;
                }
                runs.add(new Run(start, previous, z));
                start = current;
                previous = current;
            }
            runs.add(new Run(start, previous, z));
        }
        return runs;
    }

    /// 将相邻 Z 行上起止 X 相同的横向路段合并为二维矩形，减少内部接缝与绘制调用。
    public static List<Rect> rects(Set<ChunkPos> chunks) {
        List<Run> runs = of(chunks);
        if (runs.isEmpty()) {
            return List.of();
        }
        List<Rect> result = new ArrayList<>();
        Map<Long, Rect> active = new HashMap<>();
        Map<Long, Rect> nextActive = new HashMap<>();
        int index = 0;
        while (index < runs.size()) {
            int currentZ = runs.get(index).z();
            while (index < runs.size() && runs.get(index).z() == currentZ) {
                Run run = runs.get(index++);
                long key = ((long) run.startX() << 32) ^ (run.endX() & 0xFFFFFFFFL);
                Rect previous = active.remove(key);
                if (previous != null && previous.endZ() == currentZ - 1) {
                    nextActive.put(key, new Rect(run.startX(), run.endX(), previous.startZ(), currentZ));
                } else {
                    if (previous != null) {
                        result.add(previous);
                    }
                    nextActive.put(key, new Rect(run.startX(), run.endX(), currentZ, currentZ));
                }
            }
            result.addAll(active.values());
            active.clear();
            Map<Long, Rect> swap = active;
            active = nextActive;
            nextActive = swap;
        }
        result.addAll(active.values());
        result.sort(Comparator.comparingInt(Rect::startZ).thenComparingInt(Rect::startX));
        return result;
    }

    /// 压缩后段数相对原始区块数的比例，用于诊断。
    public static double compressionRatio(Set<ChunkPos> chunks) {
        if (chunks.isEmpty()) {
            return 1.0;
        }
        return (double) of(chunks).size() / chunks.size();
    }
}
