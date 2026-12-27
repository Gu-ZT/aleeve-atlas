package dev.dubhe.map.client.map;

import com.mojang.blaze3d.platform.InputConstants;
import org.lwjgl.sdl.SDLMouse;
import dev.dubhe.map.AleeveAtlas;
import dev.dubhe.map.AtlasSession;
import dev.dubhe.map.api.map.WorldMapChunkClaimProvider;
import dev.dubhe.map.api.map.WorldMapClaimModeApi;
import dev.dubhe.map.api.map.WorldMapContextMenuEvent;
import dev.dubhe.map.api.ping.MapPingInput;
import dev.dubhe.map.api.ping.MinimapPingAPI;
import dev.dubhe.map.cartography.Cartography;
import dev.dubhe.map.cartography.MapSnapshot;
import dev.dubhe.map.client.cartography.ClientCartography;
import dev.dubhe.map.client.cartography.CartographyConfirmScreen;
import dev.dubhe.map.client.structure.ClientStructures;
import dev.dubhe.map.client.structure.ClientStructureSearch;
import dev.dubhe.map.client.structure.StructurePanel;
import dev.dubhe.map.client.structure.StructureRenderer;
import dev.dubhe.map.client.territory.TerritoryRenderer;
import dev.dubhe.map.structure.StructureRecord;
import net.minecraft.world.item.Items;
import dev.dubhe.map.api.territory.AtlasTerritory;
import dev.dubhe.map.api.territory.TerritoryGroup;
import dev.dubhe.map.client.AtlasKeyMappings;
import dev.dubhe.map.client.radar.RadarRenderer;
import dev.dubhe.map.client.waypoint.ClientWaypoints;
import dev.dubhe.map.client.waypoint.WaypointActions;
import dev.dubhe.map.client.waypoint.WaypointEditScreen;
import dev.dubhe.map.client.waypoint.WaypointListScreen;
import dev.dubhe.map.client.waypoint.WaypointRenderer;
import dev.dubhe.map.config.AtlasClientConfigs;
import dev.dubhe.map.config.WaypointSendPolicy;
import dev.dubhe.map.client.iso.IsoOverview;
import dev.dubhe.map.iso.IsoDimensionCache;
import dev.dubhe.map.map.MapSlice;
import dev.dubhe.map.map.ChunkMapData;
import dev.dubhe.map.map.MapDimensionCache;
import dev.dubhe.map.ping.ClientPings;
import dev.dubhe.map.ping.MapPingData;
import dev.dubhe.map.ping.PingRenderer;
import dev.dubhe.map.sync.ClientMapSync;
import dev.dubhe.map.sync.ClientPlayerPositions;
import dev.dubhe.map.territory.TerritoryRegistry;
import dev.dubhe.map.territory.TerritoryRuns;
import dev.dubhe.map.waypoint.Waypoint;
import net.minecraft.ChatFormatting;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.GuiGraphicsExtractor;
import net.minecraft.client.gui.components.Button;
import net.minecraft.client.gui.components.Tooltip;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.client.input.KeyEvent;
import net.minecraft.client.input.MouseButtonEvent;
import net.minecraft.core.BlockPos;
import net.minecraft.network.chat.Component;
import net.minecraft.resources.Identifier;
import net.minecraft.resources.ResourceKey;
import net.minecraft.world.level.ChunkPos;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.phys.Vec3;
import net.neoforged.fml.ModList;
import net.neoforged.neoforge.client.gui.IConfigScreenFactory;
import net.neoforged.neoforge.common.NeoForge;
import org.jspecify.annotations.Nullable;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

/// 全屏世界地图。
///
/// 支持鼠标拖拽平移与滚轮无级缩放；未探索区块显示为黑色网格背景。
/// 双击创建路径点、中键发起标点、右键打开路径点菜单。
public final class WorldMapScreen extends Screen {
    private static final Logger LOGGER = LoggerFactory.getLogger("aleeve_atlas/worldmap");
    /// 每区块像素数的缩放范围。
    private static final float MIN_PIXELS_PER_CHUNK = 0.05F;
    private static final float MAX_PIXELS_PER_CHUNK = 12.0F;
    private static final int BACKGROUND_COLOR = 0xF0101010;
    /// 低于该区块像素尺寸时隐藏领地名称标签。
    private static final float MIN_PIXELS_FOR_LABEL = 3.0F;
    /// 虚线边框的节距（像素）。
    private static final int BORDER_DASH_PERIOD = 4;
    /// 虚线边框实线段长度（像素）。
    private static final int BORDER_DASH_LENGTH = 2;
    private static final int MIDDLE_HOLD_TICKS = 8;
    private static final int CONTEXT_MENU_WIDTH = 160;
    private static final int CONTEXT_MENU_ROW_HEIGHT = 20;
    static final long OPEN_ANIMATION_DURATION_NANOS = 500_000_000L;
    private static final int MAX_CLAIM_DRAG_CHUNKS = 256;
    private static final float MIN_HATCH_CHUNK_SCALE = 4.0F;
    private static final double WORLD_MAP_HATCH_SPACING = 6.0;
    private static final double WORLD_MAP_HATCH_THICKNESS = 1.0;
    private static final float WORLD_MAP_HATCH_ALPHA_FACTOR = 0.65F;

    /// 当前打开的世界地图界面；未打开时为 null。
    private static WorldMapScreen active;

    private final MapCanvas canvas;
    private boolean caveView;
    private MapSlice viewSlice = MapSlice.SURFACE;
    private double referenceY = 64.0;
    private boolean playerListKeyHeld;
    private MapDimensionCache cache;
    private @Nullable IsoDimensionCache isoCache;
    private @Nullable String isoDimensionKey;
    private int lastMinU;
    private int lastMinV;
    private int lastMaxU = -1;
    private int lastMaxV = -1;
    private ResourceKey<Level> viewedDimension;
    private final Map<ResourceKey<Level>, double[]> rememberedCenters = new HashMap<>();
    /// 视野中心（世界方块坐标）。
    private double centerX;
    private double centerZ;
    private float pixelsPerChunk = 4.0F;
    private final WorldMapZoom zoom = new WorldMapZoom(4.0F, MIN_PIXELS_PER_CHUNK, MAX_PIXELS_PER_CHUNK);
    private boolean wasZoomAnimating;
    private boolean openAnimationStarted;
    private long openAnimationStartNanos;
    private float animationScale = 1.0F;
    private boolean dragging;
    private double lastMouseX;
    private double lastMouseY;
    private boolean middleHeld;
    private int middleHoldTicks;
    private double middleWorldX;
    private double middleWorldZ;
    private boolean wheelOpened;
    private Double wheelCursorX;
    private Double wheelCursorY;
    private ContextMenu contextMenu;
    private Button importButton;
    private Button craftButton;
    private ClientCartography.HeldMap craftingHeld;
    private MapSnapshot importedHighlight;
    private long importedHighlightUntil;
    private final StructurePanel structures = new StructurePanel(this::focusStructure,
            () -> Minecraft.getInstance().gui.screen() == this,
            () -> this.viewedDimension);
    private Button structureButton;
    private Button dimensionButton;
    private Button toggle25DButton;
    private WorldMapIconButton claimModeButton;
    private final List<WorldMapIconButton> toolbarButtons = new ArrayList<>();
    private @Nullable Boolean lastClaimTooltipActive;
    private @Nullable Component lastClaimTooltipLabel;
    private boolean claimMode;
    private WorldMapChunkClaimProvider.@Nullable ClaimGesture claimDragGesture;
    private final Set<ChunkPos> claimSelection = new LinkedHashSet<>();
    private @Nullable ChunkPos lastClaimChunk;
    private boolean dimensionMenuOpen;
    private List<ResourceKey<Level>> availableDimensions = List.of();
    private @Nullable StructureRecord hoveredStructure;

    public WorldMapScreen(MapCanvas canvas, MapDimensionCache cache, double centerX,
            double centerZ) {
        this(canvas, cache, centerX, centerZ, false);
    }

    public WorldMapScreen(MapCanvas canvas, MapDimensionCache cache, double centerX,
            double centerZ, boolean initialClaimMode) {
        super(Component.translatable("aleeve_atlas.screen.world_map"));
        this.canvas = canvas;
        this.cache = cache;
        this.centerX = centerX;
        this.centerZ = centerZ;
        this.claimMode = initialClaimMode && WorldMapClaimModeApi.activeProvider() != null;
        Minecraft minecraft = Minecraft.getInstance();
        this.viewedDimension = minecraft != null && minecraft.level != null
                ? minecraft.level.dimension() : Level.OVERWORLD;
        this.playerListKeyHeld = minecraft != null && minecraft.options.keyPlayerList.isDown();
    }

    @Override
    protected void init() {
        this.playerListKeyHeld = this.readPlayerListKeyHeld();
        this.refreshCanvas();
        this.addToolbarButtons();
        this.addCartographyButtons();
        this.updateClaimModeButton();
        this.structures.init(this.width, this.height, this::addRenderableWidget);
        active = this;
        this.verifyScrollIfRequested();
    }

    /// 自检：按环境变量指定的步数连续平移，验证像素搬移路径。
    ///
    /// 仅用于自动化验收，正常游玩不触发。
    private void verifyScrollIfRequested() {
        String raw = System.getenv("ALEEVE_ATLAS_SCROLL_SELFTEST");
        if (raw == null || this.cache == null) {
            return;
        }
        int steps;
        try {
            steps = Integer.parseInt(raw);
        } catch (NumberFormatException e) {
            LOGGER.warn("Invalid ALEEVE_ATLAS_SCROLL_SELFTEST value: {}", raw, e);
            return;
        }
        // 以玩家位置为基准，按小步长连续平移，模拟真实拖拽的位移节奏。
        // 步长 1 区块用于验证阈值缓存是否按预期减少重建次数。
        double startX = this.centerX;
        double startZ = this.centerZ;
        for (int i = 1; i <= steps; i++) {
            this.centerX = startX + i * ChunkMapData.SIZE;
            this.centerZ = startZ + (i % 2 == 0 ? i : -i) * ChunkMapData.SIZE;
            this.refreshCanvas();
        }
        // 平移结束后回到原点，便于截图核对画面是否与平移前一致。
        this.centerX = startX;
        this.centerZ = startZ;
        this.refreshCanvas();
    }

    @Override
    public void added() {
        super.added();
        active = this;
    }

    @Override
    public void removed() {
        this.playerListKeyHeld = false;
        var manager = AtlasClientMap.manager();
        if (manager != null) manager.isoTilesFor(this.viewedDimension).reserveDetail(0);
        if (active == this) {
            active = null;
        }
        super.removed();
    }

    /// 地图数据发生外部变更时重绘已打开的界面。
    public static void onMapDataChanged() {
        WorldMapScreen screen = active;
        if (screen != null && Minecraft.getInstance().gui.screen() == screen) {
            screen.refreshCanvas();
        }
    }

    private void addCartographyButtons() {
        int buttonWidth = Math.max(20, Math.min(72, (this.width - 42) / 6));
        int x = this.width - 6 - buttonWidth;
        this.importButton = addRenderableWidget(Button.builder(ClientCartography.text("import"),
                b -> ClientCartography.importMap(this)).bounds(x, 6, buttonWidth, 20).build());
        this.craftButton = addRenderableWidget(Button.builder(ClientCartography.text("craft"), b -> {
            if (this.craftingHeld != null) this.finishCartography();
            else {
                if (this.claimMode) {
                    this.claimMode = false;
                    this.clearClaimDrag();
                    this.updateClaimModeButton();
                    this.refreshCanvas();
                }
                if (this.structures.open()) {
                    this.structures.toggle();
                }
                this.craftingHeld = ClientCartography.held(Items.MAP);
                this.contextMenu = null; this.middleHeld = false; this.wheelOpened = false; this.dragging = false;
            }
        }).bounds(x, 6, buttonWidth, 20).build());
        this.updateCartographyButtons();
    }

    private void updateCartographyButtons() {
        boolean available = ClientCartography.available() && !this.claimModeActive();
        boolean inCurrent = this.isCurrentDimension();
        boolean busy = ClientCartography.busy();
        this.importButton.setVisible(available && ClientCartography.held(Items.FILLED_MAP) != null);
        this.importButton.active = !busy && this.craftingHeld == null;
        this.craftButton.setVisible(available && inCurrent && ClientCartography.held(Items.MAP) != null);
        this.importButton.setX(this.craftButton.getX()
                - (this.craftButton.isVisible() ? this.craftButton.getWidth() + 6 : 0));
        this.craftButton.active = !busy;
        this.craftButton.setMessage(ClientCartography.text(this.craftingHeld == null ? "craft" : "cancel_selection"));
        if (this.craftingHeld != null && (!available || !inCurrent || !this.craftingHeld.valid())) this.finishCartography();
    }

    public void finishCartography() { this.craftingHeld = null; this.dragging = false; }

    public void onMapImported(MapSnapshot snapshot) {
        if (this.minecraft.level == null || !snapshot.dimension().equals(this.viewedDimension.identifier().toString())) {
            ClientCartography.message("other_dimension", snapshot.dimension());
            return;
        }
        this.centerX = snapshot.centerX(); this.centerZ = snapshot.centerZ();
        float fit = Math.max(MIN_PIXELS_PER_CHUNK, Math.min(MAX_PIXELS_PER_CHUNK,
                (float) Math.min(this.width - 40, this.height - 100) / snapshot.size()));
        this.zoom.snapTo(fit, System.nanoTime());
        this.pixelsPerChunk = this.zoom.current();
        this.wasZoomAnimating = false;
        this.importedHighlight = snapshot;
        this.importedHighlightUntil = System.currentTimeMillis() + 30_000;
        this.refreshCanvas();
        ClientCartography.message("imported");
    }

