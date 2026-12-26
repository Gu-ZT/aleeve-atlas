package dev.dubhe.map.iso;

import net.minecraft.core.BlockPos;
import net.minecraft.core.Holder;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.nbt.ListTag;
import net.minecraft.nbt.NbtAccounter;
import net.minecraft.nbt.NbtIo;
import net.minecraft.nbt.NbtUtils;
import net.minecraft.nbt.Tag;
import net.minecraft.world.level.ChunkPos;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.LightLayer;
import net.minecraft.world.level.biome.Biome;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.chunk.LevelChunk;
import net.minecraft.world.level.chunk.LevelChunkSection;
import org.jspecify.annotations.Nullable;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.DataInputStream;
import java.io.DataOutputStream;
import java.io.IOException;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashMap;
import java.util.IdentityHashMap;
import java.util.List;
import java.util.Map;
import java.util.zip.GZIPInputStream;
import java.util.zip.GZIPOutputStream;

/// 单个区块的 2.5D 地表体素壳层快照。
///
/// 仅保存从地表最低可见高度（含水深与挑檐余量）到最高非空气方块的区段，
/// 并将六面被不透明实心方块完全包裹的内部方块抹平为石头/末地石，
/// 既防止矿透视，又显著降低本地存储与客户端转发同步的体积。
public final class IsoChunkShell {
    public static final int FORMAT = 2;
    /// 地表最低可见高度向下额外保留的深度，用于支持水底与挑檐/桥洞渲染。
    private static final int SURFACE_MARGIN = 24;
    private static final int SECTION_BLOCKS = 4096;

    private final int chunkX;
    private final int chunkZ;
    private final int minSectionY;
    private final int floorY;
    private final int maxY;
    private long version;
    private final List<BlockState> blockPalette;
    /// 对应 `blockPalette` 的运行时方块状态 ID，加速烘焙内循环查表。
    private final int[] paletteStateIds;
    /// 每个保存区段：长度为 0 表示全空气，长度为 1 表示单一填充方块，长度为 4096 表示逐格索引（(y<<8)|(z<<4)|x）。
    private final short[][] sections;
    private final List<String> biomePalette;
    /// 16×16 列的地表群系色板索引（(z<<4)|x）。
    private final byte[] columnBiomes;
    private final IsoBlockLight blockLight;

    public IsoChunkShell(int chunkX, int chunkZ, int minSectionY, int floorY, int maxY, long version,
            List<BlockState> blockPalette, short[][] sections, List<String> biomePalette, byte[] columnBiomes) {
        this(chunkX, chunkZ, minSectionY, floorY, maxY, version, blockPalette, sections, biomePalette,
                columnBiomes, IsoBlockLight.EMPTY);
    }

    IsoChunkShell(int chunkX, int chunkZ, int minSectionY, int floorY, int maxY, long version,
            List<BlockState> blockPalette, short[][] sections, List<String> biomePalette, byte[] columnBiomes,
            IsoBlockLight blockLight) {
        this.chunkX = chunkX;
        this.chunkZ = chunkZ;
        this.minSectionY = minSectionY;
        this.floorY = floorY;
        this.maxY = maxY;
        this.version = version;
        this.blockPalette = List.copyOf(blockPalette);
        this.paletteStateIds = new int[this.blockPalette.size()];
        for (int i = 0; i < this.blockPalette.size(); i++) {
            this.paletteStateIds[i] = Block.BLOCK_STATE_REGISTRY.getId(this.blockPalette.get(i));
        }
        this.sections = sections;
        this.biomePalette = List.copyOf(biomePalette);
        this.columnBiomes = columnBiomes;
        this.blockLight = blockLight;
    }

    /// 只比较烘焙输入。时间戳仍由缓存与同步独立维护，不能凭时间戳推断可见地形已变化。
    public boolean sameContents(IsoChunkShell other) {
        return this == other || this.chunkX == other.chunkX && this.chunkZ == other.chunkZ
                && this.minSectionY == other.minSectionY && this.floorY == other.floorY && this.maxY == other.maxY
                && this.blockPalette.equals(other.blockPalette) && Arrays.equals(this.paletteStateIds, other.paletteStateIds)
                && this.biomePalette.equals(other.biomePalette) && Arrays.equals(this.columnBiomes, other.columnBiomes)
                && Arrays.deepEquals(this.sections, other.sections) && this.blockLight.sameLight(other.blockLight);
    }

    public int blockLightAt(int x, int y, int z) {
        return this.blockLight.at(x, (y >> 4) - this.minSectionY, y, z);
    }

