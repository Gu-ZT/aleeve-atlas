package dev.dubhe.map.map;

import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.core.Holder;
import net.minecraft.core.SectionPos;
import net.minecraft.tags.BlockTags;
import net.minecraft.world.level.BlockGetter;
import net.minecraft.world.level.ChunkPos;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.biome.Biome;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.GlowLichenBlock;
import net.minecraft.world.level.block.HangingRootsBlock;
import net.minecraft.world.level.block.BushBlock;
import net.minecraft.world.level.block.VineBlock;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.chunk.LevelChunk;
import net.minecraft.world.level.material.FluidState;
import net.minecraft.world.level.material.MapColor;

/// 区块采样器：把客户端已加载区块转换为方块状态色板。
///
/// 每列自顶向下寻找具有地图色的方块，并保存重算配色所需的高度、流体和群系信息。
public final class ChunkMapSampler {
    private ChunkMapSampler() {
    }

    /// 忽略可替换的地面与附着植株（如草、高草、蕨、藤蔓、枯叶堆等），避免遮挡实际地表并产生虚假高度阴影。
    /// 流体与积雪虽在原版中也属于 replaceable，但不属于植株，必须保留。
    public static boolean isIgnoredReplaceablePlant(BlockState state) {
        if (state.isAir() || !state.getFluidState().isEmpty()) {
            return false;
        }
        if (!state.canBeReplaced() && !state.is(BlockTags.REPLACEABLE)) {
            return false;
        }
        Block block = state.getBlock();
        return block instanceof BushBlock
                || block instanceof VineBlock
                || block instanceof HangingRootsBlock
                || block instanceof GlowLichenBlock;
    }

    /// 采样一个已加载区块；区块未加载时返回 {@code null}。
    public static ChunkMapData sample(Level level, ChunkPos pos) {
        return sample(level, pos, MapSlice.SURFACE);
    }

    /// 按指定起始高度采样。
    ///
    /// 分层洞穴限制扫描深度；完整洞穴跳过每一列最外层的顶棚，适用于下界。
    public static ChunkMapData sample(Level level, ChunkPos pos, MapSlice slice) {
        return sample(level, pos, slice, Integer.MAX_VALUE);
    }

    public static ChunkMapData sample(Level level, ChunkPos pos, MapSlice slice, int focus) {
        LevelChunk chunk = level.getChunkSource().getChunkNow(pos.x, pos.z);
        if (chunk == null) {
            return null;
        }
        ChunkMapData data = new ChunkMapData(pos.x, pos.z);
        data.setSlice(slice);
        data.setCaveFocus(focus);
        int minY = slice.scanBottom(level.getMinBuildHeight());
        // 跳过整段空气，保留最高非空区段上方一格，供洞穴模式识别露天列。
        int airSection = chunk.getSectionYFromSectionIndex(chunk.getHighestFilledSectionIndex() + 1);
        int topY = Math.min(slice.scanTop(level.getMaxBuildHeight()), SectionPos.sectionToBlockCoord(airSection));
        int baseX = pos.getMinBlockX();
        int baseZ = pos.getMinBlockZ();
        BlockPos.MutableBlockPos cursor = new BlockPos.MutableBlockPos();

        for (int localX = 0; localX < ChunkMapData.SIZE; localX++) {
            for (int localZ = 0; localZ < ChunkMapData.SIZE; localZ++) {
                int worldX = baseX + localX;
                int worldZ = baseZ + localZ;
                int surfaceY = minY;
                ChunkMapData.PixelState pixel = ChunkMapData.PixelState.EMPTY;
                CaveColumn column = new CaveColumn(slice);
                boolean checkOpening = slice.fullCave() && focus >= minY && focus < topY;
                for (int y = topY; y >= minY; y--) {
                    cursor.set(worldX, y, worldZ);
                    BlockState state = chunk.getBlockState(cursor);
                    if (!column.visible(state) || isIgnoredReplaceablePlant(state)) {
                        continue;
                    }
                    if (checkOpening && y > focus) {
                        checkOpening = false;
                        // 完整洞穴仍从外层顶棚开始。若同一列存在玩家所在的通道，就从该开口继续向下找地板。
                        if (openAt(chunk, cursor, focus)) {
                            y = focus + 1;
                            continue;
                        }
                        cursor.setY(y);
                    }
                    FluidState fluid = state.getFluidState();
                    MapColor mapColor = state.getMapColor(level, cursor);
                    MapTranslucency material = fluid.isEmpty() ? MapTranslucency.of(state) : null;
                    if (fluid.isEmpty() && mapColor == MapColor.NONE && material == null) continue;
                    surfaceY = y;
                    Holder<Biome> biome = level.getBiome(cursor);
                    String biomeId = biome.unwrapKey()
                            .map(key -> key.location().toString())
                            .orElseThrow(() -> new IllegalStateException("Unregistered map biome"));
                    if (material != null) {
                        pixel = translucentPixel(chunk, level, cursor, minY, state, mapColor, biomeId);
                    } else if (!fluid.isEmpty()) {
                        MapColor vanillaColor = correctStateForFluidBlock(level, state, cursor).getMapColor(level, cursor);
                        int depth = countFluidDepth(chunk, cursor, y, level.getMinBuildHeight());
                        BlockState ground = chunk.getBlockState(cursor);
                        pixel = new ChunkMapData.PixelState(state, mapColor, vanillaColor,
                                ground, ground.getMapColor(level, cursor), biomeId, depth);
                    } else {
                        pixel = new ChunkMapData.PixelState(state, mapColor, mapColor,
                                Blocks.AIR.defaultBlockState(), MapColor.NONE, biomeId, 0);
                    }
                    break;
                }
                data.setPixel(localX, localZ, pixel, surfaceY);
                if (slice.cave() && pixel != ChunkMapData.PixelState.EMPTY) {
                    cursor.set(worldX, surfaceY, worldZ);
                    caveProfile(data, localX, localZ, chunk, cursor, minY, topY);
                }
            }
        }
        return data.refreshLighting(level);
    }