    private void drawCartography(GuiGraphicsExtractor graphics, int mouseX, int mouseY) {
        if (this.importedHighlight != null && System.currentTimeMillis() < this.importedHighlightUntil) {
            var map = this.importedHighlight;
            this.drawMapRegion(graphics, map.centerX(), map.centerZ(), map.size(), 0, 0xFFFFCC55);
            float x = (float) (this.width / 2.0 + (map.centerX() - this.centerX) * this.pixelsPerChunk);
            float y = (float) (this.height / 2.0 + (map.centerZ() - this.centerZ) * this.pixelsPerChunk);
            // 两条矩形均以真实投影中心对称，避免奇数臂长配偶数线宽产生半像素偏移。
            graphics.pose().pushMatrix();
            graphics.pose().translate(x, y);
            graphics.fill(-5, -1, 5, 1, 0xFFFFCC55);
            graphics.fill(-1, -5, 1, 5, 0xFFFFCC55);
            graphics.pose().popMatrix();
        }
        if (this.craftingHeld != null && this.isCurrentDimension() && mouseY > 30) {
            int x = Cartography.center(this.screenToWorldX(mouseX));
            int z = Cartography.center(this.screenToWorldZ(mouseX, mouseY));
            boolean valid = this.minecraft.level != null && Cartography.validRegion(this.minecraft.level, x, z);
            this.drawMapRegion(graphics, x, z, 128, valid ? 0x70808080 : 0x70AA3333, valid ? 0xFFCCCCCC : 0xFFFF5555);
        }
    }

    private void drawMapRegion(GuiGraphicsExtractor graphics, int x, int z, int size, int fill, int border) {
        int left = (int) Math.floor(this.width / 2.0 + (x - size / 2.0 - this.centerX) * this.pixelsPerChunk);
        int top = (int) Math.floor(this.height / 2.0 + (z - size / 2.0 - this.centerZ) * this.pixelsPerChunk);
        int right = (int) Math.ceil(this.width / 2.0 + (x + size / 2.0 - this.centerX) * this.pixelsPerChunk);
        int bottom = (int) Math.ceil(this.height / 2.0 + (z + size / 2.0 - this.centerZ) * this.pixelsPerChunk);
        graphics.enableScissor(0, 0, this.width, this.height);
        if (fill != 0) graphics.fill(left, top, right, bottom, fill);
        graphics.fill(left, top, right, top + 1, border);
        graphics.fill(left, bottom - 1, right, bottom, border);
        graphics.fill(left, top, left + 1, bottom, border);
        graphics.fill(right - 1, top, right, bottom, border);
        graphics.disableScissor();
    }

    static WorldMapScreen active() {
        return active;
    }

    static void clearActive() {
        active = null;
    }

    void enableClaimMode() {
        if (WorldMapClaimModeApi.activeProvider() != null) {
            this.setClaimMode(true);
        }
    }

    private boolean claimModeActive() {
        return this.claimMode && WorldMapClaimModeApi.activeProvider() != null;
    }

    private void setClaimMode(boolean enabled) {
        this.claimMode = enabled && WorldMapClaimModeApi.activeProvider() != null;
        this.craftingHeld = null;
        this.contextMenu = null;
        this.dimensionMenuOpen = false;
        this.middleHeld = false;
        this.wheelOpened = false;
        this.dragging = false;
        if (this.structures.open()) {
            this.structures.toggle();
        }
        this.clearClaimDrag();
        this.updateCartographyButtons();
        this.updateClaimModeButton();
        this.refreshCanvas();
    }

    private void clearClaimDrag() {
        this.claimDragGesture = null;
        this.claimSelection.clear();
        this.lastClaimChunk = null;
    }

    private void updateClaimModeButton() {
        if (this.claimModeButton == null) {
            return;
        }
        WorldMapChunkClaimProvider provider = WorldMapClaimModeApi.activeProvider();
        boolean visible = provider != null;
        if (!visible && this.claimMode) {
            this.claimMode = false;
            this.clearClaimDrag();
            this.updateCartographyButtons();
            this.refreshCanvas();
        }
        this.claimModeButton.setVisible(visible);
        this.claimModeButton.active = visible && this.craftingHeld == null;
        if (visible) {
            boolean active = this.claimMode;
            Component label = active
                    ? Component.translatable("aleeve_atlas.screen.world_map.claim_mode_exit")
                    : provider.buttonLabel();
            if (!Boolean.valueOf(active).equals(this.lastClaimTooltipActive)
                    || !label.equals(this.lastClaimTooltipLabel)) {
                this.lastClaimTooltipActive = active;
                this.lastClaimTooltipLabel = label;
                this.claimModeButton.setMessage(label);
                Component tooltip = active
                        ? label
                        : label.copy().append("\n")
                                .append(Component.translatable("aleeve_atlas.screen.world_map.claim_mode_tip"));
                this.claimModeButton.setTooltip(Tooltip.create(tooltip));
            }
        }
    }

    static int[] toolbarStartYs(int screenHeight, boolean hasClaimButton) {
        int step = WorldMapIconButton.SIZE + WorldMapIconButton.GAP;
        int baseHeight = 6 * WorldMapIconButton.SIZE + 5 * WorldMapIconButton.GAP;
        int preferredBaseY = screenHeight - WorldMapIconButton.SCREEN_MARGIN - baseHeight;
        if (preferredBaseY - step >= WorldMapIconButton.SCREEN_MARGIN) {
            return new int[] { preferredBaseY - step, preferredBaseY };
        }
        if (hasClaimButton) {
            return new int[] { WorldMapIconButton.SCREEN_MARGIN, WorldMapIconButton.SCREEN_MARGIN + step };
        }
        return new int[] {
                WorldMapIconButton.SCREEN_MARGIN,
                Math.max(WorldMapIconButton.SCREEN_MARGIN, preferredBaseY)
        };
    }

    private boolean isOverToolbar(double mouseX, double mouseY) {
        for (WorldMapIconButton button : this.toolbarButtons) {
            if (button.isVisible()
                    && mouseX >= button.getX()
                    && mouseX < button.getX() + button.getWidth()
                    && mouseY >= button.getY()
                    && mouseY < button.getY() + button.getHeight()) {
                return true;
            }
        }
        return false;
    }

    /// 右下角竖排工具栏（自上而下：领地声明模式、查看结构、维度切换、配置、路径点、分享给队伍、切换 2.5D / 2D）。
    private void addToolbarButtons() {
        this.toolbarButtons.clear();
        this.lastClaimTooltipActive = null;
        this.lastClaimTooltipLabel = null;
        int step = WorldMapIconButton.SIZE + WorldMapIconButton.GAP;
        int x = this.width - WorldMapIconButton.SCREEN_MARGIN - WorldMapIconButton.SIZE;
        boolean hasClaimButton = WorldMapClaimModeApi.activeProvider() != null;
        int[] ys = toolbarStartYs(this.height, hasClaimButton);
        int claimY = ys[0];
        int startY = ys[1];

        this.claimModeButton = addRenderableWidget(new WorldMapIconButton(
                x, claimY,
                () -> this.claimModeActive()
                        ? WorldMapIconButton.Icon.CLAIM_MODE_EXIT
                        : WorldMapIconButton.Icon.CLAIM_MODE,
                Component.translatable("aleeve_atlas.screen.world_map.claim_mode_exit"),
                Tooltip.create(Component.translatable("aleeve_atlas.screen.world_map.claim_mode_tip")),
                b -> this.setClaimMode(!this.claimModeActive()),
                this::claimModeActive));
        this.toolbarButtons.add(this.claimModeButton);

        WorldMapIconButton structuresBtn = addRenderableWidget(new WorldMapIconButton(
                x, startY,
                WorldMapIconButton.Icon.STRUCTURES,
                ClientStructureSearch.text("title"),
                Tooltip.create(ClientStructureSearch.text("title")),
                b -> {
                    this.contextMenu = null;
                    this.dimensionMenuOpen = false;
                    this.dragging = false;
                    this.structures.toggle();
                },
                this.structures::open));
        this.structureButton = structuresBtn;
        this.toolbarButtons.add(structuresBtn);

        WorldMapIconButton dimensionBtn = addRenderableWidget(new WorldMapIconButton(
                x, startY + step,
                WorldMapIconButton.Icon.DIMENSION,
                WorldMapDimensions.displayName(this.viewedDimension),
                this.dimensionButtonTooltip(),
                b -> {
                    this.contextMenu = null;
                    this.dragging = false;
                    if (this.structures.open()) {
                        this.structures.toggle();
                    }
                    this.availableDimensions = this.collectAvailableDimensions();
                    this.dimensionMenuOpen = !this.dimensionMenuOpen;
                },
                () -> this.dimensionMenuOpen));
        this.dimensionButton = dimensionBtn;
        this.toolbarButtons.add(dimensionBtn);

        this.toolbarButtons.add(addRenderableWidget(new WorldMapIconButton(
                x, startY + step * 2,
                WorldMapIconButton.Icon.CONFIG,
                Component.translatable("aleeve_atlas.screen.world_map.client_config"),
                Tooltip.create(Component.translatable("aleeve_atlas.screen.world_map.client_config")),
                b -> this.openClientConfig(),
                () -> false)));

        this.toolbarButtons.add(addRenderableWidget(new WorldMapIconButton(
                x, startY + step * 3,
                WorldMapIconButton.Icon.WAYPOINTS,
                Component.translatable("aleeve_atlas.screen.waypoint_list"),
                Tooltip.create(Component.translatable("aleeve_atlas.screen.waypoint_list")),
                b -> Minecraft.getInstance().gui.setScreen(new WaypointListScreen(this, this.viewedDimension)),
                () -> false)));
        boolean synchronizedMode = AtlasSession.synchronizedMode();
        WorldMapIconButton share = new WorldMapIconButton(
                x, startY + step * 4,
                WorldMapIconButton.Icon.SHARE_TEAM,
                Component.translatable("aleeve_atlas.screen.world_map.share_team"),
                Tooltip.create(synchronizedMode
                        ? Component.translatable("aleeve_atlas.screen.world_map.share_team.tip")
                        : Component.translatable("aleeve_atlas.message.server_unsupported")),
                b -> this.shareVisibleWaypoints(),
                () -> false);
        share.active = synchronizedMode;
        this.toolbarButtons.add(addRenderableWidget(share));

        WorldMapIconButton toggleBtn = addRenderableWidget(new WorldMapIconButton(
                x, startY + step * 5,
                WorldMapIconButton.Icon.TOGGLE_25D,
                Component.translatable("aleeve_atlas.screen.world_map.toggle_25d"),
                this.toggle25DTooltip(),
                b -> this.toggle25DMode(),
                () -> AtlasClientConfigs.CONFIG.map.enable25D));
        this.toggle25DButton = toggleBtn;
        this.toolbarButtons.add(toggleBtn);
    }

    private Tooltip dimensionButtonTooltip() {
        return Tooltip.create(WorldMapDimensions.displayName(this.viewedDimension).copy()
                .append("\n")
                .append(Component.translatable("aleeve_atlas.screen.world_map.dimension_tip")));
    }

    private Tooltip toggle25DTooltip() {
        return Tooltip.create(Component.translatable(AtlasClientConfigs.CONFIG.map.enable25D
                ? "aleeve_atlas.screen.world_map.toggle_25d.to_2d"
                : "aleeve_atlas.screen.world_map.toggle_25d.to_25d"));
    }

    private void toggle25DMode() {
        AtlasClientConfigs.CONFIG.map.enable25D = !AtlasClientConfigs.CONFIG.map.enable25D;
        if (this.toggle25DButton != null) {
            this.toggle25DButton.setTooltip(this.toggle25DTooltip());
        }
        this.refreshCanvas();
    }

    /// 打开模组客户端配置，并保留当前世界地图作为返回页。
    private void openClientConfig() {
        var container = ModList.get().getModContainerById(AleeveAtlas.MOD_ID).orElseThrow();
        var factory = container.getCustomExtension(IConfigScreenFactory.class).orElseThrow();
        Minecraft.getInstance().gui.setScreen(factory.createScreen(container, this));
    }

    /// 分享当前视野内的全部路径点。
    private void shareVisibleWaypoints() {
        dev.dubhe.map.client.structure.ClientStructures.shareAll();
        Minecraft minecraft = Minecraft.getInstance();
        if (minecraft.level == null || minecraft.player == null) {
            return;
        }
        int count = 0;
        for (Waypoint waypoint : ClientWaypoints.waypointsFor(this.viewedDimension)) {
            double x = width / 2.0 + (waypoint.pos().getX() + 0.5 - this.centerX)
                    * this.pixelsPerChunk;
            double y = this.mapToScreenY(waypoint.pos().getY() + 0.5, waypoint.pos().getZ() + 0.5);
            if (waypoint.shareable() && x >= 0.0 && x <= width && y >= 0.0 && y <= height) {
                ClientWaypoints.share(waypoint);
                count++;
            }
        }
        Component message = count == 0
                ? Component.translatable("aleeve_atlas.message.waypoint_none")
                : Component.translatable("aleeve_atlas.message.waypoints_shared_team", count);
        minecraft.player.sendOverlayMessage(message);
    }

