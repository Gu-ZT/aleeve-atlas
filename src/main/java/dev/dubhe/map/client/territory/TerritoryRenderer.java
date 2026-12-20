package dev.dubhe.map.client.territory;

import dev.dubhe.map.api.territory.AtlasTerritory;
import dev.dubhe.map.api.territory.TerritoryGroup;
import dev.dubhe.map.client.map.MinimapLayout;
import dev.dubhe.map.config.AtlasClientConfig;
import dev.dubhe.map.config.AtlasClientConfigs;
import dev.dubhe.map.config.ConfigBounds;
import dev.dubhe.map.territory.TerritoryRegistry;
import dev.dubhe.map.territory.TerritoryRuns;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.GuiGraphicsExtractor;
import net.minecraft.resources.ResourceKey;
import net.minecraft.world.level.ChunkPos;
import net.minecraft.world.level.Level;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

/// 领地覆层渲染。
///
/// 使用与地图纹理一致的亚像素区块坐标系绘制合并后的二维矩形填充，
/// 仅在领地/非领地交界处描边（内部交界不画线），并按 `zOrder` 决定叠加顺序与边框归属。
public final class TerritoryRenderer {
    private static final int LABEL_COLOR = 0xFFFFFFFF;

    private TerritoryRenderer() {
    }

    /// 在小地图上绘制领地覆层（默认不画标签，可由配置开启）。
    public static void renderOnMinimap(GuiGraphicsExtractor graphics, MinimapLayout layout,
            boolean circular) {
        AtlasClientConfig config = AtlasClientConfigs.CONFIG;
        if (!config.territory.showOnMinimap) {
            return;
        }
        Minecraft minecraft = Minecraft.getInstance();
        if (minecraft.level == null || minecraft.player == null) {
            return;
        }
        ResourceKey<Level> dimension = minecraft.level.dimension();
        List<TerritoryGroup> groups = AtlasTerritory.clientRegistry().orderedForDimension(dimension);
        if (groups.isEmpty()) {
            return;
        }
        double blocksToPixels = layout.size() / layout.coveredBlocks();
        double halfDraw = (circular ? layout.size() : MinimapLayout.squareDrawSize(layout.size())) / 2.0;
        double worldHalf = halfDraw / blocksToPixels;
        int minChunkX = (int) Math.floor((layout.centerWorldX() - worldHalf) / 16.0) - 1;
        int maxChunkX = (int) Math.floor((layout.centerWorldX() + worldHalf) / 16.0) + 1;
        int minChunkZ = (int) Math.floor((layout.centerWorldZ() - worldHalf) / 16.0) - 1;
        int maxChunkZ = (int) Math.floor((layout.centerWorldZ() + worldHalf) / 16.0) + 1;
        int refChunkX = Math.floorDiv((int) Math.floor(layout.centerWorldX()), 16);
        int refChunkZ = Math.floorDiv((int) Math.floor(layout.centerWorldZ()), 16);
        float originX = (float) layout.worldToScreenX(refChunkX * 16.0);
        float originZ = (float) layout.worldToScreenZ(refChunkZ * 16.0);
        float chunkScale = (float) (16.0 * blocksToPixels);
        // 各区块的最高 zOrder：重叠区块的边框只由最高优先级领地绘制。
        Map<ChunkPos, Integer> topZOrder = topZOrderByChunk(groups);
        for (TerritoryGroup group : groups) {
            renderGroup(graphics, group, dimension, topZOrder,
                    minChunkX, maxChunkX, minChunkZ, maxChunkZ,
                    refChunkX, refChunkZ, originX, originZ, chunkScale, circular, layout);
        }
    }