    static boolean openAt(BlockGetter chunk, BlockPos.MutableBlockPos cursor, int focus) {
        BlockState feet = chunk.getBlockState(cursor.setY(focus));
        BlockState head = chunk.getBlockState(cursor.setY(focus + 1));
        return !CaveMode.isRoof(feet) && !CaveMode.isRoof(head);
    }

    /// 只记录衬底厚度，不读取未暴露岩层的材质。悬桥、台阶和矿井不会长出直通深渊的柱子。
    /// 火把等无地图色的光源保存在地板上，既不吞掉可通行面，也不穿过实体顶棚采到楼上灯具。
    static void caveProfile(ChunkMapData data, int x, int z, BlockGetter chunk,
            BlockPos.MutableBlockPos cursor, int minY, int topY) {
        int y = cursor.getY();
        int thickness = 0;
        if (chunk.getBlockState(cursor).isSolidRender(chunk, cursor)) {
            while (thickness < 3 && y - thickness > minY
                    && chunk.getBlockState(cursor.setY(y - thickness - 1)).isSolidRender(chunk, cursor)) thickness++;
        }
        BlockState lamp = Blocks.AIR.defaultBlockState();
        for (int dy = 1; dy <= 3 && y + dy <= topY; dy++) {
            BlockState state = chunk.getBlockState(cursor.setY(y + dy));
            if (CaveMode.isRoof(state)) break;
            if (state.getLightEmission() > lamp.getLightEmission()) lamp = state;
        }
        data.setCaveProfile(x, z, thickness, lamp);
    }

    /// 2D 色板只保留一层覆盖物和一层底色。玻璃下的空气不增厚，扫描不越过当前洞穴层。
    static ChunkMapData.PixelState translucentPixel(BlockGetter chunk, BlockGetter level,
            BlockPos.MutableBlockPos cursor, int minY, BlockState state, MapColor color, String biomeId) {
        int depth = 1;
        int top = cursor.getY();
        int bottom = Math.max(minY, top - 24);
        for (int y = top - 1; y >= bottom; y--) {
            cursor.setY(y);
            BlockState below = chunk.getBlockState(cursor);
            if (below.isAir() || isIgnoredReplaceablePlant(below)) continue;
            if (below.getBlock() == state.getBlock() && below.getFluidState().isEmpty()) {
                depth++;
                if (depth == MapTranslucency.MAX_DISTANCE) break;
                continue;
            }
            MapColor ground = below.getMapColor(level, cursor);
            if (ground == MapColor.NONE) continue;
            return new ChunkMapData.PixelState(state, color, color == MapColor.NONE ? ground : color,
                    below, ground, biomeId, depth);
        }
        return new ChunkMapData.PixelState(state, color, color, Blocks.AIR.defaultBlockState(),
                MapColor.NONE, biomeId, depth);
    }

    /// 与原版 `MapItem.getCorrectStateForFluidBlock` 一致，选择流体的地图状态。
    private static BlockState correctStateForFluidBlock(Level level, BlockState state,
            BlockPos.MutableBlockPos cursor) {
        FluidState fluid = state.getFluidState();
        return !fluid.isEmpty() && !state.isFaceSturdy(level, cursor, Direction.UP)
                ? fluid.createLegacyBlock() : state;
    }

    private static int countFluidDepth(LevelChunk chunk, BlockPos.MutableBlockPos cursor,
            int startY, int minY) {
        int depth = 0;
        for (int y = startY; y >= minY && depth < 64; y--) {
            cursor.set(cursor.getX(), y, cursor.getZ());
            if (chunk.getBlockState(cursor).getFluidState().isEmpty()) {
                break;
            }
            depth++;
        }
        return depth;
    }
}