    private void advanceZoom(long now) {
        WorldMapZoom.Camera camera = this.zoom.advance(this.centerX, this.centerZ,
                this.width, this.height, AtlasClientConfigs.CONFIG.map.smoothZoom, now);
        this.centerX = camera.centerX();
        this.centerZ = camera.centerZ();
        this.pixelsPerChunk = camera.pixelsPerChunk();
    }

    /// 按真实经过时间计算开场缩放进度（`0.0` ~ `1.0`），避免依赖 20 TPS 的客户端 tick 或单帧增量。
    static float openAnimationProgress(long elapsedNanos) {
        if (elapsedNanos <= 0L) {
            return 0.0F;
        }
        if (elapsedNanos >= OPEN_ANIMATION_DURATION_NANOS) {
            return 1.0F;
        }
        return (float) ((double) elapsedNanos / OPEN_ANIMATION_DURATION_NANOS);
    }

    /// 计算世界地图开场缩放倍率（`0.8` → `1.0`，三次缓出）。
    static float openAnimationScale(long elapsedNanos) {
        float progress = openAnimationProgress(elapsedNanos);
        float eased = 1.0F - (float) Math.pow(1.0F - progress, 3.0);
        return 0.8F + 0.2F * eased;
    }

    @Override
    public void extractRenderState(GuiGraphicsExtractor graphics) {
        int mouseX = graphics.mouseX();
        int mouseY = graphics.mouseY();
        long now = System.nanoTime();
        boolean wasAnimating = this.wasZoomAnimating;
        this.advanceZoom(now);
        boolean animating = this.zoom.isAnimating();
        this.wasZoomAnimating = animating;
        if (animating || wasAnimating || (this.isoDimensionKey != null) != this.is25D()) {
            this.refreshCanvas();
        } else {
            this.canvas.pollOverview();
        }
        int viewWidth = width;
        int viewHeight = height;
        if (!this.openAnimationStarted) {
            this.openAnimationStarted = true;
            this.openAnimationStartNanos = now;
        }
        long openElapsedNanos = now - this.openAnimationStartNanos;
        float animationProgress = openAnimationProgress(openElapsedNanos);
        float animationScale = openAnimationScale(openElapsedNanos);
        this.animationScale = animationScale;
        int logicalMouseX = (int) Math.round(this.logicalMouseX(mouseX));
        int logicalMouseY = (int) Math.round(this.logicalMouseY(mouseY));

        // 背景、按钮、文字和方向标保持屏幕尺寸，仅地图内容使用开场缩放。
        graphics.fill(0, 0, viewWidth, viewHeight, BACKGROUND_COLOR);
        if (animationProgress < 1.0F) {
            graphics.pose().pushMatrix();
            graphics.pose().translate(viewWidth / 2.0F, viewHeight / 2.0F);
            graphics.pose().scale(animationScale, animationScale);
            graphics.pose().translate(-viewWidth / 2.0F, -viewHeight / 2.0F);
        }

        int sky = IsoLighting.forView(Minecraft.getInstance(), this.viewedDimension, this.caveView);
        if (this.is25D()) {
            this.drawIsoTerrain(graphics, viewWidth, viewHeight, sky);
        } else {
            if (!this.caveView) dev.dubhe.map.client.cartography.ImportedMapRenderer.draw(graphics,
                    this.centerX, this.centerZ, this.pixelsPerChunk, viewWidth, viewHeight,
                    this.viewedDimension.identifier().toString(), AtlasRenderPipelines.ISO_TERRAIN_GUI, 0xFF000000 | sky);
            if (this.canvas.ready()) {
                this.canvas.drawLayers((texture, x, z, layout, alpha) ->
                        this.drawFlatLayer(graphics, viewWidth, viewHeight, texture, x, z, layout, alpha, sky));
            }
        }

        if (!this.is25D()) {
            this.drawTerritories(graphics, logicalMouseX, logicalMouseY);
            ChunkOverlayRenderer.renderOnWorldMap(graphics, AtlasClientConfigs.CONFIG,
                    this.viewedDimension, this.centerX, this.centerZ, this.pixelsPerChunk, width, height,
                    this.claimModeActive());
            this.drawClaimOverlay(graphics, logicalMouseX, logicalMouseY);
        }
        RadarRenderer.renderOnWorldMap(graphics, AtlasClientConfigs.CONFIG,
                Minecraft.getInstance(), this.viewedDimension,
                this.centerX, this.centerZ, this.pixelsPerChunk, width, height, this.is25D(), this.referenceY);
        this.drawStructures(graphics, logicalMouseX, logicalMouseY);
        this.drawWaypoints(graphics);
        this.drawPings(graphics);
        this.drawPlayerMarker(graphics);
        this.drawCartography(graphics, logicalMouseX, logicalMouseY);
        if (animationProgress < 1.0F) {
            graphics.pose().popMatrix();
        }
        if (this.contextMenu == null && !this.dimensionMenuOpen
                && !this.isOverToolbar(mouseX, mouseY) && !this.structures.contains(mouseX, mouseY)) {
            this.drawTerritoryTooltip(graphics, logicalMouseX, logicalMouseY, mouseX, mouseY);
        }
        this.drawWaypointLabels(graphics, mouseX, mouseY);
        CompassRenderer.renderOnWorldMap(graphics);
        if (!this.is25D()) {
            this.drawTerritoryLabels(graphics);
        }
        this.drawLocationInfo(graphics, logicalMouseX, logicalMouseY);
        this.drawContextMenu(graphics, mouseX, mouseY);
        this.structures.extractRenderState(graphics, mouseX, mouseY);
        super.extractRenderState(graphics);
        this.drawClaimHud(graphics);
        this.drawDimensionMenu(graphics, mouseX, mouseY);
        if (this.hoveredStructure != null && this.contextMenu == null && !this.dimensionMenuOpen
                && !this.structures.contains(mouseX, mouseY) && mouseY > 30) {
            graphics.setComponentTooltipForNextFrame(this.font, StructureRenderer.description(this.hoveredStructure), mouseX, mouseY);
        }
        if (this.craftingHeld != null) graphics.centeredText(this.font, ClientCartography.text("selection_help"),
                this.width / 2, this.height - 12, 0xFFFFFFFF);
    }

    @Override
    public void tick() {
        super.tick();
        this.updateCartographyButtons();
        this.updateClaimModeButton();
        this.structureButton.active = this.craftingHeld == null;
        this.dimensionButton.active = this.craftingHeld == null;
        this.structures.update();
        this.canvas.pollOverview();
        if (!this.claimModeActive() && this.middleHeld && !this.wheelOpened && this.isCurrentDimension()
                && ++this.middleHoldTicks >= MIDDLE_HOLD_TICKS) {
            this.contextMenu = null;
            this.wheelOpened = true;
            this.rememberCursorAndCenter();
            MapPingInput input = MinimapPingAPI.mapInput();
            if (input == null) {
                PingWheelMenu.open(this);
            } else {
                int y = this.surfaceYAt(this.middleWorldX, this.middleWorldZ);
                input.openWheel(this, new Vec3(this.middleWorldX, y, this.middleWorldZ), this::finishWheel);
            }
        }
    }

    /// 领地覆层。
    ///
    /// 缩小到区块像素小于标签宽度时自动隐藏名称；悬停任一区块高亮其边框并展示信息卡片。
    private void drawTerritories(GuiGraphicsExtractor graphics, int mouseX, int mouseY) {
        Minecraft minecraft = Minecraft.getInstance();
        if (minecraft.level == null) {
            return;
        }
        ResourceKey<Level> dimension = this.viewedDimension;
        TerritoryRegistry registry = AtlasTerritory.clientRegistry();
        List<TerritoryGroup> groups = registry.orderedForDimension(dimension);
        if (groups.isEmpty()) {
            return;
        }
        ChunkPos hovered = this.chunkAtScreen(mouseX, mouseY);
        List<TerritoryGroup> hoveredGroups = hovered == null ? List.of()
                : registry.hitAt(dimension, hovered);

        int minChunkX = (int) Math.floor((this.centerX - width / 2.0 / this.pixelsPerChunk) / ChunkMapData.SIZE) - 1;
        int maxChunkX = (int) Math.floor((this.centerX + width / 2.0 / this.pixelsPerChunk) / ChunkMapData.SIZE) + 1;
        int minChunkZ = (int) Math.floor((this.centerZ - height / 2.0 / this.pixelsPerChunk) / ChunkMapData.SIZE) - 1;
        int maxChunkZ = (int) Math.floor((this.centerZ + height / 2.0 / this.pixelsPerChunk) / ChunkMapData.SIZE) + 1;
        int refChunkX = Math.floorDiv((int) Math.floor(this.centerX), ChunkMapData.SIZE);
        int refChunkZ = Math.floorDiv((int) Math.floor(this.centerZ), ChunkMapData.SIZE);
        float originX = (float) (this.width / 2.0 + (refChunkX * (double) ChunkMapData.SIZE - this.centerX) * this.pixelsPerChunk);
        float originZ = (float) (this.height / 2.0 + (refChunkZ * (double) ChunkMapData.SIZE - this.centerZ) * this.pixelsPerChunk);
        float chunkScale = ChunkMapData.SIZE * this.pixelsPerChunk;

        for (TerritoryGroup group : groups) {
            int fill = withOpacity(group.themeColorRgb(), group.fillOpacity());
            boolean highlighted = hoveredGroups.contains(group);
            int border = highlighted ? 0xFFFFFFFF : group.borderStyle().colorArgb();
            // 填充：在共享区块空间矩阵中绘制合并后的二维矩形，消除内部接缝与取整抖动。
            graphics.pose().pushMatrix();
            graphics.pose().translate(originX, originZ);
            graphics.pose().scale(chunkScale, chunkScale);
            for (TerritoryRuns.Rect rect : TerritoryRuns.rects(group.chunks())) {
                if (rect.endX() < minChunkX || rect.startX() > maxChunkX
                        || rect.endZ() < minChunkZ || rect.startZ() > maxChunkZ) {
                    continue;
                }
                int sx = Math.max(rect.startX(), minChunkX);
                int ex = Math.min(rect.endX(), maxChunkX);
                int sz = Math.max(rect.startZ(), minChunkZ);
                int ez = Math.min(rect.endZ(), maxChunkZ);
                graphics.fill(sx - refChunkX, sz - refChunkZ,
                        ex - refChunkX + 1, ez - refChunkZ + 1, fill);
            }
            graphics.pose().popMatrix();
            if (group.hatched() && chunkScale >= MIN_HATCH_CHUNK_SCALE) {
                int hatch = TerritoryRenderer.hatchColor(
                        group.borderStyle().colorArgb(), group.themeColorRgb(), WORLD_MAP_HATCH_ALPHA_FACTOR);
                for (ChunkPos chunk : group.chunks()) {
                    if (chunk.x() < minChunkX || chunk.x() > maxChunkX
                            || chunk.z() < minChunkZ || chunk.z() > maxChunkZ) {
                        continue;
                    }
                    double left = originX + (double) chunkScale * (chunk.x() - refChunkX);
                    double right = originX + (double) chunkScale * (chunk.x() + 1 - refChunkX);
                    double top = originZ + (double) chunkScale * (chunk.z() - refChunkZ);
                    double bottom = originZ + (double) chunkScale * (chunk.z() + 1 - refChunkZ);
                    TerritoryRenderer.drawCellHatch(graphics, left, top, right, bottom,
                            chunk.x(), chunk.z(), 0.0, 0.0, this.width, this.height,
                            WORLD_MAP_HATCH_SPACING, WORLD_MAP_HATCH_THICKNESS, hatch,
                            false, 0.0, 0.0, 0.0);
                }
            }
            // 边框：仅在与非领地交界处描边，边界与填充共用亚像素坐标。
            for (ChunkPos chunk : group.chunks()) {
                if (chunk.x() < minChunkX || chunk.x() > maxChunkX
                        || chunk.z() < minChunkZ || chunk.z() > maxChunkZ) {
                    continue;
                }
                double left = originX + (double) chunkScale * (chunk.x() - refChunkX);
                double right = originX + (double) chunkScale * (chunk.x() + 1 - refChunkX);
                double top = originZ + (double) chunkScale * (chunk.z() - refChunkZ);
                double bottom = originZ + (double) chunkScale * (chunk.z() + 1 - refChunkZ);
                this.drawChunkOutline(graphics, group, chunk, left, top, right, bottom, border);
            }
        }

    }

    private void drawTerritoryTooltip(GuiGraphicsExtractor graphics, int mapMouseX, int mapMouseY,
            int screenMouseX, int screenMouseY) {
        Minecraft minecraft = Minecraft.getInstance();
        if (minecraft.level == null) {
            return;
        }
        ResourceKey<Level> dimension = this.viewedDimension;
        ChunkPos hovered = this.chunkAtScreen(mapMouseX, mapMouseY);
        if (hovered == null) {
            return;
        }
        List<TerritoryGroup> hoveredGroups = AtlasTerritory.clientRegistry()
                .hitAt(dimension, hovered);
        if (hoveredGroups.isEmpty()) {
            return;
        }
        List<Component> lines = new ArrayList<>();
        for (TerritoryGroup group : hoveredGroups) {
            if (group.showDisplayNameInTooltip() && !group.displayName().getString().isEmpty()) {
                lines.add(group.displayName().copy().withStyle(ChatFormatting.AQUA));
            }
            lines.addAll(group.tooltip());
        }
        if (lines.isEmpty()) {
            return;
        }
        this.drawTooltipLines(graphics, minecraft, lines, screenMouseX, screenMouseY);
    }

