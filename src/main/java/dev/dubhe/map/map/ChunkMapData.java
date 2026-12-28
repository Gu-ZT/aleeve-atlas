package dev.dubhe.map.map;

import dev.dubhe.map.util.NbtValues;
import dev.dubhe.map.config.MapColorScheme;
import net.minecraft.core.BlockPos;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.nbt.ListTag;
import net.minecraft.nbt.NbtUtils;
import net.minecraft.nbt.Tag;
import net.minecraft.world.level.ChunkPos;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.LightLayer;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.block.state.properties.BlockStateProperties;
import net.minecraft.world.level.block.state.properties.DoubleBlockHalf;
import net.minecraft.world.level.material.MapColor;
import org.jspecify.annotations.Nullable;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.List;

/// 单个区块的地图采样数据。
///
/// 像素保存色板索引和地表高度；色板记录方块状态及重算配色所需的元数据。
public final class ChunkMapData {
    public static final int SIZE = 16;
    public static final int PIXELS = SIZE * SIZE;
    private static final int FORMAT = 1;

    private final int chunkX;
    private final int chunkZ;
    private final List<PixelState> palette;
    private final int[] stateIndices;
    private final int[] heights;
    private byte @Nullable [] blockLight;
    // 洞穴薄壳。低两位为地板下连续实心厚度，4..7 为天光，8 位以上为近地灯具色板索引。
    private int @Nullable [] caveProfile;
    private volatile int @Nullable [] vanillaColors;
    private @Nullable ChunkMapData grassFallback;
    private long version;
    private MapSlice slice = MapSlice.SURFACE;
    private int caveFocus = Integer.MAX_VALUE;

    public MapSlice slice() { return this.slice; }
    public void setSlice(MapSlice slice) { this.slice = slice; }
    public int caveFocus() { return this.caveFocus; }
    void setCaveFocus(int y) { this.caveFocus = y; }

    public boolean needsGrassResample() {
        return this.grassFallback != null;
    }

    ChunkMapData renderView() {
        return this.grassFallback == null ? this : this.grassFallback;
    }

    public ChunkMapData(int chunkX, int chunkZ) {
        this(chunkX, chunkZ, new ArrayList<>(), new int[PIXELS], new int[PIXELS], 0L);
        this.palette.add(PixelState.EMPTY);
    }

    private ChunkMapData(int chunkX, int chunkZ, List<PixelState> palette,
            int[] stateIndices, int[] heights, long version) {
        this.chunkX = chunkX;
        this.chunkZ = chunkZ;
        this.palette = palette;
        this.stateIndices = stateIndices;
        this.heights = heights;
        this.version = version;
    }

    public int chunkX() {
        return this.chunkX;
    }

    public int chunkZ() {
        return this.chunkZ;
    }

    public long version() {
        return this.version;
    }

    public void setVersion(long version) {
        this.version = version;
    }

    /// 默认按原版配色解析当前像素；其它配色由渲染器显式指定。
    public int colorAt(int localX, int localZ) {
        return ChunkColorizer.colorAt(this, localX, localZ, MapColorScheme.VANILLA,
                null, null, 0);
    }

    public PixelState stateAt(int localX, int localZ) {
        return this.palette.get(this.stateIndices[localZ * SIZE + localX]);
    }

    int paletteIndexAt(int index) {
        return this.stateIndices[index];
    }

    /// 只有实际绘制 2D 原版配色时才生成，按色板项复用，避免每个像素都重新混色。
    int vanillaColorAt(int x, int z, MapColor.Brightness brightness) {
        int[] colors = this.vanillaColors;
        if (colors == null) {
            colors = ChunkColorizer.vanillaPalette(this.palette);
            this.vanillaColors = colors;
        }
        return colors[this.stateIndices[z * SIZE + x] * 4 + brightness.id];
    }

    public int[] heights() {
        return this.heights;
    }

    public int heightAt(int localX, int localZ) {
        return this.heights[localZ * SIZE + localX];
    }

    public int blockLightAt(int x, int z) {
        return this.blockLight == null ? 0 : this.blockLight[z * SIZE + x] & 15;
    }

