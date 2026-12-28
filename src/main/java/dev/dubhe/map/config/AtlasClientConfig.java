package dev.dubhe.map.config;

import com.google.gson.annotations.SerializedName;
import dev.anvilcraft.lib.v2.config.BoundedDiscrete;
import dev.anvilcraft.lib.v2.config.CollapsibleObject;
import dev.anvilcraft.lib.v2.config.Comment;
import dev.anvilcraft.lib.v2.config.Config;
import dev.anvilcraft.lib.v2.config.ConfigScreenStyle;
import dev.anvilcraft.lib.v2.config.Slider;
import net.neoforged.fml.config.ModConfig;

/// 客户端配置（`aleeve_atlas-client.toml`）。
///
/// 本类只在物理客户端加载：实例由 {@link AtlasClientConfigs#CONFIG} 持有，
/// 专用服务端不会解析本类。
@Config(name = "aleeve_atlas", type = ModConfig.Type.CLIENT, screenStyle = ConfigScreenStyle.SIDEBAR)
public class AtlasClientConfig {
    @Comment("Show proximity notifications for favorite structures and followed structure types.")
    public boolean structureNotifications = true;

    @CollapsibleObject
    @Comment("Shared map settings for both the minimap and world map.")
    public MapSettings map = new MapSettings();

    public static class MapSettings {
        @Comment("Keep the minimap and world map in 2.5D above and below ground. Caves show a cutaway of the selected layer. The minimap stays north-up.")
        public boolean enable25D = true;

        @Comment("Smooth softens slopes. Sharp preserves block edges. Cinematic adds soft shadows, indirect light, translucent foliage and water reflections to Smooth on both 2.5D maps. Uses more CPU and memory.")
        public IsoMapStyle isoMapStyle = IsoMapStyle.CINEMATIC;

        @SerializedName("2D Map Style")
        @Comment("Terrain uses block textures, terrain shadows and water depth on both 2D maps. Changing the style recolors explored areas. 2.5D has its own style.")
        public MapColorScheme colorScheme = MapColorScheme.TERRAIN;

        @Comment("Player indicator style on the minimap and world map. Changes apply immediately.")
        public PlayerIndicatorType playerIndicator = PlayerIndicatorType.ANTIALIASED_DROPLET;

        @Comment("Animate zoom changes on the minimap and world map. Disable to apply zoom immediately.")
        public boolean smoothZoom = true;

        @Comment("Show chunk boundaries on the minimap and world map.")
        public boolean showChunkGrid = false;

        @Comment("Highlight slime chunks on the minimap and world map.")
        public boolean showSlimeChunks = false;
    }

    @CollapsibleObject
    @Comment("Minimap settings.")
    public Minimap minimap = new Minimap();

    @CollapsibleObject
    @Comment("World map settings.")
    public WorldMap worldMap = new WorldMap();

    @CollapsibleObject
    @Comment("Shared cave mapping settings for the minimap and world map.")
    public Caves caves = new Caves();

    public static class Caves {
        @Comment("Cave mapping mode in ordinary dimensions: OFF, LAYERED, or FULL.")
        public CaveMapMode mode = CaveMapMode.LAYERED;

        @Comment("Cave mapping mode in ceiling dimensions such as the Nether: OFF, LAYERED, or FULL.")
        public CaveMapMode ceilingDimensionMode = CaveMapMode.FULL;

        @Comment("Maximum depth below the selected top Y in layered cave mode (1 ~ 64 blocks).")
        public int depth = 30;

        @Comment("Darken deeper floors in layered cave maps to make height differences legible.")
        public boolean depthShading = true;

        @Comment("Use a separate minimap zoom while the displayed map is a cave layer.")
        public boolean useSeparateZoom = false;

        @Comment("Minimap world view zoom in caves (1.0 ~ 4.0), when separate cave zoom is enabled.")
        @BoundedDiscrete(min = 1.0, max = 4.0)
        @Slider(step = 0.05)
        public double zoom = 2.0;
    }

    @CollapsibleObject
    @Comment("Entity radar settings.")
    public Radar radar = new Radar();

    @CollapsibleObject
    @Comment("Waypoint settings.")
    public Waypoint waypoint = new Waypoint();

    @CollapsibleObject
    @Comment("Territory overlay settings.")
    public Territory territory = new Territory();

    @CollapsibleObject
    @Comment("Map ping settings.")
    public Ping ping = new Ping();

    public static class WorldMap {
        @Comment("Pause singleplayer while the world map is open. Multiplayer and open-to-LAN worlds keep running.")
        public boolean pauseGame = false;

        @Comment("Show a quick-access World Map button in the top-left corner of the player inventory.")
        public boolean showInventoryButton = true;

        @Comment("Corner used by the world map compass.")
        public CompassPosition compassPosition = CompassPosition.BOTTOM_RIGHT;