    /// 绘制简易信息卡片（避免依赖 1.21.11 的 tooltip 组件装配）。
    private void drawTooltipLines(GuiGraphicsExtractor graphics, Minecraft minecraft,
            List<Component> lines, int mouseX, int mouseY) {
        int lineHeight = 10;
        int padding = 3;
        int maxWidth = 0;
        for (Component line : lines) {
            maxWidth = Math.max(maxWidth, minecraft.font.width(line));
        }
        int boxWidth = maxWidth + padding * 2;
        int boxHeight = lines.size() * lineHeight + padding * 2;
        int x = Math.min(mouseX + 8, Math.max(0, width - boxWidth - 4));
        int y = Math.min(mouseY + 8, Math.max(0, height - boxHeight - 4));
        graphics.fill(x, y, x + boxWidth, y + boxHeight, 0xF0100010);
        graphics.fill(x, y, x + boxWidth, y + 1, 0xFF5000FF);
        graphics.fill(x, y + boxHeight - 1, x + boxWidth, y + boxHeight, 0xFF5000FF);
        int textY = y + padding;
        for (Component line : lines) {
            graphics.text(minecraft.font, line, x + padding, textY, 0xFFFFFFFF, true);
            textY += lineHeight;
        }
    }

    /// 领地名称标签。在组件渲染之后调用，确保标签位于最上层。
    ///
    /// 逐个连通分量比较其屏幕像素面积与名称文本宽度：面积不足以容纳文本时隐藏标签，
    /// 仅保留色块，避免大量飞地标签相互重叠（AC-10）。
    private void drawTerritoryLabels(GuiGraphicsExtractor graphics) {
        Minecraft minecraft = Minecraft.getInstance();
        if (minecraft.level == null || this.pixelsPerChunk < MIN_PIXELS_FOR_LABEL) {
            return;
        }
        TerritoryRegistry registry = AtlasTerritory.clientRegistry();
        var groups = registry.orderedForDimension(this.viewedDimension);
        if (groups.isEmpty()) {
            return;
        }
        for (TerritoryGroup group : groups) {
            if (!group.showMapLabel()) {
                continue;
            }
            int textWidth = minecraft.font.width(group.displayName());
            if (textWidth <= 0) {
                continue;
            }
            TerritoryRegistry.CachedTerritory cached = registry.cached(group.territoryId());
            if (cached == null) {
                continue;
            }
            for (TerritoryRegistry.TerritoryComponent component : cached.components()) {
                if (component.anchor() == null) {
                    continue;
                }
                // 分量的屏幕像素面积不足以容纳文本时隐藏标签。
                // 面积单位为平方像素，右侧以文本宽度的 8 倍作为阈值，避免细长分量也显示标签。
                if (component.chunks().size() * this.pixelsPerChunk * this.pixelsPerChunk
                        < textWidth * 8.0F) {
                    continue;
                }
                // 锚点可能偏移出视口：此时退化为该分量内任一可见区块，保证标签仍可见。
                int[] rect = this.chunkScreenRect(component.anchor());
                if (rect == null) {
                    rect = this.firstVisibleChunkRect(component);
                }
                if (rect == null) {
                    continue;
                }
                // 名称标签带深色背景框，避免在浅色地形上难以辨认。
                double labelCenterX = this.mapAnimationX(rect[0] + rect[2] / 2.0);
                double labelCenterY = this.mapAnimationY(rect[1] + rect[3] / 2.0);
                int tx = (int) Math.round(labelCenterX) - textWidth / 2;
                int ty = (int) Math.round(labelCenterY) - 4;
                graphics.fill(tx - 2, ty - 2, tx + textWidth + 2, ty + 10, 0xB0000000);
                graphics.text(minecraft.font, group.displayName(), tx, ty, 0xFFFFFFFF,
                        false);
            }
        }
    }

    /// 分量内第一个可见区块的屏幕矩形；全部不可见时返回 null。
    private int[] firstVisibleChunkRect(TerritoryRegistry.TerritoryComponent component) {
        for (ChunkPos chunk : component.chunks()) {
            int[] rect = this.chunkScreenRect(chunk);
            if (rect != null) {
                return rect;
            }
        }
        return null;
    }

    /// 区块在屏幕上的矩形：`[x, y, width, height]`；完全不可见时返回 null。
    private int[] chunkScreenRect(ChunkPos chunk) {
        double leftWorld = (chunk.x() << 4);
        double rightWorld = ((chunk.x() + 1) << 4);
        double topWorld = (chunk.z() << 4);
        double bottomWorld = ((chunk.z() + 1) << 4);
        double left = width / 2.0 + (leftWorld - this.centerX) * this.pixelsPerChunk;
        double top = height / 2.0 + (topWorld - this.centerZ) * this.pixelsPerChunk;
        double right = width / 2.0 + (rightWorld - this.centerX) * this.pixelsPerChunk;
        double bottom = height / 2.0 + (bottomWorld - this.centerZ) * this.pixelsPerChunk;
        if (right < 0 || left > width || bottom < 0 || top > height) {
            return null;
        }
        int x = (int) Math.round(left);
        int y = (int) Math.round(top);
        int x2 = (int) Math.round(right);
        int y2 = (int) Math.round(bottom);
        return new int[] { x, y, Math.max(1, x2 - x), Math.max(1, y2 - y) };
    }

    /// 仅在领地与非领地交界处描边。
    private void drawChunkOutline(GuiGraphicsExtractor graphics, TerritoryGroup group, ChunkPos chunk,
            double left, double top, double right, double bottom, int color) {
        double sizeX = right - left;
        double sizeZ = bottom - top;
        double borderWidth = Math.min(Math.max(1.0, group.borderStyle().width()), Math.min(sizeX, sizeZ));
        boolean dashed = group.borderStyle().dashed();
        Set<ChunkPos> chunks = group.chunks();
        if (!chunks.contains(new ChunkPos(chunk.x(), chunk.z() - 1))) {
            this.drawBorderSegment(graphics, left, top, sizeX, borderWidth, color, dashed, true);
        }
        if (!chunks.contains(new ChunkPos(chunk.x(), chunk.z() + 1))) {
            this.drawBorderSegment(graphics, left, bottom - borderWidth, sizeX, borderWidth, color,
                    dashed, true);
        }
        if (!chunks.contains(new ChunkPos(chunk.x() - 1, chunk.z()))) {
            this.drawBorderSegment(graphics, left, top, borderWidth, sizeZ, color, dashed, false);
        }
        if (!chunks.contains(new ChunkPos(chunk.x() + 1, chunk.z()))) {
            this.drawBorderSegment(graphics, right - borderWidth, top, borderWidth, sizeZ, color,
                    dashed, false);
        }
    }

    /// 绘制一段领地边框；虚线样式下按固定节距间隔填充。
    private void drawBorderSegment(GuiGraphicsExtractor graphics, double x, double y, double width, double height,
            int color, boolean dashed, boolean horizontal) {
        if (!dashed) {
            this.fillClippedWorldRect(graphics, x, y, width, height, color);
            return;
        }
        double length = horizontal ? width : height;
        for (double offset = 0.0; offset < length; offset += BORDER_DASH_PERIOD) {
            double dashLength = Math.min(BORDER_DASH_LENGTH, length - offset);
            if (horizontal) {
                this.fillClippedWorldRect(graphics, x + offset, y, dashLength, height, color);
            } else {
                this.fillClippedWorldRect(graphics, x, y + offset, width, dashLength, color);
            }
        }
    }

    private void fillClippedWorldRect(GuiGraphicsExtractor graphics, double x, double y, double width, double height,
            int color) {
        double left = Math.max(0.0, x);
        double top = Math.max(0.0, y);
        double right = Math.min(this.width, x + width);
        double bottom = Math.min(this.height, y + height);
        if (right <= left || bottom <= top) {
            return;
        }
        graphics.pose().pushMatrix();
        graphics.pose().translate((float) left, (float) top);
        graphics.pose().scale((float) (right - left), (float) (bottom - top));
        graphics.fill(0, 0, 1, 1, color);
        graphics.pose().popMatrix();
    }

    /// 鼠标位置对应的区块；在世界地图外返回 null。
    private ChunkPos chunkAtScreen(double mouseX, double mouseY) {
        if (mouseX < 0 || mouseX > width || mouseY < 0 || mouseY > height) {
            return null;
        }
        double worldX = this.screenToWorldX(mouseX);
        double worldZ = this.screenToWorldZ(mouseX, mouseY);
        return new ChunkPos((int) Math.floor(worldX) >> 4, (int) Math.floor(worldZ) >> 4);
    }

    /// 主题色 + 填充透明度。
    private static int withOpacity(int rgb, float opacity) {
        int alpha = Math.round(Math.clamp(opacity, 0.0F, 1.0F) * 255.0F);
        return (alpha << 24) | (rgb & 0xFFFFFF);
    }

    private boolean is25D() {
        return !this.claimModeActive() && AtlasClientConfigs.CONFIG.map.enable25D;
    }

    private void drawClaimOverlay(GuiGraphicsExtractor graphics, int mouseX, int mouseY) {
        if (!this.claimModeActive()) {
            return;
        }
        WorldMapChunkClaimProvider provider = WorldMapClaimModeApi.activeProvider();
        if (provider == null) {
            return;
        }
        float chunkScale = ChunkMapData.SIZE * this.pixelsPerChunk;
        if (this.claimDragGesture != null) {
            for (ChunkPos chunk : this.claimSelection) {
                double left = this.width / 2.0 + (chunk.x() * (double) ChunkMapData.SIZE - this.centerX)
                        * this.pixelsPerChunk;
                double top = this.height / 2.0 + (chunk.z() * (double) ChunkMapData.SIZE - this.centerZ)
                        * this.pixelsPerChunk;
                double right = left + chunkScale;
                double bottom = top + chunkScale;
                if (right < 0.0 || left > this.width || bottom < 0.0 || top > this.height) {
                    continue;
                }
                int fill = provider.previewColorArgb(this.viewedDimension, chunk, this.claimDragGesture);
                int border = (fill & 0x00FFFFFF) | 0xFF000000;
                this.drawChunkBox(graphics, left, top, right, bottom, fill, border);
            }
        }
        if (!this.isOverToolbar(mouseX, mouseY) && this.contextMenu == null && !this.dimensionMenuOpen
                && !this.structures.contains(mouseX, mouseY)) {
            ChunkPos hovered = this.chunkAtScreen(mouseX, mouseY);
            if (hovered != null) {
                double left = this.width / 2.0 + (hovered.x() * (double) ChunkMapData.SIZE - this.centerX)
                        * this.pixelsPerChunk;
                double top = this.height / 2.0 + (hovered.z() * (double) ChunkMapData.SIZE - this.centerZ)
                        * this.pixelsPerChunk;
                this.drawChunkBox(graphics, left, top, left + chunkScale, top + chunkScale, 0, 0xCCFFFFFF);
            }
        }
    }

    private void drawChunkBox(GuiGraphicsExtractor graphics, double left, double top,
            double right, double bottom, int fillColor, int borderColor) {
        double sizeX = right - left;
        double sizeZ = bottom - top;
        if (sizeX <= 0.0 || sizeZ <= 0.0) {
            return;
        }
        if (fillColor != 0) {
            this.fillClippedWorldRect(graphics, left, top, sizeX, sizeZ, fillColor);
        }
        double bw = Math.min(1.0, Math.min(sizeX, sizeZ));
        this.fillClippedWorldRect(graphics, left, top, sizeX, bw, borderColor);
        this.fillClippedWorldRect(graphics, left, bottom - bw, sizeX, bw, borderColor);
        this.fillClippedWorldRect(graphics, left, top, bw, sizeZ, borderColor);
        this.fillClippedWorldRect(graphics, right - bw, top, bw, sizeZ, borderColor);
    }

    private void drawClaimHud(GuiGraphicsExtractor graphics) {
        if (!this.claimModeActive()) {
            return;
        }
        WorldMapChunkClaimProvider provider = WorldMapClaimModeApi.activeProvider();
        if (provider == null) {
            return;
        }
        if (!this.structures.open()) {
            List<Component> lines = new ArrayList<>(provider.statusLines(this.viewedDimension));
            Component feedback = provider.lastFeedback();
            if (feedback != null && !feedback.getString().isEmpty()) {
                lines.add(feedback);
            }
            if (!lines.isEmpty()) {
                int maxLineWidth = 0;
                for (Component line : lines) {
                    maxLineWidth = Math.max(maxLineWidth, this.font.width(line));
                }
                int boxWidth = Math.min(Math.max(12, this.width - 12), maxLineWidth + 10);
                int maxTextWidth = Math.max(1, boxWidth - 10);
                int boxHeight = lines.size() * 10 + 6;
                int x = 6;
                int y = 6;
                graphics.fill(x, y, x + boxWidth, y + boxHeight, 0xC8101010);
                graphics.fill(x, y, x + boxWidth, y + 1, 0x80AAAAAA);
                graphics.fill(x, y + boxHeight - 1, x + boxWidth, y + boxHeight, 0x80AAAAAA);
                graphics.fill(x, y, x + 1, y + boxHeight, 0x80AAAAAA);
                graphics.fill(x + boxWidth - 1, y, x + boxWidth, y + boxHeight, 0x80AAAAAA);
                int textY = y + 4;
                for (Component line : lines) {
                    if (this.font.width(line) <= maxTextWidth) {
                        graphics.text(this.font, line, x + 5, textY, 0xFFFFFFFF, true);
                    } else {
                        graphics.text(this.font, this.font.plainSubstrByWidth(line.getString(), maxTextWidth),
                                x + 5, textY, 0xFFFFFFFF, true);
                    }
                    textY += 10;
                }
            }
        }
        Component help = provider.helpText();
        int textWidth = this.font.width(help);
        if (textWidth > 0) {
            float maxBannerWidth = Math.max(40.0F, this.width - 16.0F);
            float scale = Math.min(1.0F, maxBannerWidth / textWidth);
            int halfScaled = Math.round(textWidth * scale * 0.5F);
            int centerX = this.width / 2;
            int y = this.height - 12;
            graphics.fill(centerX - halfScaled - 4, y - 2, centerX + halfScaled + 4, y + 10, 0xB0101010);
            if (scale < 1.0F) {
                graphics.pose().pushMatrix();
                graphics.pose().translate(centerX, y + 4.0F);
                graphics.pose().scale(scale, scale);
                graphics.centeredText(this.font, help, 0, -4, 0xFFFFFFFF);
                graphics.pose().popMatrix();
            } else {
                graphics.centeredText(this.font, help, centerX, y, 0xFFFFFFFF);
            }
        }
    }

