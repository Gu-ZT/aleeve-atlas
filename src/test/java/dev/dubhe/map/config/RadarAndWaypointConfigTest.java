package dev.dubhe.map.config;

import dev.dubhe.map.client.radar.RadarCategory;
import dev.dubhe.map.client.radar.RadarStyle;
import dev.dubhe.map.client.waypoint.WaypointWorldOverlay;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class RadarAndWaypointConfigTest {
    @Test
    void radarCategoryOverridesInheritGeneralSettingsByDefault() {
        AtlasClientConfig.Radar radar = new AtlasClientConfig.Radar();
        radar.displayMode = RadarDisplayMode.ICON;
        radar.nameDisplay = RadarNameDisplay.ALWAYS;
        radar.dotShape = RadarDotShape.DIAMOND;
        radar.dotSize = 8;

        for (RadarCategory category : RadarCategory.values()) {
            RadarStyle.ResolvedCategory resolved = RadarStyle.resolve(radar, category);
            assertEquals(RadarDisplayMode.ICON, resolved.displayMode());
            assertEquals(RadarNameDisplay.ALWAYS, resolved.nameDisplay());
            assertEquals(RadarDotShape.DIAMOND, resolved.dotShape());
            assertEquals(8, resolved.dotSize());
        }
    }

    @Test
    void radarCategoryOverridesApplyIndependentlyPerEntityType() {
        AtlasClientConfig.Radar radar = new AtlasClientConfig.Radar();
        radar.displayMode = RadarDisplayMode.OFF;
        radar.nameDisplay = RadarNameDisplay.OFF;
        radar.dotShape = RadarDotShape.CIRCLE;
        radar.dotSize = 5;
        assertFalse(RadarStyle.anyCategoryActive(radar));

        radar.categories.players.displayMode = RadarDisplayModeOverride.ICON;
        radar.categories.players.nameDisplay = RadarNameDisplayOverride.ALWAYS;
        radar.categories.players.dotShape = RadarDotShapeOverride.DIAMOND;
        radar.categories.players.dotSize = 10;

        radar.categories.hostiles.displayMode = RadarDisplayModeOverride.DOT;
        radar.categories.hostiles.dotSize = 3;

        radar.categories.friendly.nameDisplay = RadarNameDisplayOverride.HOLD_PLAYER_LIST;
        radar.categories.items.dotShape = RadarDotShapeOverride.DIAMOND;

        assertTrue(RadarStyle.anyCategoryActive(radar));

        RadarStyle.ResolvedCategory players = RadarStyle.resolve(radar, RadarCategory.PLAYER);
        assertEquals(RadarDisplayMode.ICON, players.displayMode());
        assertEquals(RadarNameDisplay.ALWAYS, players.nameDisplay());
        assertEquals(RadarDotShape.DIAMOND, players.dotShape());
        assertEquals(10, players.dotSize());

        RadarStyle.ResolvedCategory hostiles = RadarStyle.resolve(radar, RadarCategory.HOSTILE);
        assertEquals(RadarDisplayMode.DOT, hostiles.displayMode());
        assertEquals(RadarNameDisplay.OFF, hostiles.nameDisplay());
        assertEquals(RadarDotShape.CIRCLE, hostiles.dotShape());
        assertEquals(3, hostiles.dotSize());

        RadarStyle.ResolvedCategory friendly = RadarStyle.resolve(radar, RadarCategory.FRIENDLY);
        assertEquals(RadarDisplayMode.OFF, friendly.displayMode());
        assertEquals(RadarNameDisplay.HOLD_PLAYER_LIST, friendly.nameDisplay());
        assertEquals(5, friendly.dotSize());

        RadarStyle.ResolvedCategory items = RadarStyle.resolve(radar, RadarCategory.ITEM);
        assertEquals(RadarDotShape.DIAMOND, items.dotShape());
        assertEquals(5, items.dotSize());
    }

    @Test
    void waypointRenderingConfigFiltersDistanceAndLabelModes() {
        AtlasClientConfig.Waypoint.Rendering rendering = new AtlasClientConfig.Waypoint.Rendering();
        assertTrue(WaypointWorldOverlay.withinRenderDistance(0.5, rendering));
        assertTrue(WaypointWorldOverlay.withinRenderDistance(5000.0, rendering));

        rendering.minRenderDistance = 10;
        rendering.maxRenderDistance = 200;
        assertFalse(WaypointWorldOverlay.withinRenderDistance(9.9, rendering));
        assertTrue(WaypointWorldOverlay.withinRenderDistance(10.0, rendering));
        assertTrue(WaypointWorldOverlay.withinRenderDistance(200.0, rendering));
        assertFalse(WaypointWorldOverlay.withinRenderDistance(200.1, rendering));

        assertTrue(WaypointLabelDisplay.ALWAYS.visible(false));
        assertTrue(WaypointLabelDisplay.ALWAYS.visible(true));
        assertFalse(WaypointLabelDisplay.LOOKING_AT.visible(false));
        assertTrue(WaypointLabelDisplay.LOOKING_AT.visible(true));
        assertFalse(WaypointLabelDisplay.OFF.visible(true));

        rendering.scale = 5.0;
        assertEquals(2.0F, WaypointWorldOverlay.markerScale(rendering), 1.0E-6F);
        rendering.opacity = 0.0;
        assertEquals(0.1F, WaypointWorldOverlay.markerOpacity(rendering), 1.0E-6F);
    }
}