    /// 光照可能在地形包之后更新。只替换发生变化的快照，复用体素和色板。
    public IsoChunkShell refreshLighting(Level level, LevelChunk chunk) {
        if (this.isEmpty()) return this;
        var source = level.getLightEngine().getLayerListener(LightLayer.BLOCK);
        var light = this.blockLight.refresh(source, chunk.getPos(), this.minSectionY, this.sections.length);
        if (light == this.blockLight) return this;
        return new IsoChunkShell(this.chunkX, this.chunkZ, this.minSectionY, this.floorY, this.maxY,
                Math.max(System.currentTimeMillis(), this.version + 1), this.blockPalette, this.sections,
                this.biomePalette, this.columnBiomes, light);
    }

    public int chunkX() {
        return this.chunkX;
    }

    public int chunkZ() {
        return this.chunkZ;
    }

    public int minSectionY() {
        return this.minSectionY;
    }

    public int sectionCount() {
        return this.sections.length;
    }

    public int floorY() {
        return this.floorY;
    }

    public int maxY() {
        return this.maxY;
    }

    public long version() {
        return this.version;
    }

    public void setVersion(long version) {
        this.version = version;
    }

    public boolean isEmpty() {
        return this.sections.length == 0 || this.maxY < this.floorY;
    }

    /// 读取区块局部坐标 `(lx, worldY, lz)` 处的方块状态 ID；超出壳层范围返回空气。
    public int stateIdAt(int lx, int worldY, int lz, int airId) {
        int sy = (worldY >> 4) - this.minSectionY;
        if (sy < 0 || sy >= this.sections.length) {
            return airId;
        }
        short[] sec = this.sections[sy];
        if (sec.length == 0) {
            return airId;
        }
        if (sec.length == 1) {
            int idx = sec[0] & 0xFFFF;
            return idx < this.paletteStateIds.length ? this.paletteStateIds[idx] : airId;
        }
        int idx = sec[((worldY & 15) << 8) | ((lz & 15) << 4) | (lx & 15)] & 0xFFFF;
        return idx < this.paletteStateIds.length ? this.paletteStateIds[idx] : airId;
    }

    /// 读取区块局部列 `(lx, lz)` 的群系 ID。
    public String biomeIdAt(int lx, int lz) {
        if (this.biomePalette.isEmpty()) {
            return "minecraft:plains";
        }
        int idx = this.columnBiomes[((lz & 15) << 4) | (lx & 15)] & 0xFF;
        return idx < this.biomePalette.size() ? this.biomePalette.get(idx) : this.biomePalette.getFirst();
    }