    public boolean sameCaveView(ChunkMapData other, boolean shadeDepth) {
        if (this.isEmpty() && other.isEmpty()) return true;
        return this.caveFocus == other.caveFocus && this.slice.topY() == other.slice.topY()
                && (!shadeDepth || this.slice.depth() == other.slice.depth())
                && this.palette.equals(other.palette)
                && Arrays.equals(this.stateIndices, other.stateIndices) && Arrays.equals(this.heights, other.heights)
                && Arrays.equals(this.blockLight, other.blockLight) && Arrays.equals(this.caveProfile, other.caveProfile);
    }

    void setCaveProfile(int x, int z, int thickness, BlockState lamp) {
        if (this.caveProfile == null) this.caveProfile = new int[PIXELS];
        int index = lamp.isAir() ? 0 : this.paletteIndex(PixelState.of(lamp));
        this.caveProfile[z * SIZE + x] = (index << 8) | thickness;
    }

    public int caveThickness(int x, int z) {
        return this.caveProfile == null ? 0 : this.caveProfile[z * SIZE + x] & 3;
    }

    public int caveSky(int x, int z) {
        return this.caveProfile == null ? 0 : (this.caveProfile[z * SIZE + x] >> 4) & 15;
    }

    public BlockState caveLamp(int x, int z) {
        int id = this.caveProfile == null ? 0 : this.caveProfile[z * SIZE + x] >>> 8;
        return id == 0 ? Blocks.AIR.defaultBlockState() : this.palette.get(id).state();
    }

    /// 只在有光的区块分配亮度数组。光照包可能晚于地形到达，更新时保留原地表和洞穴切片。
    public ChunkMapData refreshLighting(Level level) {
        var source = level.getLightEngine().getLayerListener(LightLayer.BLOCK);
        var sky = level.getLightEngine().getLayerListener(LightLayer.SKY);
        int[] profile = this.caveProfile == null ? null : this.caveProfile.clone();
        BlockPos.MutableBlockPos pos = new BlockPos.MutableBlockPos();
        byte[] values = null;
        for (int i = 0; i < PIXELS; i++) {
            if (this.stateIndices[i] == 0) continue;
            int y = this.heights[i];
            pos.set((this.chunkX << 4) + (i & 15), y + 1, (this.chunkZ << 4) + (i >> 4));
            int light = source.getLightValue(pos);
            if (profile != null) profile[i] = (profile[i] & ~0xF0) | (sky.getLightValue(pos) << 4);
            var state = this.palette.get(this.stateIndices[i]).state();
            pos.setY(y);
            if (!state.isSolidRender(level, pos) || state.getLightEmission() > 0) {
                light = Math.max(light, source.getLightValue(pos));
            }
            if (light > 0) {
                if (values == null) values = new byte[PIXELS];
                values[i] = (byte) light;
            }
        }
        if (Arrays.equals(values, this.blockLight) && Arrays.equals(profile, this.caveProfile)) return this;
        ChunkMapData copy = new ChunkMapData(this.chunkX, this.chunkZ, this.palette,
                this.stateIndices, this.heights, this.version);
        copy.slice = this.slice;
        copy.caveFocus = this.caveFocus;
        copy.vanillaColors = this.vanillaColors;
        copy.blockLight = values;
        copy.caveProfile = profile;
        if (this.needsGrassResample()) copy.prepareGrassFallback();
        return copy;
    }

    public int paletteSize() {
        return this.palette.size();
    }

    public List<PixelState> palette() {
        return Collections.unmodifiableList(this.palette);
    }

    /// 写入一列采样结果；相同状态复用同一个色板索引。
    public void setPixel(int localX, int localZ, PixelState state, int height) {
        int index = localZ * SIZE + localX;
        this.stateIndices[index] = this.paletteIndex(state);
        this.heights[index] = height;
    }

    private int paletteIndex(PixelState state) {
        int paletteIndex = this.palette.indexOf(state);
        if (paletteIndex < 0) {
            paletteIndex = this.palette.size();
            this.palette.add(state);
            this.vanillaColors = null;
        }
        return paletteIndex;
    }

