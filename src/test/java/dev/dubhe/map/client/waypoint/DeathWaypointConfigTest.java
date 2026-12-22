package dev.dubhe.map.client.waypoint;

import dev.dubhe.map.config.AtlasClientConfig;
import dev.dubhe.map.config.MapColorScheme;
import dev.dubhe.map.config.PlayerIndicatorType;
import dev.dubhe.map.waypoint.Waypoint;
import dev.dubhe.map.waypoint.WaypointStore;
import net.minecraft.core.BlockPos;
import net.minecraft.world.level.Level;
import org.junit.jupiter.api.Assertions;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Path;

class DeathWaypointConfigTest {
    @TempDir
    Path tempDir;

    @Test
    void defaultConfigValuesMatchExpectations() {
        AtlasClientConfig config = new AtlasClientConfig();
        Assertions.assertEquals(MapColorScheme.VANILLA, config.map.colorScheme);
        Assertions.assertEquals(PlayerIndicatorType.ANTIALIASED_DROPLET, config.map.playerIndicator);
        Assertions.assertTrue(config.map.smoothZoom);
        Assertions.assertFalse(config.map.showChunkGrid);
        Assertions.assertFalse(config.map.showSlimeChunks);

        Assertions.assertTrue(config.waypoint.enableDeathPoints);
        Assertions.assertFalse(config.waypoint.deathPointsHiddenByDefault);
        Assertions.assertTrue(config.waypoint.keepHistoricalDeathPoints);
    }

    @Test
    void createDeathPointRespectsEnableAndHiddenFlags() {
        AtlasClientConfig.Waypoint config = new AtlasClientConfig.Waypoint();
        BlockPos pos = new BlockPos(12, 64, -34);

        config.enableDeathPoints = false;
        Assertions.assertNull(ClientWaypoints.createDeathPoint(pos, Level.OVERWORLD, config));

        config.enableDeathPoints = true;
        config.deathPointsHiddenByDefault = false;
        Waypoint visible = ClientWaypoints.createDeathPoint(pos, Level.OVERWORLD, config);
        Assertions.assertNotNull(visible);
        Assertions.assertTrue(visible.deathPoint());
        Assertions.assertEquals(Waypoint.DEATH_ICON, visible.icon());
        Assertions.assertTrue(visible.enabled());
        Assertions.assertEquals(pos, visible.pos());
        Assertions.assertEquals(Level.OVERWORLD, visible.dimension());

        config.deathPointsHiddenByDefault = true;
        Waypoint hidden = ClientWaypoints.createDeathPoint(pos, Level.NETHER, config);
        Assertions.assertNotNull(hidden);
        Assertions.assertTrue(hidden.deathPoint());
        Assertions.assertEquals(Waypoint.DEATH_ICON, hidden.icon());
        Assertions.assertFalse(hidden.enabled());
        Assertions.assertEquals(Level.NETHER, hidden.dimension());
    }

    @Test
    void keepHistoricalDeathPointsControlsPruningBeforeInsert() {
        WaypointStore keepStore = WaypointStore.open(this.tempDir, "keep_history", Level.OVERWORLD);
        Waypoint first = Waypoint.deathPoint(new BlockPos(1, 64, 1), Level.OVERWORLD, true);
        Waypoint second = Waypoint.deathPoint(new BlockPos(2, 64, 2), Level.OVERWORLD, true);
        keepStore.upsert(first);
        keepStore.upsert(second);
        Assertions.assertEquals(2, keepStore.all().size());

        WaypointStore latestOnly = WaypointStore.open(this.tempDir, "latest_only", Level.OVERWORLD);
        latestOnly.upsert(first);
        latestOnly.upsert(Waypoint.create("home", new BlockPos(10, 64, 10), Level.OVERWORLD, 0xFF00FF00));
        latestOnly.pruneDeathPoints();
        latestOnly.upsert(second);
        Assertions.assertEquals(2, latestOnly.all().size());
        Assertions.assertTrue(latestOnly.all().stream().anyMatch(w -> w.id().equals(second.id())));
        Assertions.assertFalse(latestOnly.all().stream().anyMatch(w -> w.id().equals(first.id())));
        Assertions.assertTrue(latestOnly.all().stream().anyMatch(w -> w.name().equals("home")));
    }
}