    /// 从客户端已加载区块捕获地表 3D 壳层快照；区块未加载时返回 `null`。
    public static @Nullable IsoChunkShell capture(Level level, ChunkPos pos) {
        LevelChunk chunk = level.getChunkSource().getChunkNow(pos.x, pos.z);
        if (chunk == null) {
            return null;
        }
        int minY = level.getMinBuildHeight();
        int maxWorldY = level.getMaxBuildHeight() - 1;
        int levelMinSec = level.getMinSection();
        LevelChunkSection[] chunkSections = chunk.getSections();

        int minSurfaceY = Integer.MAX_VALUE;
        int maxSurfaceY = Integer.MIN_VALUE;
        int[] colTop = new int[256];
        Arrays.fill(colTop, Integer.MIN_VALUE);
        int remainingCols = 256;
        // 直接从区块区段自顶向下扫描地表高度，避免客户端未初始化的 Heightmap 返回全空导致回退到 2D 挤出。
        for (int s = chunkSections.length - 1; s >= 0 && remainingCols > 0; s--) {
            LevelChunkSection sec = chunkSections[s];
            if (sec == null || sec.hasOnlyAir()) {
                continue;
            }
            int secBaseY = (levelMinSec + s) << 4;
            for (int y = 15; y >= 0 && remainingCols > 0; y--) {
                int worldY = secBaseY + y;
                for (int lz = 0; lz < 16; lz++) {
                    int row = lz << 4;
                    for (int lx = 0; lx < 16; lx++) {
                        int colIdx = row | lx;
                        if (colTop[colIdx] != Integer.MIN_VALUE) {
                            continue;
                        }
                        BlockState st = sec.getBlockState(lx, y, lz);
                        if (st.isAir() || dev.dubhe.map.map.ChunkMapSampler.isIgnoredReplaceablePlant(st)) {
                            continue;
                        }
                        colTop[colIdx] = worldY;
                        remainingCols--;
                        if (worldY > maxSurfaceY) {
                            maxSurfaceY = worldY;
                        }
                        if (worldY < minSurfaceY) {
                            minSurfaceY = worldY;
                        }
                    }
                }
            }
        }
        if (maxSurfaceY < minY) {
            return new IsoChunkShell(pos.x, pos.z, levelMinSec, minY, minY - 1,
                    System.currentTimeMillis(), List.of(Blocks.AIR.defaultBlockState()),
                    new short[0][], List.of("minecraft:plains"), new byte[256]);
        }

        int floorY = Math.max(minY, Math.min(minSurfaceY, maxSurfaceY) - SURFACE_MARGIN);
        int topY = Math.min(maxWorldY, maxSurfaceY);
        int loSec = Math.max(levelMinSec, Math.floorDiv(floorY, 16));
        int hiSec = Math.min(levelMinSec + chunkSections.length - 1, Math.floorDiv(topY, 16));
        int secCount = Math.max(0, hiSec - loSec + 1);

        BlockState airState = Blocks.AIR.defaultBlockState();
        BlockState hiddenState = Level.END.equals(level.dimension())
                ? Blocks.END_STONE.defaultBlockState()
                : Blocks.STONE.defaultBlockState();
        List<BlockState> palette = new ArrayList<>();
        Map<BlockState, Short> paletteMap = new IdentityHashMap<>();
        palette.add(airState);
        paletteMap.put(airState, (short) 0);

        // 先提取每个区段的原始不透明掩码，用于剔除完全被包裹的内部方块。
        BlockState[][] rawStates = new BlockState[secCount][];
        boolean[][] opaqueMasks = new boolean[secCount][];
        for (int s = 0; s < secCount; s++) {
            LevelChunkSection sec = chunkSections[(loSec + s) - levelMinSec];
            if (sec == null || sec.hasOnlyAir()) {
                continue;
            }
            BlockState[] states = new BlockState[SECTION_BLOCKS];
            boolean[] opaque = new boolean[SECTION_BLOCKS];
            for (int y = 0; y < 16; y++) {
                for (int z = 0; z < 16; z++) {
                    for (int x = 0; x < 16; x++) {
                        int i = (y << 8) | (z << 4) | x;
                        BlockState st = sec.getBlockState(x, y, z);
                        if (st.isAir()) {
                            states[i] = airState;
                            continue;
                        }
                        if (dev.dubhe.map.map.ChunkMapSampler.isIgnoredReplaceablePlant(st)) {
                            states[i] = airState;
                            continue;
                        }
                        states[i] = st;
                        opaque[i] = st.isSolidRender(net.minecraft.world.level.EmptyBlockGetter.INSTANCE, BlockPos.ZERO);
                    }
                }
            }
            rawStates[s] = states;
            opaqueMasks[s] = opaque;
        }

        short[][] encodedSections = new short[secCount][];
        BlockState lastState = airState;
        short lastId = 0;
        for (int s = 0; s < secCount; s++) {
            BlockState[] states = rawStates[s];
            if (states == null) {
                encodedSections[s] = new short[0];
                continue;
            }
            boolean[] opaque = opaqueMasks[s];
            short[] indices = new short[SECTION_BLOCKS];
            boolean uniform = true;
            short first = -1;
            for (int y = 0; y < 16; y++) {
                for (int z = 0; z < 16; z++) {
                    for (int x = 0; x < 16; x++) {
                        int i = (y << 8) | (z << 4) | x;
                        BlockState st = states[i];
                        if (opaque[i] && isBuried(s, x, y, z, opaqueMasks)) {
                            st = hiddenState;
                        }
                        short id;
                        if (st == lastState) {
                            id = lastId;
                        } else {
                            Short existing = paletteMap.get(st);
                            if (existing != null) {
                                id = existing;
                            } else {
                                id = (short) palette.size();
                                palette.add(st);
                                paletteMap.put(st, id);
                            }
                            lastState = st;
                            lastId = id;
                        }
                        indices[i] = id;
                        if (first < 0) {
                            first = id;
                        } else if (id != first) {
                            uniform = false;
                        }
                    }
                }
            }
            if (uniform) {
                encodedSections[s] = first == 0 ? new short[0] : new short[] { first };
            } else {
                encodedSections[s] = indices;
            }
        }

        // 采样每列地表群系（按 4×4 网格采样后填入 16×16 列，兼顾速度与精度）。
        List<String> biomePalette = new ArrayList<>();
        Map<String, Byte> biomeMap = new HashMap<>();
        byte[] columnBiomes = new byte[256];
        BlockPos.MutableBlockPos cursor = new BlockPos.MutableBlockPos();
        int baseX = pos.getMinBlockX();
        int baseZ = pos.getMinBlockZ();
        for (int qz = 0; qz < 4; qz++) {
            for (int qx = 0; qx < 4; qx++) {
                int lx = qx * 4 + 2;
                int lz = qz * 4 + 2;
                int rawY = colTop[(lz << 4) | lx];
                int sampleY = rawY == Integer.MIN_VALUE ? minY : Math.clamp(rawY, minY, maxWorldY);
                cursor.set(baseX + lx, sampleY, baseZ + lz);
                Holder<Biome> biome = level.getBiome(cursor);
                String id = biome.unwrapKey()
                        .map(key -> key.location().toString())
                        .orElse("minecraft:plains");
                byte bIdx = biomeMap.computeIfAbsent(id, key -> {
                    int next = biomePalette.size();
                    biomePalette.add(key);
                    return (byte) Math.min(255, next);
                });
                for (int dz = 0; dz < 4; dz++) {
                    for (int dx = 0; dx < 4; dx++) {
                        columnBiomes[((qz * 4 + dz) << 4) | (qx * 4 + dx)] = bIdx;
                    }
                }
            }
        }

        var source = level.getLightEngine().getLayerListener(LightLayer.BLOCK);
        return new IsoChunkShell(pos.x, pos.z, loSec, floorY, topY, System.currentTimeMillis(),
                palette, encodedSections, biomePalette, columnBiomes,
                IsoBlockLight.EMPTY.refresh(source, pos, loSec, secCount));
    }

