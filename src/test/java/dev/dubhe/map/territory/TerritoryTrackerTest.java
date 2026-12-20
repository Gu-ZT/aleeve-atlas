package dev.dubhe.map.territory;

import dev.dubhe.map.api.territory.BorderStyle;
import dev.dubhe.map.api.territory.TerritoryGroup;
import net.minecraft.network.chat.Component;
import net.minecraft.resources.ResourceKey;
import net.minecraft.world.level.ChunkPos;
import net.minecraft.world.level.Level;
import org.junit.jupiter.api.Assertions;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Set;

/// 领地进出跟踪测试。
class TerritoryTrackerTest {
    private static final ResourceKey<Level> OVERWORLD = Level.OVERWORLD;

    @Test
    void enteringTerritoryReportsHighestZOrder() {
        TerritoryRegistry registry = new TerritoryRegistry();
        Set<ChunkPos> shared = Set.of(new ChunkPos(0, 0));
        registry.upsertTerritory(withZOrder("low", shared, 1));
        registry.upsertTerritory(withZOrder("high", shared, 9));

        TerritoryGroup resolved = TerritoryTracker.resolveAt(registry, OVERWORLD, 0, 0);
        Assertions.assertEquals("high", resolved.territoryId(), "重叠时仅播报最高 zOrder");
    }

    @Test
    void stateTransitionsProduceEnterThenLeave() {
        TerritoryRegistry registry = new TerritoryRegistry();
        registry.upsertTerritory(withZOrder("t", Set.of(new ChunkPos(0, 0)), 0));
        TerritoryTracker tracker = new TerritoryTracker();

        // 首次进入。
        TerritoryTracker.Change enter = tracker.update(registry, OVERWORLD, 0, 0);
        Assertions.assertTrue(enter != null && enter.entered());
        Assertions.assertEquals("t", enter.territory().territoryId());
        Assertions.assertEquals("t", tracker.currentTerritoryId());

        // 原地不动：无变更。
        Assertions.assertNull(tracker.update(registry, OVERWORLD, 0, 0));

        // 走出领地：产生离开事件并清空状态。
        TerritoryTracker.Change leave = tracker.update(registry, OVERWORLD, 50, 50);
        Assertions.assertTrue(leave != null);
        Assertions.assertFalse(leave.entered());
        Assertions.assertEquals("t", leave.previous().territoryId());
        Assertions.assertNull(tracker.currentTerritoryId());
    }

    @Test
    void movingBetweenTerritoriesReportsEnterOnly() {
        TerritoryRegistry registry = new TerritoryRegistry();
        registry.upsertTerritory(withZOrder("a", Set.of(new ChunkPos(0, 0)), 0));
        registry.upsertTerritory(withZOrder("b", Set.of(new ChunkPos(1, 0)), 0));
        TerritoryTracker tracker = new TerritoryTracker();

        tracker.update(registry, OVERWORLD, 0, 0);
        TerritoryTracker.Change change = tracker.update(registry, OVERWORLD, 1, 0);
        Assertions.assertTrue(change != null && change.entered());
        Assertions.assertEquals("b", change.territory().territoryId());
    }

    @Test
    void resetClearsState() {
        TerritoryRegistry registry = new TerritoryRegistry();
        registry.upsertTerritory(withZOrder("t", Set.of(new ChunkPos(0, 0)), 0));
        TerritoryTracker tracker = new TerritoryTracker();

        tracker.update(registry, OVERWORLD, 0, 0);
        tracker.reset();
        Assertions.assertNull(tracker.currentTerritoryId());
        // 重置后再次进入应重新触发进入事件（跨维度场景）。
        TerritoryTracker.Change again = tracker.update(registry, OVERWORLD, 0, 0);
        Assertions.assertTrue(again != null && again.entered());
    }

    @Test
    void emptyRegistryNeverReports() {
        TerritoryRegistry registry = new TerritoryRegistry();
        TerritoryTracker tracker = new TerritoryTracker();
        Assertions.assertNull(tracker.update(registry, OVERWORLD, 0, 0));
        Assertions.assertNull(TerritoryTracker.resolveAt(registry, OVERWORLD, 0, 0));
    }

    @Test
    void nonNotifyingOverlayDoesNotReportOrShadowTerritory() {
        TerritoryRegistry registry = new TerritoryRegistry();
        Set<ChunkPos> shared = Set.of(new ChunkPos(0, 0));
        registry.upsertTerritory(new SilentTerritory("overlay", OVERWORLD, shared, 10));
        TerritoryTracker tracker = new TerritoryTracker();
        Assertions.assertNull(TerritoryTracker.resolveAt(registry, OVERWORLD, 0, 0));
        Assertions.assertNull(tracker.update(registry, OVERWORLD, 0, 0));

        registry.upsertTerritory(withZOrder("claim", shared, 1));
        TerritoryGroup resolved = TerritoryTracker.resolveAt(registry, OVERWORLD, 0, 0);
        Assertions.assertEquals("claim", resolved.territoryId());
        TerritoryTracker.Change enter = tracker.update(registry, OVERWORLD, 0, 0);
        Assertions.assertTrue(enter != null && enter.entered());
        Assertions.assertEquals("claim", enter.territory().territoryId());
    }

    private static TerritoryGroup withZOrder(String id, Set<ChunkPos> chunks, int order) {
        return new SimpleTerritory(id, OVERWORLD, chunks, Component.literal(id), 0x33AAFF,
                0.25F, BorderStyle.ofTheme(0x33AAFF),
                List.of(), order);
    }

    private record SilentTerritory(String territoryId, ResourceKey<Level> dimension, Set<ChunkPos> chunks,
            int zOrder) implements TerritoryGroup {
        @Override
        public Component displayName() {
            return Component.literal(this.territoryId);
        }

        @Override
        public int themeColorRgb() {
            return 0x55CC66;
        }

        @Override
        public float fillOpacity() {
            return 0.3f;
        }

        @Override
        public BorderStyle borderStyle() {
            return BorderStyle.DEFAULT;
        }

        @Override
        public List<Component> tooltip() {
            return List.of();
        }

        @Override
        public boolean notifyBoundaryCrossing() {
            return false;
        }
    }
}