    private double mapToScreenY(double worldY, double worldZ) {
        if (this.is25D()) {
            double centerV = dev.dubhe.map.iso.IsoProjection.v(this.referenceY, this.centerZ);
            double v = dev.dubhe.map.iso.IsoProjection.v(worldY, worldZ);
            return this.height / 2.0 + (v - centerV) * this.pixelsPerChunk;
        }
        return this.height / 2.0 + (worldZ - this.centerZ) * this.pixelsPerChunk;
    }

    private void drawFlatLayer(GuiGraphicsExtractor graphics, int viewWidth, int viewHeight, Identifier texture,
            int originX, int originZ, MapCanvas.Layout layout, int alpha, int sky) {
        int stride = layout.stride();
        int canvasOriginPixelX = originX * ChunkMapData.SIZE;
        int canvasOriginPixelZ = originZ * ChunkMapData.SIZE;
        // 视口左上角对应的世界坐标：屏幕像素 / 每区块像素 = 世界方块偏移。
        double topLeftWorldX = this.centerX - (double) viewWidth / 2.0 / this.pixelsPerChunk;
        double topLeftWorldZ = this.centerZ - (double) viewHeight / 2.0 / this.pixelsPerChunk;

        // 画布在世界坐标中的覆盖范围，与视口求交，避免采样越界导致画面拉伸。
        double canvasLeft = canvasOriginPixelX;
        double canvasTop = canvasOriginPixelZ;
        double canvasRight = canvasOriginPixelX + layout.width() * stride;
        double canvasBottom = canvasOriginPixelZ + layout.height() * stride;
        double visibleLeft = Math.max(topLeftWorldX, canvasLeft);
        double visibleTop = Math.max(topLeftWorldZ, canvasTop);
        double visibleRight = Math.min(topLeftWorldX + (double) viewWidth / this.pixelsPerChunk,
                canvasRight);
        double visibleBottom = Math.min(topLeftWorldZ + (double) viewHeight / this.pixelsPerChunk,
                canvasBottom);
        if (visibleRight > visibleLeft && visibleBottom > visibleTop) {
            int u = (int) Math.floor((visibleLeft - canvasLeft) / stride);
            int v = (int) Math.floor((visibleTop - canvasTop) / stride);
            int rightPixel = (int) Math.ceil((visibleRight - canvasLeft) / stride);
            int bottomPixel = (int) Math.ceil((visibleBottom - canvasTop) / stride);
            int pixelWidth = rightPixel - u;
            int pixelHeight = bottomPixel - v;
            double screenX = viewWidth / 2.0
                    + (canvasLeft + u * stride - this.centerX) * this.pixelsPerChunk;
            double screenY = viewHeight / 2.0
                    + (canvasTop + v * stride - this.centerZ) * this.pixelsPerChunk;
            graphics.pose().pushMatrix();
            graphics.pose().translate((float) screenX, (float) screenY);
            graphics.pose().scale(this.pixelsPerChunk * stride, this.pixelsPerChunk * stride);
            // 红通道 0 表示 2D，绿蓝通道携带天光，透明度仍用于画布切换。
            graphics.blit(AtlasRenderPipelines.ISO_TERRAIN_GUI, texture, 0, 0,
                    u, v, pixelWidth, pixelHeight, pixelWidth, pixelHeight,
                    layout.width(), layout.height(), (alpha << 24) | sky);
            graphics.pose().popMatrix();
        }
    }

    private void drawIsoTerrain(GuiGraphicsExtractor graphics, int viewWidth, int viewHeight, int sky) {
        ClientMapManager manager = AtlasClientMap.manager();
        Minecraft minecraft = Minecraft.getInstance();
        if (manager == null || minecraft.level == null) {
            return;
        }
        var isoTiles = manager.isoTilesFor(this.viewedDimension);
        if (this.isoDimensionKey == null || this.cache == null) return;
        isoTiles.switchLayer(this.isoDimensionKey, this.viewSlice);
        isoTiles.drainCompleted();

        double centerU = this.centerX;
        double centerV = dev.dubhe.map.iso.IsoProjection.v(this.referenceY, this.centerZ);
        double halfU = viewWidth / (2.0 * this.pixelsPerChunk);
        double halfV = viewHeight / (2.0 * this.pixelsPerChunk);
        double minU = centerU - halfU;
        double maxU = centerU + halfU;
        double minV = centerV - halfV;
        double maxV = centerV + halfV;

        var level = this.isCurrentDimension() ? minecraft.level : null;
        var window = minecraft.getWindow();
        double scaleX = window.getWidth() / (double) viewWidth;
        double scaleY = window.getHeight() / (double) viewHeight;
        double density = IsoOverview.pixelDensity(this.pixelsPerChunk, scaleX, scaleY);
        float desired = IsoOverview.detailFor(density, halfU * 2, halfV * 2, isoTiles.detailLimit());
        boolean detailed = desired > 0;

        int minTU = dev.dubhe.map.iso.IsoProjection.tileU(minU);
        int maxTU = dev.dubhe.map.iso.IsoProjection.tileU(maxU);
        int minTV = dev.dubhe.map.iso.IsoProjection.tileV(minV);
        int maxTV = dev.dubhe.map.iso.IsoProjection.tileV(maxV);
        int tileUnits = dev.dubhe.map.iso.IsoProjection.TILE_UNITS;
        int tilePixels = dev.dubhe.map.iso.IsoProjection.TILE_PIXELS;
        float scale = this.pixelsPerChunk / dev.dubhe.map.iso.IsoProjection.PIXELS_PER_UNIT;
        if (detailed) {
            isoTiles.reserveDetail((maxTU - minTU + 1) * (maxTV - minTV + 1));
            isoTiles.requestArea(minU, minV, maxU, maxV, this.isoCache, this.cache, level);
        }
        float alpha = isoTiles.overview().draw(graphics, centerU, centerV, viewWidth, viewHeight,
                this.pixelsPerChunk, this.zoom.target(), sky, this.isoCache, this.cache, level,
                density, desired);
        if (detailed) {
            this.lastMinU = minTU;
            this.lastMinV = minTV;
            this.lastMaxU = maxTU;
            this.lastMaxV = maxTV;
        }
        if (alpha <= 0) {
            isoTiles.reserveDetail(0);
            return;
        }
        for (int tv = this.lastMinV; tv <= this.lastMaxV; tv++) {
            for (int tu = this.lastMinU; tu <= this.lastMaxU; tu++) {
                Identifier tex = isoTiles.gpuTexture(tu, tv);
                if (tex == null) {
                    continue;
                }
                double screenX = viewWidth / 2.0 + (tu * (double) tileUnits - centerU) * this.pixelsPerChunk;
                double screenY = viewHeight / 2.0 + (tv * (double) tileUnits - centerV) * this.pixelsPerChunk;
                graphics.pose().pushMatrix();
                graphics.pose().translate((float) screenX, (float) screenY);
                graphics.pose().scale(scale, scale);
                graphics.blit(AtlasRenderPipelines.ISO_TERRAIN_GUI, tex, 0, 0,
                        0, 0, tilePixels, tilePixels, tilePixels, tilePixels, (Math.round(alpha * 255) << 24) | (IsoOverview.densityCode(density) << 16) | sky);
                graphics.pose().popMatrix();
            }
        }
    }

    /// 世界地图上的路径点标记。
    private void drawWaypoints(GuiGraphicsExtractor graphics) {
        Minecraft minecraft = Minecraft.getInstance();
        if (minecraft.level == null) {
            return;
        }
        for (var waypoint : ClientWaypoints.waypointsFor(this.viewedDimension)) {
            double screenX = width / 2.0
                    + (waypoint.pos().getX() + 0.5 - this.centerX) * this.pixelsPerChunk;
            double screenY = this.mapToScreenY(waypoint.pos().getY() + 0.5, waypoint.pos().getZ() + 0.5);
            if (screenX < 0 || screenX > width || screenY < 0 || screenY > height) {
                continue;
            }
            WaypointRenderer.renderOnWorldMap(graphics, screenX, screenY, waypoint.colorArgb(),
                    waypoint.icon());
        }
    }

    private void drawStructures(GuiGraphicsExtractor graphics, double mouseX, double mouseY) {
        this.hoveredStructure = null;
        var store = ClientStructures.store(this.viewedDimension.identifier().toString());
        if (store == null) {
            return;
        }
        double closest = 49;
        for (StructureRecord record : store.all()) {
            double x = this.width / 2d + (record.position().getX() + 0.5 - this.centerX) * this.pixelsPerChunk;
            double y = this.mapToScreenY(record.position().getY() + 0.5, record.position().getZ() + 0.5);
            if (x < -12 || y < -12 || x > this.width + 12 || y > this.height + 12) {
                continue;
            }
            StructureRenderer.icon(graphics, record.kind(), x, y, this.structures.selected(record));
            double distance = (x - mouseX) * (x - mouseX) + (y - mouseY) * (y - mouseY);
            if (this.craftingHeld == null && distance < closest) {
                closest = distance;
                this.hoveredStructure = record;
            }
        }
    }

    private void focusStructure(StructureRecord record) {
        this.centerX = record.position().getX() + 0.5 - this.structures.width() / (2d * this.pixelsPerChunk);
        this.centerZ = record.position().getZ() + 0.5;
        this.zoom.clearAnchor();
        this.contextMenu = null;
        this.middleHeld = false;
        this.dragging = false;
        this.refreshCanvas();
    }

    private @org.jspecify.annotations.Nullable StructureRecord findStructureAt(double mouseX, double mouseY) {
        var store = ClientStructures.store(this.viewedDimension.identifier().toString());
        if (store == null) {
            return null;
        }
        StructureRecord nearest = null;
        double distance = 49;
        for (StructureRecord record : store.all()) {
            double x = this.width / 2d + (record.position().getX() + 0.5 - this.centerX) * this.pixelsPerChunk;
            double y = this.mapToScreenY(record.position().getY() + 0.5, record.position().getZ() + 0.5);
            double squared = (x - mouseX) * (x - mouseX) + (y - mouseY) * (y - mouseY);
            if (squared < distance) {
                distance = squared;
                nearest = record;
            }
        }
        return nearest;
    }

    private void drawWaypointLabels(GuiGraphicsExtractor graphics, int mouseX, int mouseY) {
        Minecraft minecraft = Minecraft.getInstance();
        if (minecraft.level == null) {
            return;
        }
        var rendering = AtlasClientConfigs.CONFIG.waypoint.rendering;
        if (rendering.labelDisplay == dev.dubhe.map.config.WaypointLabelDisplay.OFF) {
            return;
        }
        float scale = dev.dubhe.map.client.waypoint.WaypointWorldOverlay.markerScale(rendering);
        double hoverRadiusSq = 14.0 * 14.0 * Math.max(1.0, scale * scale);
        for (var waypoint : ClientWaypoints.waypointsFor(this.viewedDimension)) {
            double logicalX = width / 2.0
                    + (waypoint.pos().getX() + 0.5 - this.centerX) * this.pixelsPerChunk;
            double logicalY = this.mapToScreenY(waypoint.pos().getY() + 0.5, waypoint.pos().getZ() + 0.5);
            double screenX = this.mapAnimationX(logicalX);
            double screenY = this.mapAnimationY(logicalY);
            if (screenX < 0 || screenX > width || screenY < 0 || screenY > height) {
                continue;
            }
            double dx = mouseX - screenX;
            double dy = mouseY - screenY;
            boolean hovered = dx * dx + dy * dy <= hoverRadiusSq;
            if (!rendering.labelDisplay.visible(hovered)) {
                continue;
            }
            Component name = waypoint.displayName();
            int textWidth = minecraft.font.width(name);
            double labelTop = screenY + Math.round(7.0F * scale);
            if (labelTop + 10.0 * scale <= height) {
                graphics.pose().pushMatrix();
                graphics.pose().translate((float) screenX, (float) labelTop);
                if (scale != 1.0F) {
                    graphics.pose().scale(scale, scale);
                }
                int labelX = -textWidth / 2;
                graphics.fill(labelX - 2, -1, labelX + textWidth + 2, 10, 0x80000000);
                graphics.text(minecraft.font, name, labelX, 0, 0xFFFFFFFF, true);
                graphics.pose().popMatrix();
            }
        }
    }

