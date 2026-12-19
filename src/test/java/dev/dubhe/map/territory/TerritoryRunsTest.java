package dev.dubhe.map.territory;

import net.minecraft.world.level.ChunkPos;
import org.junit.jupiter.api.Assertions;
import org.junit.jupiter.api.Test;

import java.util.HashSet;
import java.util.List;
import java.util.Set;

/// 横向路段压缩测试。
class TerritoryRunsTest {
    @Test
    void contiguousRowBecomesSingleRun() {
        Set<ChunkPos> chunks = new HashSet<>();
        for (int x = 0; x < 5; x++) {
            chunks.add(new ChunkPos(x, 0));
        }
        List<TerritoryRuns.Run> runs = TerritoryRuns.of(chunks);
        Assertions.assertEquals(1, runs.size());
        Assertions.assertEquals(0, runs.get(0).startX());
        Assertions.assertEquals(4, runs.get(0).endX());
        Assertions.assertEquals(0, runs.get(0).z());
        Assertions.assertEquals(5, runs.get(0).length());
    }

    @Test
    void gapsSplitIntoMultipleRuns() {
        Set<ChunkPos> chunks = Set.of(
                new ChunkPos(0, 0), new ChunkPos(1, 0),
                new ChunkPos(5, 0), new ChunkPos(6, 0));
        List<TerritoryRuns.Run> runs = TerritoryRuns.of(chunks);
        Assertions.assertEquals(2, runs.size());
        Assertions.assertEquals(0, runs.get(0).startX());
        Assertions.assertEquals(1, runs.get(0).endX());
        Assertions.assertEquals(5, runs.get(1).startX());
        Assertions.assertEquals(6, runs.get(1).endX());
    }

    @Test
    void rowsAreOrderedByZ() {
        Set<ChunkPos> chunks = Set.of(
                new ChunkPos(0, 2), new ChunkPos(0, 0), new ChunkPos(0, 1));
        List<TerritoryRuns.Run> runs = TerritoryRuns.of(chunks);
        Assertions.assertEquals(3, runs.size());
        Assertions.assertEquals(0, runs.get(0).z());
        Assertions.assertEquals(1, runs.get(1).z());
        Assertions.assertEquals(2, runs.get(2).z());
    }

    @Test
    void largeRectangleCompressesWell() {
        Set<ChunkPos> chunks = new HashSet<>();
        for (int x = 0; x < 100; x++) {
            for (int z = 0; z < 100; z++) {
                chunks.add(new ChunkPos(x, z));
            }
        }
        // 10000 区块压缩为 100 段，绘制调用减少 100 倍。
        Assertions.assertEquals(100, TerritoryRuns.of(chunks).size());
        Assertions.assertTrue(TerritoryRuns.compressionRatio(chunks) < 0.02);
    }

    @Test
    void emptySetHasNoRuns() {
        Assertions.assertTrue(TerritoryRuns.of(Set.of()).isEmpty());
        Assertions.assertTrue(TerritoryRuns.rects(Set.of()).isEmpty());
    }

    @Test
    void solidRectangleMergesIntoSingleRect() {
        Set<ChunkPos> chunks = new HashSet<>();
        for (int x = -2; x <= 3; x++) {
            for (int z = 1; z <= 4; z++) {
                chunks.add(new ChunkPos(x, z));
            }
        }
        List<TerritoryRuns.Rect> rects = TerritoryRuns.rects(chunks);
        Assertions.assertEquals(1, rects.size());
        Assertions.assertEquals(new TerritoryRuns.Rect(-2, 3, 1, 4), rects.get(0));
        Assertions.assertEquals(24, rects.get(0).area());
    }

    @Test
    void lShapeMergesIntoTwoExactRects() {
        Set<ChunkPos> chunks = Set.of(
                new ChunkPos(0, 0), new ChunkPos(1, 0),
                new ChunkPos(0, 1), new ChunkPos(1, 1),
                new ChunkPos(0, 2));
        List<TerritoryRuns.Rect> rects = TerritoryRuns.rects(chunks);
        Assertions.assertEquals(List.of(
                new TerritoryRuns.Rect(0, 1, 0, 1),
                new TerritoryRuns.Rect(0, 0, 2, 2)), rects);
        assertExactCoverage(chunks, rects);
    }

    @Test
    void disjointAndGappedRowsDoNotMerge() {
        Set<ChunkPos> chunks = Set.of(
                new ChunkPos(0, 0), new ChunkPos(1, 0),
                new ChunkPos(0, 2), new ChunkPos(1, 2),
                new ChunkPos(5, 0), new ChunkPos(5, 1));
        List<TerritoryRuns.Rect> rects = TerritoryRuns.rects(chunks);
        Assertions.assertEquals(3, rects.size());
        assertExactCoverage(chunks, rects);
    }

    @Test
    void concaveShapePreservesExactCoverageWithoutOverlap() {
        Set<ChunkPos> chunks = Set.of(
                new ChunkPos(0, 0), new ChunkPos(1, 0), new ChunkPos(2, 0),
                new ChunkPos(0, 1), new ChunkPos(2, 1),
                new ChunkPos(0, 2), new ChunkPos(1, 2), new ChunkPos(2, 2));
        List<TerritoryRuns.Rect> rects = TerritoryRuns.rects(chunks);
        Assertions.assertEquals(4, rects.size());
        assertExactCoverage(chunks, rects);
    }

    private static void assertExactCoverage(Set<ChunkPos> expected, List<TerritoryRuns.Rect> rects) {
        Set<ChunkPos> covered = new HashSet<>();
        int areaSum = 0;
        for (TerritoryRuns.Rect rect : rects) {
            areaSum += rect.area();
            for (int z = rect.startZ(); z <= rect.endZ(); z++) {
                for (int x = rect.startX(); x <= rect.endX(); x++) {
                    Assertions.assertTrue(covered.add(new ChunkPos(x, z)), "重叠区块: " + x + "," + z);
                }
            }
        }
        Assertions.assertEquals(expected.size(), areaSum);
        Assertions.assertEquals(expected, covered);
    }
}
