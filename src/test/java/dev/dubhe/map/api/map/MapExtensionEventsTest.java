package dev.dubhe.map.api.map;

import dev.dubhe.map.api.territory.TerritoryGroup;
import dev.dubhe.map.territory.SimpleTerritory;
import net.minecraft.core.BlockPos;
import net.minecraft.network.chat.Component;
import net.minecraft.world.level.ChunkPos;
import net.minecraft.world.level.Level;
import org.junit.jupiter.api.Assertions;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.List;
import java.util.Set;
import java.util.concurrent.atomic.AtomicInteger;

/// 世界地图右键菜单与小地图信息栏扩展事件测试。
class MapExtensionEventsTest {
    @Test
    void contextMenuEventPreservesDataOrderAndImmutability() {
        ChunkPos chunk = new ChunkPos(3, -2);
        BlockPos block = new BlockPos(50, 64, -20);
        TerritoryGroup territory = SimpleTerritory.of("t1", Level.OVERWORLD, Set.of(chunk),
                Component.literal("Test"), 0x55CC66);
        List<TerritoryGroup> hits = new ArrayList<>(List.of(territory));
        WorldMapContextMenuEvent event = new WorldMapContextMenuEvent(Level.OVERWORLD, block, chunk, hits);
        hits.clear();

        AtomicInteger counter = new AtomicInteger();
        event.addAction(Component.literal("first"), () -> counter.set(1));
        event.addAction(Component.literal("second"), () -> counter.set(2));

        Assertions.assertEquals(Level.OVERWORLD, event.dimension());
        Assertions.assertEquals(block, event.blockPos());
        Assertions.assertEquals(chunk, event.chunkPos());
        Assertions.assertEquals(1, event.hitTerritories().size());
        Assertions.assertEquals(2, event.actions().size());
        Assertions.assertEquals("first", event.actions().get(0).label().getString());
        Assertions.assertEquals("second", event.actions().get(1).label().getString());
        event.actions().get(1).callback().run();
        Assertions.assertEquals(2, counter.get());
        Assertions.assertThrows(UnsupportedOperationException.class,
                () -> event.hitTerritories().add(territory));
        Assertions.assertThrows(UnsupportedOperationException.class,
                () -> event.actions().add(new WorldMapContextMenuEvent.Action(Component.literal("x"), () -> {})));
    }

    @Test
    void minimapInfoLinesEventPreservesOrderAndImmutability() {
        ChunkPos chunk = new ChunkPos(-1, 4);
        BlockPos block = new BlockPos(-8, 70, 68);
        MinimapInfoLinesEvent event = new MinimapInfoLinesEvent(Level.OVERWORLD, block, chunk, 128);
        event.addLine(Component.literal("line1"));
        event.addLines(List.of(Component.literal("line2"), Component.literal("line3")));

        Assertions.assertEquals(Level.OVERWORLD, event.dimension());
        Assertions.assertEquals(block, event.blockPos());
        Assertions.assertEquals(chunk, event.chunkPos());
        Assertions.assertEquals(128, event.maxWidth());
        Assertions.assertEquals(List.of("line1", "line2", "line3"),
                event.lines().stream().map(Component::getString).toList());
        Assertions.assertThrows(UnsupportedOperationException.class,
                () -> event.lines().add(Component.literal("line4")));
    }
}