    /// 世界地图上的临时标点波纹。
    private void drawPings(GuiGraphicsExtractor graphics) {
        Minecraft minecraft = Minecraft.getInstance();
        if (minecraft.level == null) {
            return;
        }
        String dimension = MapPingData.dimensionId(this.viewedDimension);
        for (MapPingData ping : PingRenderer.activePings()) {
            if (!ping.dimensionId().equals(dimension)) {
                continue;
            }
            float opacity = PingRenderer.opacityByPolicy(minecraft, ping);
            if (opacity <= 0.0F) {
                continue;
            }
            double screenX = width / 2.0 + (ping.position().x - this.centerX) * this.pixelsPerChunk;
            double screenY = this.mapToScreenY(ping.position().y, ping.position().z);
            if (screenX < 0 || screenX > width || screenY < 0 || screenY > height) {
                continue;
            }
            PingRenderer.renderOnWorldMap(graphics, screenX, screenY, ping, opacity);
        }
    }

    /// 屏幕坐标 → 世界坐标（X 轴）。
    private double screenToWorldX(double screenX) {
        return this.centerX + (screenX - width / 2.0) / this.pixelsPerChunk;
    }

    /// 屏幕坐标 → 世界坐标（Z 轴；2.5D 模式下优先通过瓦片表面查表反推真实地表 Z）。
    private double screenToWorldZ(double screenX, double screenY) {
        if (this.is25D()) {
            double centerV = dev.dubhe.map.iso.IsoProjection.v(this.referenceY, this.centerZ);
            double v = centerV + (screenY - height / 2.0) / this.pixelsPerChunk;
            ClientMapManager manager = AtlasClientMap.manager();
            if (manager != null) {
                double u = this.screenToWorldX(screenX);
                var hit = manager.isoTilesFor(this.viewedDimension).pickSurface(u, v);
                if (hit != null) {
                    return hit.blockZ() + 0.5;
                }
            }
            return dev.dubhe.map.iso.IsoProjection.zAt(v, this.referenceY);
        }
        return this.centerZ + (screenY - height / 2.0) / this.pixelsPerChunk;
    }

    /// 背景由 {@link #render} 自行填充，避免父类每帧二次模糊（1.21.11 限制）。
    @Override
    public void extractBackground(GuiGraphicsExtractor graphics) {
    }

    /// 玩家指示器固定使用界面尺寸，避免地形缩放改变其大小。
    private void drawPlayerMarker(GuiGraphicsExtractor graphics) {
        Minecraft minecraft = Minecraft.getInstance();
        if (!this.isCurrentDimension() || minecraft.player == null) {
            return;
        }
        double screenX = width / 2.0 + (minecraft.player.getX() - this.centerX) * this.pixelsPerChunk;
        double screenY = this.mapToScreenY(minecraft.player.getY(), minecraft.player.getZ());
        if (screenX < 0 || screenX > width || screenY < 0 || screenY > height) {
            return;
        }
        PlayerIndicatorRenderer.draw(graphics, AtlasClientConfigs.CONFIG.map.playerIndicator,
                screenX, screenY, minecraft.player.getYRot(), 0f, 1f);
    }

    private void drawContextMenu(GuiGraphicsExtractor graphics, int mouseX, int mouseY) {
        if (this.contextMenu == null) {
            return;
        }
        int x = this.contextMenu.screenX();
        int y = this.contextMenu.screenY();
        int menuHeight = this.contextMenuHeight();
        int menuWidth = this.contextMenu.width();
        graphics.fill(x, y, x + menuWidth, y + menuHeight, 0xF0181818);
        graphics.fill(x, y, x + menuWidth, y + 1, 0xFFAAAAAA);
        graphics.fill(x, y + menuHeight - 1, x + menuWidth,
                y + menuHeight, 0xFFAAAAAA);
        graphics.fill(x, y, x + 1, y + menuHeight, 0xFFAAAAAA);
        graphics.fill(x + menuWidth - 1, y, x + menuWidth,
                y + menuHeight, 0xFFAAAAAA);
        for (int index = 0; index < this.contextMenu.actions().size(); index++) {
            int rowY = y + 2 + index * CONTEXT_MENU_ROW_HEIGHT;
            boolean hovered = this.contextMenuContains(mouseX, mouseY)
                    && mouseY >= rowY && mouseY < rowY + CONTEXT_MENU_ROW_HEIGHT;
            if (hovered) {
                graphics.fill(x + 1, rowY, x + menuWidth - 1, rowY + CONTEXT_MENU_ROW_HEIGHT, 0x40FFFFFF);
            }
            Component label = this.contextMenu.actions().get(index).label();
            graphics.text(this.font, this.font.plainSubstrByWidth(label.getString(), menuWidth - 16),
                    x + 8, rowY + 6, 0xFFFFFFFF);
            if (hovered && this.font.width(label) > menuWidth - 16) {
                graphics.setTooltipForNextFrame(label, mouseX, mouseY);
            }
        }
    }

    /// 显示鼠标下方的方块、群系和最高优先级领地。
    private void drawLocationInfo(GuiGraphicsExtractor graphics, int mouseX, int mouseY) {
        Minecraft minecraft = Minecraft.getInstance();
        if (minecraft.level == null) {
            return;
        }
        double worldX = this.screenToWorldX(mouseX);
        double worldZ = this.screenToWorldZ(mouseX, mouseY);
        BlockPos pos = new BlockPos((int) Math.floor(worldX), this.surfaceYAt(worldX, worldZ),
                (int) Math.floor(worldZ));
        boolean sameDimension = this.isCurrentDimension();
        var cached = this.cache == null ? null : this.cache.peek(pos.getX() >> 4, pos.getZ() >> 4).orElse(null);
        var pixel = cached == null ? null : cached.stateAt(pos.getX() & 15, pos.getZ() & 15);
        BlockState state = pixel != null ? pixel.state()
                : (sameDimension ? minecraft.level.getBlockState(pos) : Blocks.AIR.defaultBlockState());
        Component block = state.isAir()
                ? Component.translatable("aleeve_atlas.screen.world_map.unknown")
                : state.getBlock().getName();
        Identifier biomeId = pixel == null || pixel.biomeId().isEmpty() ? null : Identifier.tryParse(pixel.biomeId());
        if (biomeId == null && sameDimension && minecraft.level.hasChunk(pos.getX() >> 4, pos.getZ() >> 4)) {
            biomeId = minecraft.level.getBiome(pos).unwrapKey().map(key -> key.identifier()).orElse(null);
        }
        String biomeKey = biomeId == null ? "aleeve_atlas.screen.world_map.unknown"
                : "biome." + biomeId.getNamespace() + "." + biomeId.getPath();
        Component location = Component.translatable("aleeve_atlas.screen.world_map.location",
                block, pos.getX(), pos.getY(), pos.getZ(), Component.translatable(biomeKey));
        List<TerritoryGroup> territories = AtlasTerritory.clientRegistry()
                .hitAt(this.viewedDimension, ChunkPos.containing(pos));
        TerritoryGroup locationTerritory = null;
        for (TerritoryGroup territory : territories) {
            if (territory.showInLocationBar() && !territory.displayName().getString().isEmpty()) {
                locationTerritory = territory;
                break;
            }
        }
        if (locationTerritory != null) {
            location = Component.empty().append(location).append("  ")
                    .append(Component.translatable("aleeve_atlas.screen.world_map.territory",
                            locationTerritory.displayName()));
        }
        graphics.text(minecraft.font, location, 6, height - 28, 0xFFDDDDDD);
    }

    private double mapAnimationX(double screenX) {
        return width / 2.0 + (screenX - width / 2.0) * this.animationScale;
    }

    private double mapAnimationY(double screenY) {
        return height / 2.0 + (screenY - height / 2.0) * this.animationScale;
    }

    private double logicalMouseX(double mouseX) {
        return width / 2.0 + (mouseX - width / 2.0) / this.animationScale;
    }

    private double logicalMouseY(double mouseY) {
        return height / 2.0 + (mouseY - height / 2.0) / this.animationScale;
    }

    private MouseButtonEvent logicalMouseEvent(MouseButtonEvent event) {
        return new MouseButtonEvent(this.logicalMouseX(event.x()), this.logicalMouseY(event.y()),
                event.buttonInfo());
    }

    @Override
    public boolean mouseClicked(MouseButtonEvent event, boolean doubleClick) {
        if (Minecraft.getInstance().options.keyPlayerList.matchesMouse(event)) {
            this.playerListKeyHeld = true;
        }
        this.middleHeld = false;
        if (this.dimensionMenuOpen) {
            if (event.button() == InputConstants.MOUSE_BUTTON_LEFT
                    && this.dimensionMenuContains(event.x(), event.y())) {
                int index = (int) Math.floor((event.y() - this.dimensionMenuY() - 2.0) / CONTEXT_MENU_ROW_HEIGHT);
                if (index >= 0 && index < this.availableDimensions.size()) {
                    this.switchDimension(this.availableDimensions.get(index));
                }
                return true;
            }
            if (this.dimensionButton != null && this.dimensionButton.isMouseOver(event.x(), event.y())) {
                return super.mouseClicked(event, doubleClick);
            }
            this.dimensionMenuOpen = false;
            return true;
        }
        if (this.structures.contains(event.x(), event.y())) {
            this.contextMenu = null;
            this.dimensionMenuOpen = false;
            this.dragging = false;
            return super.mouseClicked(event, doubleClick) || this.structures.click(event);
        }
        if (this.contextMenu != null) {
            if (event.button() == InputConstants.MOUSE_BUTTON_LEFT
                    && this.contextMenuContains(event.x(), event.y())) {
                this.executeContextMenu(event.y());
            } else {
                this.contextMenu = null;
            }
            return true;
        }
        if (super.mouseClicked(event, doubleClick)) {
            return true;
        }
        if (this.structures.click(event)) {
            this.dragging = false;
            return true;
        }
        event = this.logicalMouseEvent(event);
        if (this.craftingHeld == null && !this.claimModeActive()
                && event.button() == InputConstants.MOUSE_BUTTON_LEFT && event.y() > 30) {
            StructureRecord record = this.findStructureAt(event.x(), event.y());
            if (record != null) {
                this.structures.select(record);
                return true;
            }
        }
        if (this.craftingHeld != null) {
            if (event.button() == InputConstants.MOUSE_BUTTON_RIGHT) { this.finishCartography(); return true; }
            if (event.button() == InputConstants.MOUSE_BUTTON_MIDDLE) {
                this.dragging = true; this.lastMouseX = event.x(); this.lastMouseY = event.y(); return true;
            }
            if (event.button() == InputConstants.MOUSE_BUTTON_LEFT && event.y() > 30 && this.craftingHeld.valid()) {
                int x = Cartography.center(this.screenToWorldX(event.x()));
                int z = Cartography.center(this.screenToWorldZ(event.x(), event.y()));
                if (this.minecraft.level == null || !Cartography.validRegion(this.minecraft.level, x, z)) {
                    ClientCartography.message("region"); return true;
                }
                byte[] colors = ClientCartography.preview(x, z);
                if (!Cartography.hasContent(colors)) { ClientCartography.message("empty"); return true; }
                this.dragging = false;
                this.minecraft.gui.setScreen(new CartographyConfirmScreen(this, this.craftingHeld, x, z, colors));
            }
            return true;
        }
        if (this.claimModeActive()) {
            if (event.button() == InputConstants.MOUSE_BUTTON_MIDDLE) {
                this.dragging = true;
                this.lastMouseX = event.x();
                this.lastMouseY = event.y();
                return true;
            }
            if (this.isOverToolbar(event.x(), event.y())) {
                return true;
            }
            if (event.button() == InputConstants.MOUSE_BUTTON_LEFT) {
                if (event.hasAltDown()) {
                    this.dragging = true;
                    this.lastMouseX = event.x();
                    this.lastMouseY = event.y();
                    return true;
                }
                this.startClaimDrag(event.x(), event.y(),
                        event.hasShiftDown()
                                ? WorldMapChunkClaimProvider.ClaimGesture.FORCE_LOAD
                                : WorldMapChunkClaimProvider.ClaimGesture.CLAIM);
                return true;
            }
            if (event.button() == InputConstants.MOUSE_BUTTON_RIGHT) {
                this.startClaimDrag(event.x(), event.y(),
                        event.hasShiftDown()
                                ? WorldMapChunkClaimProvider.ClaimGesture.UNFORCE_LOAD
                                : WorldMapChunkClaimProvider.ClaimGesture.UNCLAIM);
                return true;
            }
            return false;
        }
        if (event.button() == InputConstants.MOUSE_BUTTON_MIDDLE) {
            if (!this.isCurrentDimension()) {
                return true;
            }
            this.middleHeld = true;
            this.wheelOpened = false;
            this.middleHoldTicks = 0;
            this.middleWorldX = this.screenToWorldX(event.x());
            this.middleWorldZ = this.screenToWorldZ(event.x(), event.y());
            this.dragging = false;
            return true;
        }
        if (event.button() == InputConstants.MOUSE_BUTTON_RIGHT) {
            this.openContextMenu(event.x(), event.y());
            return true;
        }
        // 双击左键在地图位置创建路径点。
        if (event.button() == InputConstants.MOUSE_BUTTON_LEFT && doubleClick) {
            this.createWaypointAt(event.x(), event.y());
            this.dragging = false;
            return true;
        }
        if (event.button() == InputConstants.MOUSE_BUTTON_LEFT) {
            this.dragging = true;
            this.lastMouseX = event.x();
            this.lastMouseY = event.y();
            return true;
        }
        return false;
    }

