package dev.dubhe.map.client.map;

import net.minecraft.world.level.ChunkPos;
import org.junit.jupiter.api.Assertions;
import org.junit.jupiter.api.Test;

import java.util.HashSet;
import java.util.List;
import java.util.Set;

/// 区块画笔轨迹插值测试。
class ClaimBrushPathTest {
    @Test
    void singleChunkReturnsItself() {
        ChunkPos chunk = new ChunkPos(4, -7);
        Assertions.assertEquals(List.of(chunk), ClaimBrushPath.lineBetween(chunk, chunk));
    }

    @Test
    void cardinalLinesContainEveryIntermediateChunk() {
        Assertions.assertEquals(
                List.of(new ChunkPos(0, 0), new ChunkPos(1, 0), new ChunkPos(2, 0), new ChunkPos(3, 0)),
                ClaimBrushPath.lineBetween(new ChunkPos(0, 0), new ChunkPos(3, 0)));
        Assertions.assertEquals(
                List.of(new ChunkPos(2, 1), new ChunkPos(2, 0), new ChunkPos(2, -1), new ChunkPos(2, -2)),
                ClaimBrushPath.lineBetween(new ChunkPos(2, 1), new ChunkPos(2, -2)));
    }

    @Test
    void diagonalAndSlopedLinesAreContinuousAndEndpointExact() {
        assertContinuous(new ChunkPos(0, 0), new ChunkPos(5, 5));
        assertContinuous(new ChunkPos(-3, 4), new ChunkPos(6, -1));
        assertContinuous(new ChunkPos(10, -2), new ChunkPos(-4, 7));
    }

    private static void assertContinuous(ChunkPos from, ChunkPos to) {
        List<ChunkPos> path = ClaimBrushPath.lineBetween(from, to);
        Assertions.assertEquals(from, path.getFirst());
        Assertions.assertEquals(to, path.getLast());
        int expectedLength = Math.max(Math.abs(to.x() - from.x()), Math.abs(to.z() - from.z())) + 1;
        Assertions.assertEquals(expectedLength, path.size());
        Set<ChunkPos> seen = new HashSet<>();
        for (int i = 0; i < path.size(); i++) {
            Assertions.assertTrue(seen.add(path.get(i)), "路径不应包含重复区块");
            if (i > 0) {
                ChunkPos prev = path.get(i - 1);
                ChunkPos curr = path.get(i);
                int stepX = Math.abs(curr.x() - prev.x());
                int stepZ = Math.abs(curr.z() - prev.z());
                Assertions.assertTrue(Math.max(stepX, stepZ) == 1,
                        "相邻区块必须紧邻，无跳格：" + prev + " -> " + curr);
            }
        }
    }
}