    private static boolean isBuried(int s, int x, int y, int z, boolean[][] opaqueMasks) {
        // 区块水平边界与顶底边界视为暴露，避免错误抹除跨区块可见面。
        if (x == 0 || x == 15 || z == 0 || z == 15) {
            return false;
        }
        boolean[] cur = opaqueMasks[s];
        if (!cur[(y << 8) | (z << 4) | (x - 1)] || !cur[(y << 8) | (z << 4) | (x + 1)]
                || !cur[(y << 8) | ((z - 1) << 4) | x] || !cur[(y << 8) | ((z + 1) << 4) | x]) {
            return false;
        }
        boolean above = y < 15
                ? cur[((y + 1) << 8) | (z << 4) | x]
                : (s + 1 < opaqueMasks.length && opaqueMasks[s + 1] != null
                && opaqueMasks[s + 1][(z << 4) | x]);
        if (!above) {
            return false;
        }
        return y > 0
                ? cur[((y - 1) << 8) | (z << 4) | x]
                : (s > 0 && opaqueMasks[s - 1] != null
                && opaqueMasks[s - 1][(15 << 8) | (z << 4) | x]);
    }

    public byte[] compress() {
        ByteArrayOutputStream raw = new ByteArrayOutputStream(2048);
        try (DataOutputStream out = new DataOutputStream(new GZIPOutputStream(raw))) {
            writeTo(out);
        } catch (IOException e) {
            throw new IllegalStateException("Failed to compress IsoChunkShell", e);
        }
        return raw.toByteArray();
    }

    public static IsoChunkShell decompress(byte[] bytes) {
        try (DataInputStream in = new DataInputStream(new GZIPInputStream(new ByteArrayInputStream(bytes)))) {
            return readFrom(in);
        } catch (IOException e) {
            throw new IllegalArgumentException("Failed to decompress IsoChunkShell", e);
        }
    }

    public void writeTo(DataOutputStream out) throws IOException {
        out.writeInt(FORMAT);
        out.writeInt(this.chunkX);
        out.writeInt(this.chunkZ);
        out.writeInt(this.minSectionY);
        out.writeInt(this.floorY);
        out.writeInt(this.maxY);
        out.writeLong(this.version);

        CompoundTag paletteRoot = new CompoundTag();
        ListTag paletteTag = new ListTag();
        for (BlockState state : this.blockPalette) {
            paletteTag.add(NbtUtils.writeBlockState(state));
        }
        paletteRoot.put("p", paletteTag);
        // 可选字段放在已有的 NBT 边界内，新旧区块可共存于同一个区域文件和小队同步流。
        this.blockLight.save(paletteRoot);
        NbtIo.write(paletteRoot, out);

        out.writeShort(this.sections.length);
        int paletteSize = this.blockPalette.size();
        byte[] byteBuf = null;
        for (short[] sec : this.sections) {
            if (sec.length == 0) {
                out.writeByte(0);
            } else if (sec.length == 1) {
                out.writeByte(1);
                out.writeShort(sec[0]);
            } else if (paletteSize <= 256) {
                out.writeByte(2);
                if (byteBuf == null) {
                    byteBuf = new byte[SECTION_BLOCKS];
                }
                for (int i = 0; i < SECTION_BLOCKS; i++) {
                    byteBuf[i] = (byte) sec[i];
                }
                out.write(byteBuf);
            } else {
                out.writeByte(3);
                byte[] shortBuf = new byte[SECTION_BLOCKS * 2];
                for (int i = 0; i < SECTION_BLOCKS; i++) {
                    short v = sec[i];
                    shortBuf[i << 1] = (byte) (v >>> 8);
                    shortBuf[(i << 1) | 1] = (byte) v;
                }
                out.write(shortBuf);
            }
        }

        out.writeShort(this.biomePalette.size());
        for (String biome : this.biomePalette) {
            out.writeUTF(biome);
        }
        out.write(this.columnBiomes);
    }