        @Comment("World map compass size in GUI-scaled pixels (32 ~ 192).")
        public double compassSize = 48.0;
    }

    public static class Minimap {
        @Comment("Whether the minimap HUD is enabled.")
        public boolean enabled = true;

        @Comment("Minimap outline shape.")
        public MinimapShape shape = MinimapShape.CIRCLE;

        @Comment("Use a solid border, the vanilla advancements frame, or a fading map edge.")
        public MinimapBorderStyle borderStyle = MinimapBorderStyle.VANILLA;

        @Comment("Hex color for solid borders: #RGB, #RGBA, #RRGGBB or #RRGGBBAA. Alpha comes last.")
        public String solidBorderColor = "#0f0f0f";

        @Comment("Border or fade width in GUI pixels (0 ~ 32). Set to 0 to hide the border.")
        @BoundedDiscrete(min = 0, max = MinimapBorderStyle.MAX_WIDTH)
        public double borderWidth = MinimapBorderStyle.DEFAULT_WIDTH;

        @Comment("Minimap screen size multiplier (0.5 ~ 4.0).")
        @BoundedDiscrete(min = 0.5, max = 4.0)
        @Slider(step = 0.05)
        public double scale = 1.0;

        @Comment("Minimap world view zoom (1.0 ~ 4.0). Higher values show a smaller area.")
        @BoundedDiscrete(min = 1.0, max = 4.0)
        @Slider(step = 0.05)
        public double zoom = 1.5;

        @Comment("Minimap screen corner.")
        public MinimapPosition position = MinimapPosition.TOP_RIGHT;

        @Comment("Custom X offset in GUI-scaled pixels, used when position is CUSTOM.")
        public int offsetX = 0;

        @Comment("Custom Y offset in GUI-scaled pixels, used when position is CUSTOM.")
        public int offsetY = 0;

        @Comment("Keep north fixed up instead of rotating with the camera.")
        public boolean lockNorth = true;

        @Comment("Show coordinates below the minimap.")
        public boolean showCoords = true;

        @Comment("Show the current biome name below the minimap.")
        public boolean showBiome = true;

        @Comment("Show the current light level below the minimap.")
        public boolean showLight = false;

        @Comment("Show the current in-game time below the minimap.")
        public boolean showTime = false;

        @Comment("Adjust minimap brightness with local light level.")
        public boolean lightBrightness = false;
    }

    public static class Radar {
        @Comment("Entity radar display mode.")
        public RadarDisplayMode displayMode = RadarDisplayMode.HYBRID;

        @Comment("Use static 3D models or spawn eggs for mobs. Other entities use models and players use heads.")
        public RadarIconStyle iconStyle = RadarIconStyle.MODEL;

        @Comment("Show entity names: OFF, ALWAYS, or while holding the player-list key (Tab by default).")
        public RadarNameDisplay nameDisplay = RadarNameDisplay.OFF;

        @Comment("Entity name text scale on the minimap and world map (0.5 ~ 2.0).")
        @BoundedDiscrete(min = 0.5, max = 2.0)
        @Slider(step = 0.05)
        public double nameScale = 1.0;

        @Comment("Shape of radar dots. Entity icons and player heads keep their appearance.")
        public RadarDotShape dotShape = RadarDotShape.CIRCLE;

        @Comment("Radar dot diameter in GUI-scaled pixels (2 ~ 12).")
        @BoundedDiscrete(min = 2, max = 12)
        public int dotSize = 5;

        @Comment("Fade-out grace period in seconds for occluded markers (0.5 ~ 1.5).")
        public double fadeOutSeconds = 1.0;

        @CollapsibleObject
        @Comment("Per-category radar settings.")
        public Categories categories = new Categories();

        public static class Categories {
            @Comment("Show players on the radar.")
            public boolean showPlayers = true;

            @Comment("Team player dot color as a hex string.")
            public String teamPlayerColor = "#55FF55";

            @Comment("Non-team player dot color as a hex string.")
            public String otherPlayerColor = "#FFFFFF";

            @Comment("Show hostile mobs on the radar.")
            public boolean showHostiles = true;

            @Comment("Hostile mob dot color as a hex string.")
            public String hostileColor = "#FF5555";

            @Comment("Show friendly mobs on the radar.")
            public boolean showFriendly = true;

            @Comment("Friendly mob dot color as a hex string.")
            public String friendlyColor = "#7CFC00";

            @Comment("Show tiny ambient mobs such as bats on the radar.")
            public boolean showAmbient = false;

            @Comment("Ambient mob dot color as a hex string.")
            public String ambientColor = "#B0B0B0";

            @Comment("Show dropped items on the radar.")
            public boolean showItems = true;

            @Comment("Dropped item dot color as a hex string.")
            public String itemColor = "#FF55FF";