    /// 单个领地的覆层绘制。
    ///
    /// 方形小地图与圆形内部矩形共用同一区块空间矩阵，保证相邻矩形顶点完全一致、无接缝；
    /// 跨圆形边界的矩形使用亚像素行段裁剪，避免角部溢出圆形边界。
    private static void renderGroup(GuiGraphicsExtractor graphics, TerritoryGroup group,
            ResourceKey<Level> dimension, Map<ChunkPos, Integer> topZOrder,
            int minChunkX, int maxChunkX, int minChunkZ, int maxChunkZ,
            int refChunkX, int refChunkZ, float originX, float originZ, float chunkScale,
            boolean circular, MinimapLayout layout) {
        if (!group.dimension().equals(dimension)) {
            return;
        }
        Set<ChunkPos> chunks = group.chunks();
        int fill = withOpacity(group.themeColorRgb(), group.fillOpacity());
        int border = group.borderStyle().colorArgb();
        double borderWidth = Math.max(1.0, group.borderStyle().width());
        boolean dashed = group.borderStyle().dashed();
        double centerX = layout.x() + layout.size() / 2.0;
        double centerZ = layout.y() + layout.size() / 2.0;
        double radius = layout.size() / 2.0 - MinimapLayout.CLIP_INSET;

        List<TerritoryRuns.Rect> rects = TerritoryRuns.rects(chunks);
        if (!circular) {
            graphics.pose().pushMatrix();
            graphics.pose().translate(originX, originZ);
            graphics.pose().scale(chunkScale, chunkScale);
            for (TerritoryRuns.Rect rect : rects) {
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
        } else {
            List<int[]> insideRects = new ArrayList<>();
            for (TerritoryRuns.Rect rect : rects) {
                if (rect.endX() < minChunkX || rect.startX() > maxChunkX
                        || rect.endZ() < minChunkZ || rect.startZ() > maxChunkZ) {
                    continue;
                }
                int sx = Math.max(rect.startX(), minChunkX);
                int ex = Math.min(rect.endX(), maxChunkX);
                int sz = Math.max(rect.startZ(), minChunkZ);
                int ez = Math.min(rect.endZ(), maxChunkZ);
                double left = originX + (double) chunkScale * (sx - refChunkX);
                double right = originX + (double) chunkScale * (ex + 1 - refChunkX);
                double top = originZ + (double) chunkScale * (sz - refChunkZ);
                double bottom = originZ + (double) chunkScale * (ez + 1 - refChunkZ);
                double maxDx = Math.max(Math.abs(left - centerX), Math.abs(right - centerX));
                double maxDz = Math.max(Math.abs(top - centerZ), Math.abs(bottom - centerZ));
                if (maxDx * maxDx + maxDz * maxDz <= radius * radius) {
                    insideRects.add(new int[] { sx - refChunkX, sz - refChunkZ,
                            ex - refChunkX + 1, ez - refChunkZ + 1 });
                } else {
                    for (CircleClip.FloatBand band : CircleClip.clipRect(
                            left, top, right, bottom, centerX, centerZ, radius)) {
                        fillRect(graphics, band.left(), band.top(),
                                band.right() - band.left(), band.bottom() - band.top(), fill);
                    }
                }
            }
            if (!insideRects.isEmpty()) {
                graphics.pose().pushMatrix();
                graphics.pose().translate(originX, originZ);
                graphics.pose().scale(chunkScale, chunkScale);
                for (int[] rect : insideRects) {
                    graphics.fill(rect[0], rect[1], rect[2], rect[3], fill);
                }
                graphics.pose().popMatrix();
            }
        }
        // 边框：仅在与非本领地区块交界处绘制，保持与填充相同的亚像素边界。
        for (ChunkPos chunk : chunks) {
            if (chunk.x() < minChunkX || chunk.x() > maxChunkX
                    || chunk.z() < minChunkZ || chunk.z() > maxChunkZ) {
                continue;
            }
            // 被更高优先级领地覆盖的区块不绘制本层边框。
            Integer topOrder = topZOrder.get(chunk);
            if (topOrder != null && topOrder > group.zOrder()) {
                continue;
            }
            double left = originX + (double) chunkScale * (chunk.x() - refChunkX);
            double right = originX + (double) chunkScale * (chunk.x() + 1 - refChunkX);
            double top = originZ + (double) chunkScale * (chunk.z() - refChunkZ);
            double bottom = originZ + (double) chunkScale * (chunk.z() + 1 - refChunkZ);
            double sizeX = right - left;
            double sizeZ = bottom - top;
            double bw = Math.min(borderWidth, Math.min(sizeX, sizeZ));
            if (!chunks.contains(new ChunkPos(chunk.x(), chunk.z() - 1))) {
                borderSegment(graphics, left, top, sizeX, bw, border, circular, layout,
                        dashed, true);
            }
            if (!chunks.contains(new ChunkPos(chunk.x(), chunk.z() + 1))) {
                borderSegment(graphics, left, bottom - bw, sizeX, bw, border,
                        circular, layout, dashed, true);
            }
            if (!chunks.contains(new ChunkPos(chunk.x() - 1, chunk.z()))) {
                borderSegment(graphics, left, top, bw, sizeZ, border, circular, layout,
                        dashed, false);
            }
            if (!chunks.contains(new ChunkPos(chunk.x() + 1, chunk.z()))) {
                borderSegment(graphics, right - bw, top, bw, sizeZ, border,
                        circular, layout, dashed, false);
            }
            // 仅通过顶点连接的对角区块补齐共享角点，保持外框连续。
            for (int dz = -1; dz <= 1; dz += 2) {
                double[] connector = diagonalConnector(chunks, chunk, dz, left, top, right, bottom, bw);
                if (connector != null) {
                    fillClipped(graphics, connector[0], connector[1], connector[2], connector[3],
                            border, circular, layout);
                }
            }
        }
    }

    /// 计算对角共享角点的补角矩形；存在正交桥接或目标区块时返回 null。
    static int[] diagonalConnector(Set<ChunkPos> chunks, ChunkPos chunk, int dz,
            int x, int y, int size, int borderWidth) {
        ChunkPos diagonal = new ChunkPos(chunk.x() + 1, chunk.z() + dz);
        if (!chunks.contains(diagonal)
                || chunks.contains(new ChunkPos(chunk.x() + 1, chunk.z()))
                || chunks.contains(new ChunkPos(chunk.x(), chunk.z() + dz))) {
            return null;
        }
        int half = Math.max(1, borderWidth) / 2;
        int cornerX = x + size - half;
        int cornerY = (dz > 0 ? y + size : y) - half;
        return new int[] { cornerX, cornerY, Math.max(1, borderWidth), Math.max(1, borderWidth) };
    }

    /// 亚像素精度的对角共享角点补角矩形。
    static double[] diagonalConnector(Set<ChunkPos> chunks, ChunkPos chunk, int dz,
            double left, double top, double right, double bottom, double borderWidth) {
        ChunkPos diagonal = new ChunkPos(chunk.x() + 1, chunk.z() + dz);
        if (!chunks.contains(diagonal)
                || chunks.contains(new ChunkPos(chunk.x() + 1, chunk.z()))
                || chunks.contains(new ChunkPos(chunk.x(), chunk.z() + dz))) {
            return null;
        }
        double size = Math.max(0.0, borderWidth);
        double half = size / 2.0;
        double cornerX = right - half;
        double cornerY = (dz > 0 ? bottom : top) - half;
        return new double[] { cornerX, cornerY, size, size };
    }

    /// 统计每个区块命中的最高 `zOrder`。
    private static Map<ChunkPos, Integer> topZOrderByChunk(List<TerritoryGroup> groups) {
        Map<ChunkPos, Integer> top = new HashMap<>();
        for (TerritoryGroup group : groups) {
            for (ChunkPos chunk : group.chunks()) {
                top.merge(chunk, group.zOrder(), Math::max);
            }
        }
        return top;
    }

    /// 绘制一段领地边框；虚线样式下按固定节距间隔填充。
    ///
    /// @param horizontal 该段是否沿 X 轴延伸
    private static void borderSegment(GuiGraphicsExtractor graphics, double x, double y, double width, double height,
            int color, boolean circular, MinimapLayout layout, boolean dashed,
            boolean horizontal) {
        if (!dashed) {
            fillClipped(graphics, x, y, width, height, color, circular, layout);
            return;
        }
        double length = horizontal ? width : height;
        for (double offset = 0.0; offset < length; offset += DashSegments.PERIOD) {
            double dashLength = Math.min(DashSegments.LENGTH, length - offset);
            if (horizontal) {
                fillClipped(graphics, x + offset, y, dashLength, height, color, circular, layout);
            } else {
                fillClipped(graphics, x, y + offset, width, dashLength, color, circular, layout);
            }
        }
    }

    /// 按圆形边界裁剪的亚像素矩形填充：方形模式直接提交，圆形模式按行段求交填充。
    private static void fillClipped(GuiGraphicsExtractor graphics, double x, double y, double width, double height,
            int color, boolean circular, MinimapLayout layout) {
        if (width <= 0.0 || height <= 0.0) {
            return;
        }
        if (!circular) {
            // 方形由外层裁剪区在地图旋转后裁切，保留旋转进入视野的边缘区块。
            fillRect(graphics, x, y, width, height, color);
            return;
        }
        double centerX = layout.x() + layout.size() / 2.0;
        double centerZ = layout.y() + layout.size() / 2.0;
        double radius = layout.size() / 2.0 - MinimapLayout.CLIP_INSET;
        for (CircleClip.FloatBand band : CircleClip.clipRect(x, y, x + width, y + height,
                centerX, centerZ, radius)) {
            fillRect(graphics, band.left(), band.top(),
                    band.right() - band.left(), band.bottom() - band.top(), color);
        }
    }

    private static void fillRect(GuiGraphicsExtractor graphics, double x, double y, double width, double height,
            int color) {
        if (width <= 0.0 || height <= 0.0) {
            return;
        }
        graphics.pose().pushMatrix();
        graphics.pose().translate((float) x, (float) y);
        graphics.pose().scale((float) width, (float) height);
        graphics.fill(0, 0, 1, 1, color);
        graphics.pose().popMatrix();
    }

    /// 各连通分量的名称标签。
    public static void renderLabelsOnMinimap(GuiGraphicsExtractor graphics, MinimapLayout layout,
            boolean circular, double rotationDegrees) {
        AtlasClientConfig config = AtlasClientConfigs.CONFIG;
        if (!config.territory.showOnMinimap || !config.territory.showLabelOnMinimap) {
            return;
        }
        Minecraft minecraft = Minecraft.getInstance();
        if (minecraft.level == null) {
            return;
        }
        TerritoryRegistry registry = AtlasTerritory.clientRegistry();
        for (TerritoryGroup group : registry.orderedForDimension(minecraft.level.dimension())) {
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
                double worldX = (component.anchor().x() << 4) + 8.0;
                double worldZ = (component.anchor().z() << 4) + 8.0;
                double[] rotated = layout.rotatedScreenPoint(worldX, worldZ, rotationDegrees);
                double screenX = rotated[0];
                double screenZ = rotated[1];
                double halfWidth = textWidth / 2.0;
                double halfHeight = minecraft.font.lineHeight / 2.0;
                double centerX = layout.x() + layout.size() / 2.0;
                double centerZ = layout.y() + layout.size() / 2.0;
                if (circular) {
                    double halfDiagonal = Math.hypot(halfWidth, halfHeight);
                    double dx = screenX - centerX;
                    double dz = screenZ - centerZ;
                    if (Math.hypot(dx, dz) + halfDiagonal
                            > layout.size() / 2.0 - MinimapLayout.CLIP_INSET) {
                        continue;
                    }
                } else if (screenX - halfWidth < layout.x() + MinimapLayout.CLIP_INSET
                        || screenX + halfWidth > layout.x() + layout.size()
                                - MinimapLayout.CLIP_INSET
                        || screenZ - halfHeight < layout.y() + MinimapLayout.CLIP_INSET
                        || screenZ + halfHeight > layout.y() + layout.size()
                                - MinimapLayout.CLIP_INSET) {
                    continue;
                }
                graphics.text(minecraft.font, group.displayName(),
                        (int) Math.round(screenX) - textWidth / 2,
                        (int) Math.round(screenZ) - 4, LABEL_COLOR, true);
            }
        }
    }

    /// 主题色 + 填充透明度。
    private static int withOpacity(int rgb, float opacity) {
        int alpha = Math.round(ConfigBounds.clamp(opacity, 0.0F, 1.0F) * 255.0F);
        return (alpha << 24) | (rgb & 0xFFFFFF);
    }
}