    public boolean isEmpty() {
        for (int stateIndex : this.stateIndices) {
            if (stateIndex != 0) {
                return false;
            }
        }
        return true;
    }

    /// 空列高度只是采样下界，不能扩展投影范围。全空区块以 bottom > top 表示。
    public record HeightRange(int bottom, int top) {
        public boolean empty() { return this.bottom > this.top; }
    }

    public HeightRange visibleHeights() {
        int bottom = Integer.MAX_VALUE;
        int top = Integer.MIN_VALUE;
        for (int i = 0; i < PIXELS; i++) {
            if (this.stateIndices[i] == 0) continue;
            bottom = Math.min(bottom, this.heights[i]);
            top = Math.max(top, this.heights[i]);
        }
        return new HeightRange(bottom, top);
    }

    public CompoundTag save() {
        CompoundTag tag = new CompoundTag();
        tag.putInt("f", FORMAT);
        tag.putInt("x", this.chunkX);
        tag.putInt("z", this.chunkZ);
        tag.putLong("v", this.version);
        if (this.slice.cave()) {
            tag.putInt("slice_top", this.slice.topY());
            tag.putInt("slice_depth", this.slice.depth());
            if (this.caveProfile != null) tag.putIntArray("cut", this.caveProfile);
            if (this.caveFocus != Integer.MAX_VALUE) tag.putInt("focus", this.caveFocus);
        }
        ListTag paletteTag = new ListTag();
        for (PixelState state : this.palette) {
            paletteTag.add(state.save());
        }
        tag.put("p", paletteTag);
        tag.putIntArray("i", this.stateIndices);
        tag.putIntArray("h", this.heights);
        if (this.blockLight != null) tag.putByteArray("light", this.blockLight);
        return tag;
    }

    public static ChunkMapData load(CompoundTag tag) {
        if (tag.getInt("f") != FORMAT) {
            throw new IllegalArgumentException("Unsupported chunk map cache format");
        }
        List<PixelState> palette = new ArrayList<>();
        ListTag paletteTag = tag.getList("p", net.minecraft.nbt.Tag.TAG_COMPOUND);
        for (Tag entry : paletteTag) {
            if (entry instanceof CompoundTag stateTag) {
                palette.add(PixelState.load(stateTag));
            }
        }
        if (palette.isEmpty()) {
            throw new IllegalArgumentException("Chunk map palette is empty");
        }
        int[] indices = checkedPixels((tag.contains("i", net.minecraft.nbt.Tag.TAG_INT_ARRAY) ? tag.getIntArray("i") : new int[PIXELS]));
        int[] heights = checkedPixels((tag.contains("h", net.minecraft.nbt.Tag.TAG_INT_ARRAY) ? tag.getIntArray("h") : new int[PIXELS]));
        for (int index : indices) {
            if (index < 0 || index >= palette.size()) {
                throw new IllegalArgumentException("Chunk map palette index out of range");
            }
        }
        ChunkMapData data = new ChunkMapData(tag.getInt("x"), tag.getInt("z"),
                palette, indices, heights, NbtValues.getLong(tag, "v", 0L));
        int top = NbtValues.getInt(tag, "slice_top", Integer.MAX_VALUE);
        byte[] light = tag.getByteArray("light");
        data.blockLight = light.length == PIXELS ? light : null;
        data.slice = top == Integer.MAX_VALUE ? MapSlice.SURFACE : top == Integer.MIN_VALUE ? MapSlice.FULL_CAVE
                : MapSlice.layered(top, NbtValues.getInt(tag, "slice_depth", 30));
        if (data.slice.cave()) {
            data.caveFocus = NbtValues.getInt(tag, "focus", Integer.MAX_VALUE);
            int[] cut = tag.getIntArray("cut");
            if (cut.length == PIXELS && Arrays.stream(cut).allMatch(v -> (v >>> 8) < palette.size())) {
                data.caveProfile = cut;
            }
        }
        data.prepareGrassFallback();
        return data;
    }