            @Comment("Show armor stands, boats, item frames and other entities as smaller dots or 3D models.")
            public boolean showMisc = true;

            @Comment("Miscellaneous entity dot color as a hex string.")
            public String miscColor = "#9B59B6";

            @CollapsibleObject
            @Comment("Per-category display overrides for players.")
            public CategoryOverride players = new CategoryOverride();

            @CollapsibleObject
            @Comment("Per-category display overrides for hostile mobs.")
            public CategoryOverride hostiles = new CategoryOverride();

            @CollapsibleObject
            @Comment("Per-category display overrides for friendly mobs.")
            public CategoryOverride friendly = new CategoryOverride();

            @CollapsibleObject
            @Comment("Per-category display overrides for dropped items.")
            public CategoryOverride items = new CategoryOverride();
        }

        public static class CategoryOverride {
            @Comment("Display mode override for this entity category. INHERIT uses the general radar display mode.")
            public RadarDisplayModeOverride displayMode = RadarDisplayModeOverride.INHERIT;

            @Comment("Entity name display override for this category. INHERIT uses the general radar name display.")
            public RadarNameDisplayOverride nameDisplay = RadarNameDisplayOverride.INHERIT;

            @Comment("Radar dot shape override for this category. INHERIT uses the general radar dot shape.")
            public RadarDotShapeOverride dotShape = RadarDotShapeOverride.INHERIT;

            @Comment("Radar dot diameter override in GUI-scaled pixels (0 = inherit general setting, 2 ~ 12 = custom size).")
            @BoundedDiscrete(min = 0, max = 12)
            public int dotSize = 0;
        }
    }

    public static class Waypoint {
        @Comment("Send policy for newly created waypoints.")
        public WaypointSendPolicy sendPolicy = WaypointSendPolicy.MANUAL_SYNC;

        @Comment("Receive policy for waypoints shared by teammates.")
        public WaypointReceivePolicy receivePolicy = WaypointReceivePolicy.MANUAL_ACCEPT;

        @Comment("Automatically record a death waypoint when you die.")
        public boolean enableDeathPoints = true;

        @Comment("Create newly recorded death waypoints in a hidden (disabled) state.")
        public boolean deathPointsHiddenByDefault = false;

        @Comment("Keep previous death waypoints when dying again. Disable to keep only the latest death point.")
        public boolean keepHistoricalDeathPoints = true;

        @Comment("Automatically remove your own death waypoints when you come close to them.")
        public boolean autoRemoveDeathPoints = false;

        @Comment("Distance in blocks within which approaching a death waypoint removes it (1 ~ 64).")
        @BoundedDiscrete(min = 1, max = 64)
        public int autoRemoveDeathPointDistance = 8;

        @CollapsibleObject
        @Comment("Waypoint rendering settings for the 3D world overlay and maps.")
        public Rendering rendering = new Rendering();

        public static class Rendering {
            @Comment("Render waypoints in the 3D world overlay.")
            public boolean showInWorld = true;

            @Comment("Render waypoint icons in the 3D world and on maps.")
            public boolean showIcon = true;

            @Comment("Waypoint label display mode: ALWAYS, LOOKING_AT (only when aimed at or hovered), or OFF.")
            public WaypointLabelDisplay labelDisplay = WaypointLabelDisplay.ALWAYS;

            @Comment("Show distance text when looking at a waypoint in the 3D world.")
            public boolean showDistance = true;

            @Comment("Hide in-world waypoints farther than this distance in blocks (0 = no global maximum).")
            @BoundedDiscrete(min = 0, max = 10000)
            public int maxRenderDistance = 0;

            @Comment("Hide in-world waypoints closer than this distance in blocks (0 = never hide when close).")
            @BoundedDiscrete(min = 0, max = 64)
            public int minRenderDistance = 0;

            @Comment("Waypoint icon and label scale multiplier (0.5 ~ 2.0).")
            @BoundedDiscrete(min = 0.5, max = 2.0)
            @Slider(step = 0.05)
            public double scale = 1.0;

            @Comment("In-world waypoint opacity (0.1 ~ 1.0).")
            @BoundedDiscrete(min = 0.1, max = 1.0)
            @Slider(step = 0.05)
            public double opacity = 0.75;
        }
    }

    public static class Territory {
        @Comment("Render territory overlays on the minimap.")
        @SerializedName("Show on Minimap")
        public boolean showOnMinimap = true;

        @Comment("Render territory names on the minimap.")
        @SerializedName("Show Label on Minimap")
        public boolean showLabelOnMinimap = false;

        @Comment("Centroid attraction weight used by the weighted anchor algorithm (0.3 ~ 0.5).")
        public double anchorWeight = 0.4;
    }

    public static class Ping {
        @Comment("Ping Wheel channel reuse strategy.")
        public PingChannelMode channelMode = PingChannelMode.AUTO;
    }
}
