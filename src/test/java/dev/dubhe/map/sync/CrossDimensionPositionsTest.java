package dev.dubhe.map.sync;

import dev.dubhe.map.network.PlayerPositionPayload;
import dev.dubhe.map.network.TeamSightingsPayload;
import org.junit.jupiter.api.Assertions;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Set;
import java.util.UUID;

class CrossDimensionPositionsTest {
    private static final String OVERWORLD = "minecraft:overworld";
    private static final String NETHER = "minecraft:the_nether";
    private static final String END = "minecraft:the_end";

    @Test
    void positionStoreTracksMultipleDimensionsAndGuardsStaleRemoval() {
        var store = new ClientPlayerPositions.PositionStore();
        UUID alice = UUID.randomUUID();
        UUID bob = UUID.randomUUID();

        store.apply(new PlayerPositionPayload(alice, "Alice", OVERWORLD, 10, 64, 20, false));
        store.apply(new PlayerPositionPayload(bob, "Bob", NETHER, -5, 70, 15, false));

        Assertions.assertEquals(Set.of(OVERWORLD, NETHER), store.dimensions());
        Assertions.assertEquals(1, store.inDimension(OVERWORLD).size());
        Assertions.assertEquals(1, store.inDimension(NETHER).size());

        // Move Alice to The End and ensure a stale removal for Overworld does not remove her.
        store.apply(new PlayerPositionPayload(alice, "Alice", END, 100, 50, 0, false));
        Assertions.assertFalse(store.apply(new PlayerPositionPayload(alice, "Alice", OVERWORLD, 0, 0, 0, true)));
        Assertions.assertEquals(1, store.inDimension(END).size());
        Assertions.assertTrue(store.inDimension(OVERWORLD).isEmpty());

        // Matching dimension removal succeeds.
        Assertions.assertTrue(store.apply(new PlayerPositionPayload(alice, "Alice", END, 0, 0, 0, true)));
        Assertions.assertTrue(store.inDimension(END).isEmpty());
        Assertions.assertEquals(1, store.inDimension(NETHER).size());
    }

    @Test
    void teamSightingsCacheFiltersByDimensionExpiryAndTeam() {
        var cache = new TeamSightingsCache();
        UUID overworldObserver = UUID.randomUUID();
        UUID netherObserver = UUID.randomUUID();
        UUID overworldTarget = UUID.randomUUID();
        UUID netherTarget = UUID.randomUUID();

        cache.updateAll(new TeamSightingsPayload(overworldObserver, List.of(
                new PlayerPositionPayload(overworldTarget, "OW", OVERWORLD, 100, 64, 100, false))), 1000L);
        cache.updateAll(new TeamSightingsPayload(netherObserver, List.of(
                new PlayerPositionPayload(netherTarget, "Nether", NETHER, 12, 70, 12, false))), 1000L);

        Assertions.assertTrue(cache.visibleIn(overworldTarget, OVERWORLD, id -> true, 1500L));
        Assertions.assertFalse(cache.visibleIn(overworldTarget, NETHER, id -> true, 1500L));
        Assertions.assertTrue(cache.visibleIn(netherTarget, NETHER, id -> true, 1500L));
        Assertions.assertFalse(cache.visibleIn(netherTarget, OVERWORLD, id -> true, 1500L));

        Assertions.assertFalse(cache.visibleIn(overworldTarget, OVERWORLD, id -> false, 1500L));
        cache.updateAll(new TeamSightingsPayload(netherObserver, List.of(
                new PlayerPositionPayload(netherTarget, "Nether", NETHER, 12, 70, 12, false))), 1000L);
        Assertions.assertTrue(cache.visibleIn(netherTarget, NETHER, id -> true, 1500L));
        Assertions.assertFalse(cache.visibleIn(netherTarget, NETHER, id -> true, 4000L));
    }
}