    private void startClaimDrag(double screenX, double screenY,
            WorldMapChunkClaimProvider.ClaimGesture gesture) {
        this.dragging = false;
        this.middleHeld = false;
        this.claimSelection.clear();
        this.claimDragGesture = gesture;
        ChunkPos chunk = this.chunkAtScreen(screenX, screenY);
        if (chunk != null) {
            this.claimSelection.add(chunk);
            this.lastClaimChunk = chunk;
        } else {
            this.lastClaimChunk = null;
        }
    }

    private void commitClaimDrag() {
        WorldMapChunkClaimProvider.ClaimGesture gesture = this.claimDragGesture;
        Set<ChunkPos> snapshot = this.claimSelection.isEmpty()
                ? Set.of() : Set.copyOf(this.claimSelection);
        this.clearClaimDrag();
        if (gesture == null || snapshot.isEmpty()) {
            return;
        }
        WorldMapChunkClaimProvider provider = WorldMapClaimModeApi.activeProvider();
        if (provider != null) {
            provider.submit(this.viewedDimension, snapshot, gesture);
        }
    }

    /// 在地图位置打开创建路径点或删除路径点的菜单。
    private void openContextMenu(double screenX, double screenY) {
        this.dragging = false;
        Waypoint waypoint = this.findWaypointAt(screenX, screenY);
        List<ContextAction> actions = new ArrayList<>();
        BlockPos target = new BlockPos((int) Math.floor(this.screenToWorldX(screenX)),
                this.surfaceYAt(this.screenToWorldX(screenX), this.screenToWorldZ(screenX, screenY)),
                (int) Math.floor(this.screenToWorldZ(screenX, screenY)));
        if (waypoint == null) {
            actions.add(new ContextAction(Component.translatable(
                    "aleeve_atlas.screen.world_map.add_waypoint"),
                    () -> this.createWaypointAt(screenX, screenY)));
        } else {
            if (waypoint.shareable()) {
                actions.add(new ContextAction(Component.translatable(
                        "aleeve_atlas.screen.world_map.share_team"),
                        () -> ClientWaypoints.share(waypoint)));
            }
            target = waypoint.pos();
        }
        BlockPos teleportTarget = target;
        actions.add(new ContextAction(Component.translatable(
                "aleeve_atlas.screen.world_map.teleport"),
                () -> WaypointActions.teleport(this.viewedDimension, teleportTarget)));
        actions.add(new ContextAction(Component.translatable(
                "aleeve_atlas.screen.world_map.share_coordinates"),
                () -> WaypointActions.shareCoordinates(teleportTarget)));
        if (waypoint != null) {
            actions.add(new ContextAction(Component.translatable(
                    "aleeve_atlas.screen.world_map.delete_waypoint"),
                    () -> this.deleteWaypoint(waypoint)));
        }
        Minecraft minecraft = Minecraft.getInstance();
        if (minecraft.level != null) {
            ResourceKey<Level> dimension = this.viewedDimension;
            ChunkPos clickedChunk = ChunkPos.containing(target);
            List<TerritoryGroup> hitTerritories = AtlasTerritory.clientRegistry().hitAt(dimension, clickedChunk);
            WorldMapContextMenuEvent menuEvent = new WorldMapContextMenuEvent(
                    dimension, target, clickedChunk, hitTerritories);
            NeoForge.EVENT_BUS.post(menuEvent);
            for (WorldMapContextMenuEvent.Action extra : menuEvent.actions()) {
                actions.add(new ContextAction(extra.label(), extra.callback()));
            }
        }
        int menuHeight = actions.size() * CONTEXT_MENU_ROW_HEIGHT + 4;
        int left = Math.max(4, this.structures.width() + 4);
        int desiredWidth = CONTEXT_MENU_WIDTH;
        for (ContextAction action : actions) {
            desiredWidth = Math.max(desiredWidth, this.font.width(action.label()) + 16);
        }
        int menuWidth = Math.min(desiredWidth, this.width - left - 4);
        int menuX = (int) Math.max(left, Math.min(width - menuWidth - 4,
                this.mapAnimationX(screenX)));
        int menuY = (int) Math.max(4, Math.min(height - menuHeight - 4,
                this.mapAnimationY(screenY)));
        this.contextMenu = new ContextMenu(this.screenToWorldX(screenX),
                this.screenToWorldZ(screenX, screenY), menuX, menuY, menuWidth, actions);
    }

    private boolean contextMenuContains(double x, double y) {
        return this.contextMenu != null && x >= this.contextMenu.screenX()
                && x < this.contextMenu.screenX() + this.contextMenu.width()
                && y >= this.contextMenu.screenY()
                && y < this.contextMenu.screenY() + this.contextMenuHeight();
    }

    private int contextMenuHeight() {
        return this.contextMenu.actions().size() * CONTEXT_MENU_ROW_HEIGHT + 4;
    }

    private void executeContextMenu(double mouseY) {
        if (this.contextMenu == null) {
            return;
        }
        int index = (int) Math.floor((mouseY - this.contextMenu.screenY() - 2.0)
                / CONTEXT_MENU_ROW_HEIGHT);
        if (index >= 0 && index < this.contextMenu.actions().size()) {
            this.contextMenu.actions().get(index).action().run();
        }
        this.contextMenu = null;
    }

    private void deleteWaypoint(Waypoint waypoint) {
        boolean removed = ClientWaypoints.removeInDimension(waypoint);
        if (removed && AtlasClientConfigs.CONFIG.waypoint.sendPolicy
                == WaypointSendPolicy.AUTO_SYNC) {
            ClientWaypoints.shareDelete(waypoint);
        }
    }

    /// 命中地图上最近的启用路径点。
    private Waypoint findWaypointAt(double screenX, double screenY) {
        Minecraft minecraft = Minecraft.getInstance();
        if (minecraft.level == null) {
            return null;
        }
        Waypoint nearest = null;
        double nearestDistance = 12.0 * 12.0;
        for (Waypoint waypoint : ClientWaypoints.waypointsFor(this.viewedDimension)) {
            double x = width / 2.0
                    + (waypoint.pos().getX() + 0.5 - this.centerX)
                            * this.pixelsPerChunk;
            double y = this.mapToScreenY(waypoint.pos().getY() + 0.5, waypoint.pos().getZ() + 0.5);
            double distance = (x - screenX) * (x - screenX) + (y - screenY) * (y - screenY);
            if (distance <= nearestDistance) {
                nearest = waypoint;
                nearestDistance = distance;
            }
        }
        return nearest;
    }

    /// 在指定屏幕位置创建路径点编辑界面。
    private void createWaypointAt(double screenX, double screenY) {
        this.createWaypoint(this.screenToWorldX(screenX), this.screenToWorldZ(screenX, screenY));
    }

    private void createWaypoint(double worldX, double worldZ) {
        Minecraft minecraft = Minecraft.getInstance();
        if (minecraft.player == null || minecraft.level == null) {
            return;
        }
        int y = this.surfaceYAt(worldX, worldZ);
        BlockPos pos = new BlockPos((int) Math.floor(worldX), y, (int) Math.floor(worldZ));
        minecraft.gui.setScreen(new WaypointEditScreen(this, pos, this.viewedDimension));
    }

    /// 根据指定类型创建中键标点。
    void createWheelPing(MapPingData.PingIcon icon) {
        this.createPing(this.middleWorldX, this.middleWorldZ, icon);
    }

    /// WheelScreen 关闭后清理中键状态。
    void finishWheel() {
        this.wheelOpened = false;
        this.middleHeld = false;
        this.restoreWheelCursor();
        if (active == this && Minecraft.getInstance().gui.screen() != this) {
            active = null;
        }
    }

    private void rememberCursorAndCenter() {
        Minecraft minecraft = Minecraft.getInstance();
        var window = minecraft.getWindow();
        this.wheelCursorX = minecraft.mouseHandler.getScaledXPos(window)
                * window.getScreenWidth() / window.getGuiScaledWidth();
        this.wheelCursorY = minecraft.mouseHandler.getScaledYPos(window)
                * window.getScreenHeight() / window.getGuiScaledHeight();
        SDLMouse.SDL_WarpMouseInWindow(window.handle(), window.getScreenWidth() / 2.0F,
                window.getScreenHeight() / 2.0F);
    }

    private void restoreWheelCursor() {
        if (this.wheelCursorX == null || this.wheelCursorY == null) {
            return;
        }
        SDLMouse.SDL_WarpMouseInWindow(Minecraft.getInstance().getWindow().handle(),
                this.wheelCursorX.floatValue(), this.wheelCursorY.floatValue());
        this.wheelCursorX = null;
        this.wheelCursorY = null;
    }

    private void createPing(double worldX, double worldZ, MapPingData.PingIcon icon) {
        int y = this.surfaceYAt(worldX, worldZ);
        ClientPings.createLocal(new Vec3(worldX, y, worldZ), icon);
    }

    /// 由地图缓存推断地表高度；无数据时回退到当前视图参考高度。
    private int surfaceYAt(double worldX, double worldZ) {
        ChunkPos pos = new ChunkPos((int) Math.floor(worldX) >> 4, (int) Math.floor(worldZ) >> 4);
        var data = this.cache == null ? null : this.cache.peek(pos.x(), pos.z()).orElse(null);
        if (data == null) {
            return (int) Math.floor(this.referenceY);
        }
        int localX = (int) Math.floor(worldX) & 15;
        int localZ = (int) Math.floor(worldZ) & 15;
        if (data.stateAt(localX, localZ).state().isAir()) {
            return (int) Math.floor(this.referenceY);
        }
        return data.heightAt(localX, localZ);
    }

    @Override
    public boolean mouseReleased(MouseButtonEvent event) {
        if (Minecraft.getInstance().options.keyPlayerList.matchesMouse(event)) {
            this.playerListKeyHeld = false;
        }
        if (this.claimDragGesture != null) {
            boolean matchesButton = (this.claimDragGesture == WorldMapChunkClaimProvider.ClaimGesture.CLAIM
                    || this.claimDragGesture == WorldMapChunkClaimProvider.ClaimGesture.FORCE_LOAD)
                    ? event.button() == InputConstants.MOUSE_BUTTON_LEFT
                    : event.button() == InputConstants.MOUSE_BUTTON_RIGHT;
            if (matchesButton) {
                this.commitClaimDrag();
                return true;
            }
        }
        if (event.button() == InputConstants.MOUSE_BUTTON_MIDDLE && this.dragging) {
            this.dragging = false;
            return true;
        }
        if (this.structures.contains(event.x(), event.y())) {
            this.middleHeld = false;
            this.dragging = false;
            return true;
        }
        if (this.craftingHeld != null) { this.dragging = false; return true; }
        if (event.button() == InputConstants.MOUSE_BUTTON_MIDDLE && this.middleHeld) {
            this.middleHeld = false;
            if (!this.wheelOpened && this.isCurrentDimension() && this.middleHoldTicks < MIDDLE_HOLD_TICKS) {
                MapPingInput input = MinimapPingAPI.mapInput();
                if (input == null) {
                    this.createPing(this.middleWorldX, this.middleWorldZ, MapPingData.PingIcon.GENERAL);
                } else {
                    int y = this.surfaceYAt(this.middleWorldX, this.middleWorldZ);
                    input.ping(new Vec3(this.middleWorldX, y, this.middleWorldZ));
                }
            }
            return true;
        }
        if (super.mouseReleased(event)) {
            this.dragging = false;
            return true;
        }
        if (event.button() == InputConstants.MOUSE_BUTTON_LEFT) {
            this.dragging = false;
            return true;
        }
        return false;
    }

    @Override
    public boolean mouseDragged(MouseButtonEvent event, double dragX, double dragY) {
        if (this.structures.contains(event.x(), event.y()) && !this.dragging && this.claimDragGesture == null) {
            return true;
        }
        if (this.contextMenu != null) {
            this.contextMenu = null;
        }
        this.dimensionMenuOpen = false;
        if (this.wheelOpened || this.middleHeld) {
            return true;
        }
        if (this.claimDragGesture != null) {
            event = this.logicalMouseEvent(event);
            ChunkPos current = this.chunkAtScreen(event.x(), event.y());
            if (current != null) {
                if (this.lastClaimChunk == null) {
                    if (this.claimSelection.size() < MAX_CLAIM_DRAG_CHUNKS) {
                        this.claimSelection.add(current);
                    }
                } else {
                    for (ChunkPos step : ClaimBrushPath.lineBetween(this.lastClaimChunk, current)) {
                        if (this.claimSelection.size() >= MAX_CLAIM_DRAG_CHUNKS) {
                            break;
                        }
                        this.claimSelection.add(step);
                    }
                }
                this.lastClaimChunk = current;
            }
            return true;
        }
        if (this.dragging) {
            event = this.logicalMouseEvent(event);
            this.zoom.clearAnchor();
            // 事件携带的是从按下点起的总位移，因此用相邻事件差得到帧增量。
            this.centerX -= (event.x() - this.lastMouseX) / this.pixelsPerChunk;
            double dy = (event.y() - this.lastMouseY) / this.pixelsPerChunk;
            this.centerZ -= this.is25D() ? dy / dev.dubhe.map.iso.IsoProjection.SIN : dy;
            this.lastMouseX = event.x();
            this.lastMouseY = event.y();
            this.refreshCanvas();
            return true;
        }
        return super.mouseDragged(event, dragX, dragY);
    }

