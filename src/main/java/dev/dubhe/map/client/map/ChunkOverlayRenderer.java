package dev.dubhe.map.client.map;

import dev.dubhe.map.config.AtlasClientConfig;
import dev.dubhe.map.map.ChunkMapData;
import net.minecraft.client.gui.GuiGraphicsExtractor;
import net.minecraft.resources.ResourceKey;
import net.minecraft.world.level.Level;

/// 区块边界和史莱姆区块覆盖层。
public final class ChunkOverlayRenderer {
    private static final float WORLD_MAP_MIN_OVERLAY_PIXELS_PER_CHUNK = 0.8F;
    private static final float WORLD_MAP_MIN_FORCED_GRID_PIXELS_PER_CHUNK = 0.4F;
    private static final int GRID_COLOR = 0x50000000;
    private static final int SLIME_COLOR = 0x5044DD44;

    private ChunkOverlayRenderer() {
    }

    public static void renderOnWorldMap(GuiGraphicsExtractor graphics, AtlasClientConfig config,
            double centerX, double centerZ, float pixelsPerChunk, int width, int height) {
        renderOnWorldMap(graphics, config, Level.OVERWORLD, centerX, centerZ, pixelsPerChunk, width, height, false);
    }

    public static void renderOnWorldMap(GuiGraphicsExtractor graphics, AtlasClientConfig config,
            ResourceKey<Level> dimension, double centerX, double centerZ, float pixelsPerChunk,
            int width, int height) {
        renderOnWorldMap(graphics, config, dimension, centerX, centerZ, pixelsPerChunk, width, height, false);
    }

    /// 在世界地图绘制区块网格与史莱姆区块覆盖层；{@code forceChunkGrid} 为真时强制显示区块网格。
    public static void renderOnWorldMap(GuiGraphicsExtractor graphics, AtlasClientConfig config,
            ResourceKey<Level> dimension, double centerX, double centerZ, float pixelsPerChunk,
            int width, int height, boolean forceChunkGrid) {
        boolean showGrid = forceChunkGrid || config.map.showChunkGrid;
        boolean showSlime = config.map.showSlimeChunks && Level.OVERWORLD.equals(dimension);
        float minPixels = forceChunkGrid
                ? WORLD_MAP_MIN_FORCED_GRID_PIXELS_PER_CHUNK
                : WORLD_MAP_MIN_OVERLAY_PIXELS_PER_CHUNK;
        if (pixelsPerChunk < minPixels || (!showGrid && !showSlime)) {
            return;
        }
        Long seed = showSlime ? SlimeChunkTracker.currentSeed() : null;
        int minX = chunkAt(centerX - width / 2.0 / pixelsPerChunk);
        int maxX = chunkAt(centerX + width / 2.0 / pixelsPerChunk);
        int minZ = chunkAt(centerZ - height / 2.0 / pixelsPerChunk);
        int maxZ = chunkAt(centerZ + height / 2.0 / pixelsPerChunk);
        for (int chunkX = minX; chunkX <= maxX; chunkX++) {
            for (int chunkZ = minZ; chunkZ <= maxZ; chunkZ++) {
                double left = width / 2.0 + (chunkX * 16.0 - centerX) * pixelsPerChunk;
                double top = height / 2.0 + (chunkZ * 16.0 - centerZ) * pixelsPerChunk;
                drawCell(graphics, showGrid,
                        seed != null && SlimeChunkTracker.isSlimeChunk(seed, chunkX, chunkZ),
                        left, top, 16.0 * pixelsPerChunk, 16.0 * pixelsPerChunk,
                        false, 0.0, 0.0, 0.0);
            }
        }
    }

    public static void renderOnMinimap(GuiGraphicsExtractor graphics, AtlasClientConfig config,
            MinimapLayout layout, boolean circular) {
        if (layout.isometric() || (!config.map.showChunkGrid && !config.map.showSlimeChunks)) {
            return;
        }
        Long seed = config.map.showSlimeChunks ? SlimeChunkTracker.currentSeed() : null;
        double blocksToPixels = minimapBlocksToPixels(layout);
        int drawPixels = circular ? layout.size() : MinimapLayout.squareDrawSize(layout.size());
        // 方形地图扩大旋转覆盖范围；比例始终与地形、雷达共用连续的视野缩放。
        int range = (int) Math.ceil(drawPixels / blocksToPixels / 32.0) + 1;
        int centerChunkX = chunkAt(layout.centerWorldX());
        int centerChunkZ = chunkAt(layout.centerWorldZ());
        for (int chunkX = centerChunkX - range; chunkX <= centerChunkX + range; chunkX++) {
            for (int chunkZ = centerChunkZ - range; chunkZ <= centerChunkZ + range; chunkZ++) {
                double left = layout.worldToScreenX(chunkX * 16.0);
                double top = layout.worldToScreenZ(chunkZ * 16.0);
                drawCell(graphics, config.map.showChunkGrid,
                        seed != null && SlimeChunkTracker.isSlimeChunk(seed, chunkX, chunkZ),
                        left, top, 16.0 * blocksToPixels, 16.0 * blocksToPixels, circular,
                        layout.x() + layout.size() / 2.0, layout.y() + layout.size() / 2.0,
                        layout.contentRadius());
            }
        }
    }

    static double minimapBlocksToPixels(MinimapLayout layout) {
        return layout.size() / layout.coveredBlocks();
    }

    private static void drawCell(GuiGraphicsExtractor graphics, boolean grid, boolean slime,
            double x, double y, double width, double height, boolean circular,
            double centerX, double centerZ, double radius) {
        if (slime) {
            fill(graphics, x, y, width, height, SLIME_COLOR, circular, centerX, centerZ, radius);
        }
        if (grid) {
            fill(graphics, x, y, width, 1, GRID_COLOR, circular, centerX, centerZ, radius);
            fill(graphics, x, y, 1, height, GRID_COLOR, circular, centerX, centerZ, radius);
        }
    }

    private static void fill(GuiGraphicsExtractor graphics, double x, double y, double width, double height,
            int color, boolean circular, double centerX, double centerZ, double radius) {
        if (!circular) {
            fillRect(graphics, x, y, width, height, color);
            return;
        }
        double dx = Math.max(Math.abs(x - centerX), Math.abs(x + width - centerX));
        double dz = Math.max(Math.abs(y - centerZ), Math.abs(y + height - centerZ));
        if (dx * dx + dz * dz <= radius * radius) {
            fillRect(graphics, x, y, width, height, color);
            return;
        }
        // 裁剪只改变边缘；内部网格保留与地形一致的亚像素位置。
        for (double top = Math.max(y, centerZ - radius); top < Math.min(y + height, centerZ + radius);) {
            double bottom = Math.min(top + 1.0, Math.min(y + height, centerZ + radius));
            double dy = (top + bottom) * 0.5 - centerZ;
            double span = Math.sqrt(Math.max(0.0, radius * radius - dy * dy));
            double left = Math.max(x, centerX - span);
            double right = Math.min(x + width, centerX + span);
            if (right > left) fillRect(graphics, left, top, right - left, bottom - top, color);
            top = bottom;
        }
    }

    private static void fillRect(GuiGraphicsExtractor graphics, double x, double y, double width, double height, int color) {
        graphics.pose().pushMatrix();
        graphics.pose().translate((float) x, (float) y);
        graphics.pose().scale((float) width, (float) height);
        graphics.fill(0, 0, 1, 1, color);
        graphics.pose().popMatrix();
    }

    private static int chunkAt(double worldCoordinate) {
        return (int) Math.floor(worldCoordinate / ChunkMapData.SIZE);
    }
}