    public static IsoChunkShell readFrom(DataInputStream in) throws IOException {
        int format = in.readInt();
        if (format != FORMAT) {
            throw new IOException("Unsupported IsoChunkShell format: " + format);
        }
        int chunkX = in.readInt();
        int chunkZ = in.readInt();
        int minSectionY = in.readInt();
        int floorY = in.readInt();
        int maxY = in.readInt();
        long version = in.readLong();

        CompoundTag paletteRoot = NbtIo.read(in, NbtAccounter.create(4L * 1024L * 1024L));
        ListTag paletteTag = paletteRoot.getList("p", Tag.TAG_COMPOUND);
        List<BlockState> blockPalette = new ArrayList<>(paletteTag.size());
        for (Tag entry : paletteTag) {
            if (entry instanceof CompoundTag stateTag) {
                blockPalette.add(NbtUtils.readBlockState(BuiltInRegistries.BLOCK.asLookup(), stateTag));
            }
        }
        if (blockPalette.isEmpty()) {
            blockPalette.add(Blocks.AIR.defaultBlockState());
        }

        int secCount = in.readUnsignedShort();
        if (secCount > 64) {
            throw new IOException("IsoChunkShell section count out of range: " + secCount);
        }
        short[][] sections = new short[secCount][];
        byte[] encoded = null;
        for (int s = 0; s < secCount; s++) {
            int mode = in.readUnsignedByte();
            switch (mode) {
                case 0 -> sections[s] = new short[0];
                case 1 -> sections[s] = new short[] { in.readShort() };
                case 2 -> {
                    short[] sec = new short[SECTION_BLOCKS];
                    if (encoded == null) encoded = new byte[SECTION_BLOCKS];
                    in.readFully(encoded, 0, SECTION_BLOCKS);
                    for (int i = 0; i < SECTION_BLOCKS; i++) {
                        sec[i] = (short) (encoded[i] & 255);
                    }
                    sections[s] = sec;
                }
                case 3 -> {
                    short[] sec = new short[SECTION_BLOCKS];
                    if (encoded == null || encoded.length < SECTION_BLOCKS * 2) encoded = new byte[SECTION_BLOCKS * 2];
                    in.readFully(encoded);
                    for (int i = 0; i < SECTION_BLOCKS; i++) {
                        sec[i] = (short) ((encoded[i * 2] << 8) | (encoded[i * 2 + 1] & 255));
                    }
                    sections[s] = sec;
                }
                default -> throw new IOException("Unknown IsoChunkShell section mode: " + mode);
            }
        }

        int biomeCount = in.readUnsignedShort();
        if (biomeCount > 256) {
            throw new IOException("IsoChunkShell biome palette too large: " + biomeCount);
        }
        List<String> biomePalette = new ArrayList<>(biomeCount);
        for (int i = 0; i < biomeCount; i++) {
            biomePalette.add(in.readUTF());
        }
        byte[] columnBiomes = new byte[256];
        in.readFully(columnBiomes);

        return new IsoChunkShell(chunkX, chunkZ, minSectionY, floorY, maxY, version,
                blockPalette, sections, biomePalette, columnBiomes, IsoBlockLight.load(paletteRoot, secCount));
    }

    public static IsoChunkShell fromFlatForTest(int chunkX, int chunkZ, int y, BlockState state, String biomeId) {
        int secY = Math.floorDiv(y, 16);
        short[] sec = new short[SECTION_BLOCKS];
        int localY = y & 15;
        for (int z = 0; z < 16; z++) {
            for (int x = 0; x < 16; x++) {
                sec[(localY << 8) | (z << 4) | x] = 1;
            }
        }
        byte[] biomes = new byte[256];
        Arrays.fill(biomes, (byte) 0);
        return new IsoChunkShell(chunkX, chunkZ, secY, y, y, 1L,
                List.of(Blocks.AIR.defaultBlockState(), state),
                new short[][] { sec }, List.of(biomeId), biomes);
    }
}