    @Override
    public boolean mouseScrolled(double mouseX, double mouseY, double scrollX, double scrollY) {
        if (this.structures.scroll(mouseX, mouseY, scrollY)) {
            return true;
        }
        double mapMouseX = this.logicalMouseX(mouseX);
        double mapMouseY = this.logicalMouseY(mouseY);
        this.contextMenu = null;
        this.dimensionMenuOpen = false;
        this.middleHeld = false;
        this.wheelOpened = false;
        if (scrollY != 0.0) {
            long now = System.nanoTime();
            boolean smooth = AtlasClientConfigs.CONFIG.map.smoothZoom;
            double factor = scrollY > 0 ? 1.25 : 0.8;
            WorldMapZoom.Camera camera = this.zoom.scroll(this.centerX, this.centerZ,
                    this.width, this.height, mapMouseX, this.is25D()
                            ? this.height * 0.5 + (mapMouseY - this.height * 0.5) / dev.dubhe.map.iso.IsoProjection.SIN
                            : mapMouseY, factor, smooth, now);
            this.centerX = camera.centerX();
            this.centerZ = camera.centerZ();
            this.pixelsPerChunk = camera.pixelsPerChunk();
            this.wasZoomAnimating = this.zoom.isAnimating();
            this.refreshCanvas();
            return true;
        }
        return super.mouseScrolled(mouseX, mouseY, scrollX, scrollY);
    }

    @Override
    public boolean keyPressed(KeyEvent event) {
        if (Minecraft.getInstance().options.keyPlayerList.matches(event)) {
            this.playerListKeyHeld = true;
        }
        // 保留雷达按住状态，阻止 Tab、Shift+Tab 和系统连发进入原版焦点导航。
        if (event.isCycleFocus() || event.shortcutKey() == '\t') {
            return true;
        }
        if (event.key() == InputConstants.KEY_ESCAPE && this.dimensionMenuOpen) {
            this.dimensionMenuOpen = false;
            return true;
        }
        if (event.key() == InputConstants.KEY_ESCAPE && this.structures.open()) {
            this.structures.toggle();
            return true;
        }
        if (this.craftingHeld != null && event.key() == InputConstants.KEY_ESCAPE) { this.finishCartography(); return true; }
        if (event.key() == InputConstants.KEY_ESCAPE && this.claimModeActive()) {
            this.setClaimMode(false);
            return true;
        }
        this.middleHeld = false;
        if (this.contextMenu != null || this.wheelOpened) {
            this.contextMenu = null;
            this.middleHeld = false;
            return true;
        }
        // ESC 与呼出键均可关闭世界地图。
        if (event.key() == InputConstants.KEY_ESCAPE
                || AtlasKeyMappings.OPEN_WORLD_MAP.matches(event)) {
            this.onClose();
            return true;
        }
        return super.keyPressed(event);
    }

    @Override
    public boolean keyReleased(KeyEvent event) {
        if (Minecraft.getInstance().options.keyPlayerList.matches(event)) {
            this.playerListKeyHeld = false;
        }
        return event.isCycleFocus() || event.shortcutKey() == '\t' || super.keyReleased(event);
    }

    /// 世界地图会接收界面按键事件，不能依赖仅在游戏内更新的 KeyMapping 状态。
    private boolean readPlayerListKeyHeld() {
        var key = this.minecraft.options.keyPlayerList.getKey();
        if (key.getType() == InputConstants.Type.KEYBOARD) {
            return key.getValue() >= 0 && key != InputConstants.UNKNOWN
                    && InputConstants.isKeyDown(key.getValue());
        }
        if (key.getType() == InputConstants.Type.MOUSE) {
            int button = key.getValue();
            return button >= 1 && button <= 32
                    && (SDLMouse.nSDL_GetMouseState(0L, 0L) & (1 << (button - 1))) != 0;
        }
        return this.playerListKeyHeld;
    }

    public boolean playerListKeyHeld() {
        return this.playerListKeyHeld;
    }

    @Override
    public void onClose() {
        this.playerListKeyHeld = false;
        this.contextMenu = null;
        this.dimensionMenuOpen = false;
        this.wheelOpened = false;
        this.middleHeld = false;
        Minecraft.getInstance().gui.setScreen(null);
    }

    @Override
    public boolean isPauseScreen() {
        return AtlasClientConfigs.CONFIG.worldMap.pauseGame;
    }

    private record ContextMenu(double worldX, double worldZ, int screenX, int screenY, int width,
            List<ContextAction> actions) {
    }

    private record ContextAction(Component label, Runnable action) {
    }

    private boolean isCurrentDimension() {
        Minecraft minecraft = Minecraft.getInstance();
        return minecraft.level != null && minecraft.level.dimension().equals(this.viewedDimension);
    }

    private List<ResourceKey<Level>> collectAvailableDimensions() {
        Minecraft minecraft = Minecraft.getInstance();
        ResourceKey<Level> current = minecraft.level == null ? null : minecraft.level.dimension();
        var serverLevels = minecraft.player != null && minecraft.player.connection != null
                ? minecraft.player.connection.levels() : List.<ResourceKey<Level>>of();
        ClientMapManager manager = AtlasClientMap.manager();
        var cachedDims = manager == null ? List.<ResourceKey<Level>>of() : manager.cachedDimensions();
        return WorldMapDimensions.collect(current, serverLevels,
                ClientPlayerPositions.knownDimensions(), cachedDims, ClientWaypoints.knownDimensions());
    }

    private void switchDimension(ResourceKey<Level> target) {
        if (target == null || target.equals(this.viewedDimension)) {
            this.dimensionMenuOpen = false;
            return;
        }
        this.rememberedCenters.put(this.viewedDimension, new double[] { this.centerX, this.centerZ });
        double[] next = WorldMapDimensions.scaledCenter(this.viewedDimension, target, this.centerX, this.centerZ);
        if (next == null) {
            next = this.rememberedCenters.get(target);
        }
        Minecraft minecraft = Minecraft.getInstance();
        if (next == null && minecraft.level != null && minecraft.level.dimension().equals(target)
                && minecraft.player != null) {
            next = new double[] { minecraft.player.getX(), minecraft.player.getZ() };
        }
        if (next == null) {
            Vec3 teammatePos = ClientPlayerPositions.firstTeammatePositionIn(target);
            if (teammatePos != null) {
                next = new double[] { teammatePos.x, teammatePos.z };
            }
        }
        if (next == null) {
            next = new double[] { 0.0, 0.0 };
        }
        this.viewedDimension = target;
        this.centerX = next[0];
        this.centerZ = next[1];
        this.zoom.clearAnchor();
        this.contextMenu = null;
        this.dimensionMenuOpen = false;
        this.craftingHeld = null;
        this.clearClaimDrag();
        this.middleHeld = false;
        this.dragging = false;
        this.importedHighlight = null;
        if (this.dimensionButton != null) {
            this.dimensionButton.setMessage(WorldMapDimensions.displayName(target));
            this.dimensionButton.setTooltip(this.dimensionButtonTooltip());
        }
        this.updateCartographyButtons();
        this.updateClaimModeButton();
        if (!this.isCurrentDimension() && AtlasSession.synchronizedMode()) {
            ClientMapSync.reportLocalDigestFor(target);
        }
        this.structures.update();
        this.refreshCanvas();
    }

    private int dimensionMenuHeight() {
        return this.availableDimensions.size() * CONTEXT_MENU_ROW_HEIGHT + 4;
    }

    private int dimensionMenuWidth() {
        int width = 88;
        for (ResourceKey<Level> dimension : this.availableDimensions) {
            width = Math.max(width, this.font.width(this.dimensionLabel(dimension)) + 16);
        }
        int maxWidth = this.dimensionButton == null ? this.width - 8 : this.dimensionButton.getX() - 8;
        return Math.min(width, Math.max(56, maxWidth));
    }

    private int dimensionMenuX() {
        int menuWidth = this.dimensionMenuWidth();
        if (this.dimensionButton == null) {
            return Math.max(4, this.width - menuWidth - WorldMapIconButton.TOOLBAR_RIGHT_INSET);
        }
        return Math.max(4, this.dimensionButton.getX() - menuWidth - 4);
    }

    private int dimensionMenuY() {
        int menuHeight = this.dimensionMenuHeight();
        int preferred = this.dimensionButton == null ? 28 : this.dimensionButton.getY();
        return Math.max(4, Math.min(preferred, this.height - menuHeight - 4));
    }

    private boolean dimensionMenuContains(double x, double y) {
        if (!this.dimensionMenuOpen || this.dimensionButton == null || this.availableDimensions.isEmpty()) {
            return false;
        }
        int menuX = this.dimensionMenuX();
        int menuY = this.dimensionMenuY();
        int menuWidth = this.dimensionMenuWidth();
        int menuHeight = this.dimensionMenuHeight();
        return x >= menuX && x < menuX + menuWidth && y >= menuY && y < menuY + menuHeight;
    }

    private Component dimensionLabel(ResourceKey<Level> dimension) {
        Minecraft minecraft = Minecraft.getInstance();
        var label = WorldMapDimensions.displayName(dimension).copy();
        if (minecraft.level != null && minecraft.level.dimension().equals(dimension)) {
            label.append(" ").append(Component.translatable("aleeve_atlas.screen.world_map.dimension_current"));
        }
        int teammates = ClientPlayerPositions.teammateCountIn(dimension);
        if (teammates > 0) {
            label.append(" ").append(Component.translatable(
                    "aleeve_atlas.screen.world_map.dimension_teammates", teammates));
        }
        return label;
    }

    private void drawDimensionMenu(GuiGraphicsExtractor graphics, int mouseX, int mouseY) {
        if (!this.dimensionMenuOpen || this.dimensionButton == null || this.availableDimensions.isEmpty()) {
            return;
        }
        int x = this.dimensionMenuX();
        int y = this.dimensionMenuY();
        int menuWidth = this.dimensionMenuWidth();
        int menuHeight = this.dimensionMenuHeight();
        graphics.fill(x, y, x + menuWidth, y + menuHeight, 0xF0181818);
        graphics.fill(x, y, x + menuWidth, y + 1, 0xFFAAAAAA);
        graphics.fill(x, y + menuHeight - 1, x + menuWidth, y + menuHeight, 0xFFAAAAAA);
        graphics.fill(x, y, x + 1, y + menuHeight, 0xFFAAAAAA);
        graphics.fill(x + menuWidth - 1, y, x + menuWidth, y + menuHeight, 0xFFAAAAAA);
        for (int index = 0; index < this.availableDimensions.size(); index++) {
            ResourceKey<Level> dimension = this.availableDimensions.get(index);
            int rowY = y + 2 + index * CONTEXT_MENU_ROW_HEIGHT;
            if (dimension.equals(this.viewedDimension)) {
                graphics.fill(x + 1, rowY, x + menuWidth - 1, rowY + CONTEXT_MENU_ROW_HEIGHT, 0x403399FF);
            } else if (mouseX >= x && mouseX < x + menuWidth
                    && mouseY >= rowY && mouseY < rowY + CONTEXT_MENU_ROW_HEIGHT) {
                graphics.fill(x + 1, rowY, x + menuWidth - 1, rowY + CONTEXT_MENU_ROW_HEIGHT, 0x40FFFFFF);
            }
            Component label = this.dimensionLabel(dimension);
            graphics.text(this.font, this.font.plainSubstrByWidth(label.getString(), menuWidth - 12),
                    x + 6, rowY + 6, 0xFFFFFFFF);
            if (mouseX >= x && mouseX < x + menuWidth
                    && mouseY >= rowY && mouseY < rowY + CONTEXT_MENU_ROW_HEIGHT
                    && this.font.width(label) > menuWidth - 12) {
                graphics.setTooltipForNextFrame(label, mouseX, mouseY);
            }
        }
    }

    /// 按当前视野中心重绘画布。
    private void refreshCanvas() {
        ClientMapManager manager = AtlasClientMap.manager();
        if (manager != null) {
            ClientMapManager.ViewCache view = manager.viewCacheFor(this.viewedDimension);
            if (!this.viewSlice.sameLayer(view.slice()) || this.cache != view.cache()) {
                var player = Minecraft.getInstance().player;
                this.referenceY = view.caveView() && this.isCurrentDimension() && player != null ? player.getY() : 64.0;
            }
            this.cache = view.cache();
            this.viewSlice = view.slice();
            this.caveView = view.caveView();
        }
        // 2.5D 只消费区块缓存。平移、缩放或采样时无需再生成一份隐藏的 2D 画布。
        if (manager != null && this.is25D()) {
            this.isoCache = this.caveView ? null : manager.isoCacheFor(this.viewedDimension);
            this.isoDimensionKey = dev.dubhe.map.storage.ServerKey.resolveMapCache(Minecraft.getInstance())
                    + "/" + this.viewedDimension.identifier();
            return;
        }
        this.isoCache = null;
        this.isoDimensionKey = null;
        if (!this.canvas.ready()) {
            this.canvas.register();
        }
        this.canvas.setCaveView(this.caveView, AtlasClientConfigs.CONFIG.caves.depthShading);
        this.canvas.setImportedDimension(this.viewedDimension == null ? null
                : this.viewedDimension.identifier().toString());
        boolean animating = this.zoom.isAnimating();
        this.canvas.updateViewport(this.centerX, this.centerZ, this.cache,
                AtlasClientConfigs.CONFIG.map.colorScheme,
                this.width, this.height, this.pixelsPerChunk,
                this.zoom.target(),
                this.zoom.targetCenterX(this.centerX, this.width),
                this.zoom.targetCenterZ(this.centerZ, this.height),
                animating);
    }
}
