package dev.dubhe.map.iso;

import net.minecraft.core.SectionPos;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.world.level.ChunkPos;
import net.minecraft.world.level.chunk.DataLayer;
import net.minecraft.world.level.lighting.LayerLightEventListener;

import java.util.Arrays;

/// 原版方块光的只读快照。保留每格的 4 位亮度，空区段不分配数据，后台烘焙不接触光照引擎。
final class IsoBlockLight {
    static final IsoBlockLight EMPTY = new IsoBlockLight(new byte[0][]);
    private static final byte[] DARK = new byte[DataLayer.SIZE];
    private final byte[][] layers;

    private IsoBlockLight(byte[][] layers) {
        this.layers = layers;
    }

    int at(int x, int relativeSection, int y, int z) {
        if (relativeSection < 0 || relativeSection >= this.layers.length) return 0;
        byte[] layer = this.layers[relativeSection];
        if (layer == null) return 0;
        int index = ((y & 15) << 8) | ((z & 15) << 4) | (x & 15);
        return (layer[index >> 1] >> ((x & 1) * 4)) & 15;
    }

    /// 多保留顶部一个区段，供顶面和跨区块的高墙外侧取光。重复的光照包不产生新快照。
    IsoBlockLight refresh(LayerLightEventListener source, ChunkPos pos, int minSection, int sectionCount) {
        int count = sectionCount + 1;
        byte[][] changed = null;
        for (int i = 0; i < count; i++) {
            DataLayer layer = source.getDataLayerData(SectionPos.of(pos, minSection + i));
            byte[] data = layer == null || layer.isEmpty() ? null
                    : layer.isDefinitelyHomogenous() ? layer.copy().getData() : layer.getData();
            if (data != null && Arrays.equals(data, DARK)) data = null;
            byte[] previous = i < this.layers.length ? this.layers[i] : null;
            if (Arrays.equals(data, previous)) continue;
            if (changed == null) changed = Arrays.copyOf(this.layers, count);
            changed[i] = data == null ? null : data.clone();
        }
        return changed == null ? this : new IsoBlockLight(changed);
    }

    boolean sameLight(IsoBlockLight other) {
        if (this == other) return true;
        for (int i = 0; i < Math.max(this.layers.length, other.layers.length); i++) {
            byte[] a = i < this.layers.length ? this.layers[i] : null;
            byte[] b = i < other.layers.length ? other.layers[i] : null;
            if (!Arrays.equals(a, b)) return false;
        }
        return true;
    }

    void save(CompoundTag tag) {
        for (int i = 0; i < this.layers.length; i++) {
            if (this.layers[i] != null) tag.putByteArray("l" + i, this.layers[i]);
        }
    }

    static IsoBlockLight load(CompoundTag tag, int sections) {
        byte[][] layers = null;
        for (int i = 0; i <= sections; i++) {
            byte[] data = tag.contains("l" + i, net.minecraft.nbt.Tag.TAG_BYTE_ARRAY) ? tag.getByteArray("l" + i) : null;
            if (data == null || data.length != DataLayer.SIZE) continue;
            if (layers == null) layers = new byte[sections + 1][];
            layers[i] = data;
        }
        return layers == null ? EMPTY : new IsoBlockLight(layers);
    }
}
