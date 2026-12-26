package dev.dubhe.map.iso;

import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.block.state.properties.Property;
import org.jspecify.annotations.Nullable;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.io.BufferedInputStream;
import java.io.DataInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.zip.GZIPInputStream;

/// 原版方块纹理均色表（格式与数据源自 Diorama，MIT License，Copyright (c) 2026 Dara Adedeji）。
///
/// 2.5D 地图通过该内置表解析原版方块颜色，不读取玩家当前加载的资源包，
/// 以确保所有玩家看到的 2.5D 地图颜色一致，且不受资源包重载影响。
public final class IsoVanillaTable {
    public static final String RESOURCE = "/aleeve_atlas/iso/vanilla_looks.dat";
    private static final Logger LOGGER = LoggerFactory.getLogger("aleeve_atlas/iso_table");
    private static final int MAGIC = 0x44564C54;
    private static final int FORMAT = 1;
    private static final int MAP_STEP = 4;
    private static final int MAP_SIZE = 256 / MAP_STEP;

    public static final int GRASS = 0;
    public static final int FOLIAGE = 1;
    public static final int DRY_FOLIAGE = 2;

    public record Look(byte kind, byte tint, int top, int topTinted, float topTintWeight,
            int side, int sideTinted, float sideTintWeight, int constantTint) {
    }

    private record Entry(List<String> signature, int[] looks) {
    }

    private final List<Look> looks;
    private final Map<String, Entry> blocks;
    private final int @Nullable [][] colourMaps;

    private static @Nullable IsoVanillaTable shipped;
    private static boolean loaded;

    private IsoVanillaTable(List<Look> looks, Map<String, Entry> blocks, int @Nullable [][] colourMaps) {
        this.looks = looks;
        this.blocks = blocks;
        this.colourMaps = colourMaps;
    }

    public static synchronized @Nullable IsoVanillaTable shipped() {
        if (!loaded) {
            loaded = true;
            try (InputStream in = IsoVanillaTable.class.getResourceAsStream(RESOURCE)) {
                shipped = in == null ? null : read(in);
            } catch (IOException | RuntimeException e) {
                LOGGER.warn("Failed to load vanilla 2.5D color table {}: {}", RESOURCE, e.toString());
            }
        }
        return shipped;
    }

    public static IsoVanillaTable read(InputStream raw) throws IOException {
        DataInputStream in = new DataInputStream(new BufferedInputStream(new GZIPInputStream(raw)));
        if (in.readInt() != MAGIC || in.readInt() != FORMAT) {
            throw new IOException("Unsupported vanilla color table header");
        }
        int count = in.readInt();
        List<Look> looks = new ArrayList<>(count);
        for (int i = 0; i < count; i++) {
            looks.add(new Look(
                    in.readByte(), in.readByte(),
                    in.readInt(), in.readInt(), in.readFloat(),
                    in.readInt(), in.readInt(), in.readFloat(),
                    in.readInt()));
        }
        int blockCount = in.readInt();
        Map<String, Entry> blocks = new HashMap<>(blockCount * 2);
        for (int b = 0; b < blockCount; b++) {
            String name = in.readUTF();
            int properties = in.readUnsignedByte();
            List<String> signature = new ArrayList<>(properties);
            for (int p = 0; p < properties; p++) {
                signature.add(in.readUTF());
            }
            int[] ids = new int[in.readInt()];
            for (int i = 0; i < ids.length; i++) {
                ids[i] = readVarInt(in);
                if (ids[i] < 0 || ids[i] >= count) {
                    throw new IOException("Look index out of range for " + name + ": " + ids[i]);
                }
            }
            blocks.put(name, new Entry(List.copyOf(signature), ids));
        }
        int mapCount = in.readUnsignedByte();
        int[][] maps = new int[mapCount][];
        for (int m = 0; m < mapCount; m++) {
            if (in.readBoolean()) {
                int[] map = new int[MAP_SIZE * MAP_SIZE];
                for (int i = 0; i < map.length; i++) {
                    map[i] = (in.readUnsignedByte() << 16)
                            | (in.readUnsignedByte() << 8)
                            | in.readUnsignedByte();
                }
                maps[m] = map;
            }
        }
        return new IsoVanillaTable(looks, blocks, maps);
    }

    public int lookCount() {
        return this.looks.size();
    }

    public int blockCount() {
        return this.blocks.size();
    }

    public Look look(int index) {
        return this.looks.get(index);
    }

    public int[] lookByStateId() {
        int[] out = new int[Block.BLOCK_STATE_REGISTRY.size()];
        Arrays.fill(out, -1);
        for (Block block : BuiltInRegistries.BLOCK) {
            Entry entry = this.blocks.get(BuiltInRegistries.BLOCK.getKey(block).toString());
            if (entry == null) {
                continue;
            }
            List<BlockState> states = block.getStateDefinition().getPossibleStates();
            if (states.size() != entry.looks().length || !signature(block).equals(entry.signature())) {
                continue;
            }
            for (int i = 0; i < states.size(); i++) {
                int id = Block.BLOCK_STATE_REGISTRY.getId(states.get(i));
                if (id >= 0 && id < out.length) {
                    out[id] = entry.looks()[i];
                }
            }
        }
        return out;
    }

    /// 根据温度和湿度采样原版草/叶色板（与原版资源包无关）。
    public int sampleColorMap(int which, float temperature, float downfall) {
        int[][] maps = this.colourMaps;
        int[] small = maps == null || which >= maps.length ? null : maps[which];
        if (small == null) {
            return which == GRASS ? 0x91BD59 : which == FOLIAGE ? 0x77AB2F : 0xA5864D;
        }
        double t = Math.clamp(temperature, 0.0F, 1.0F);
        double r = Math.clamp(downfall, 0.0F, 1.0F) * t;
        int x = (int) ((1.0 - t) * (MAP_SIZE - 1));
        int y = (int) ((1.0 - r) * (MAP_SIZE - 1));
        return small[y * MAP_SIZE + x];
    }

    private static List<String> signature(Block block) {
        List<String> out = new ArrayList<>();
        for (Property<?> property : block.getStateDefinition().getProperties()) {
            out.add(property.getName() + "=" + String.join(",", valueNames(property)));
        }
        return out;
    }

    private static <T extends Comparable<T>> List<String> valueNames(Property<T> property) {
        List<String> out = new ArrayList<>();
        for (T value : property.getPossibleValues()) {
            out.add(property.getName(value));
        }
        return out;
    }

    private static int readVarInt(DataInputStream in) throws IOException {
        int value = 0;
        for (int shift = 0; shift < 35; shift += 7) {
            int b = in.readUnsignedByte();
            value |= (b & 0x7F) << shift;
            if ((b & 0x80) == 0) {
                return value;
            }
        }
        throw new IOException("VarInt too long");
    }
}