    /// 早期快照把草丛顶端记成地表，且没有保存下方的方块。未重访时仅在绘图副本中
    /// 按草方块估计颜色和高度。原始快照仍供存盘、队伍同步和交互使用。
    private void prepareGrassFallback() {
        List<PixelState> corrected = null;
        for (int i = 0; i < this.palette.size(); i++) {
            PixelState pixel = this.palette.get(i);
            BlockState state = pixel.state();
            if (!state.is(Blocks.SHORT_GRASS) && !state.is(Blocks.TALL_GRASS)
                    && !state.is(Blocks.FERN) && !state.is(Blocks.LARGE_FERN)) continue;
            if (corrected == null) corrected = new ArrayList<>(this.palette);
            corrected.set(i, new PixelState(Blocks.GRASS_BLOCK.defaultBlockState(), MapColor.GRASS, MapColor.GRASS,
                    Blocks.AIR.defaultBlockState(), MapColor.NONE, pixel.biomeId(), 0));
        }
        if (corrected == null) return;
        int[] floor = null;
        for (int i = 0; i < PIXELS; i++) {
            int index = this.stateIndices[i];
            PixelState pixel = this.palette.get(index);
            if (pixel == corrected.get(index)) continue;
            if (floor == null) floor = this.heights.clone();
            boolean upper = pixel.state().hasProperty(BlockStateProperties.DOUBLE_BLOCK_HALF)
                    && pixel.state().getValue(BlockStateProperties.DOUBLE_BLOCK_HALF) == DoubleBlockHalf.UPPER;
            floor[i] -= upper ? 2 : 1;
        }
        if (floor == null) return;
        var view = new ChunkMapData(this.chunkX, this.chunkZ, corrected, this.stateIndices, floor, this.version);
        view.slice = this.slice;
        view.blockLight = this.blockLight;
        this.grassFallback = view;
    }

    private static int[] checkedPixels(int[] values) {
        if (values.length != PIXELS) {
            throw new IllegalArgumentException("Chunk map pixel array must contain 256 entries");
        }
        return Arrays.copyOf(values, PIXELS);
    }

    public ChunkPos pos() {
        return new ChunkPos(this.chunkX, this.chunkZ);
    }

    /// 每列的方块状态及配色重算信息。流体与半透明固体共用覆盖厚度和底层方块。
    public record PixelState(BlockState state, MapColor mapColor, MapColor vanillaMapColor,
            BlockState groundState, MapColor groundMapColor, String biomeId, int layerDepth) {
        public static final PixelState EMPTY = new PixelState(Blocks.AIR.defaultBlockState(),
                MapColor.NONE, MapColor.NONE, Blocks.AIR.defaultBlockState(), MapColor.NONE, "", 0);

        /// 供测试和简单数据构造使用，采用方块的默认地图色。
        public static PixelState of(BlockState state) {
            MapColor mapColor = state.getBlock().defaultMapColor();
            return new PixelState(state, mapColor, mapColor, Blocks.AIR.defaultBlockState(),
                    MapColor.NONE, "minecraft:plains", 0);
        }

        public int fluidDepth() {
            return this.state.getFluidState().isEmpty() ? 0 : this.layerDepth;
        }

        private CompoundTag save() {
            CompoundTag tag = new CompoundTag();
            tag.put("s", NbtUtils.writeBlockState(this.state));
            tag.putInt("m", this.mapColor.id);
            tag.putInt("v", this.vanillaMapColor.id);
            tag.put("g", NbtUtils.writeBlockState(this.groundState));
            tag.putInt("n", this.groundMapColor.id);
            tag.putString("b", this.biomeId);
            tag.putInt("d", this.layerDepth);
            return tag;
        }

        private static PixelState load(CompoundTag tag) {
            BlockState state = NbtUtils.readBlockState(BuiltInRegistries.BLOCK.asLookup(),
                    tag.getCompound("s"));
            BlockState ground = NbtUtils.readBlockState(BuiltInRegistries.BLOCK.asLookup(),
                    tag.getCompound("g"));
            return new PixelState(state, MapColor.byId(tag.getInt("m")),
                    MapColor.byId(tag.getInt("v")), ground,
                    MapColor.byId(tag.getInt("n")), NbtValues.getString(tag, "b", ""),
                    tag.getInt("d"));
        }
    }
}
