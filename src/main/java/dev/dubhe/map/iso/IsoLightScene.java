package dev.dubhe.map.iso;

import it.unimi.dsi.fastutil.ints.IntArrayList;
import it.unimi.dsi.fastutil.longs.Long2IntOpenHashMap;

import java.nio.ByteBuffer;
import java.util.Arrays;

import static dev.dubhe.map.iso.IsoTileImage.PLANE_SIZE;

/// 单次烘焙的只读输入。与 iso_lighting.csh 共用 32 位字布局，所有浮点位置均为列内偏移。
/// 表头后是每像素的命中记录、每列的索引、紧凑的垂直区段和去重后的材质。
public final class IsoLightScene {
    private static final int BORDER = IsoTileBaker.SHADOW_REACH;
    private static final int COLS = IsoTileImage.WIDTH + 2 * BORDER;
    private static final int REACH = IsoTileBaker.SKY_REACH + 1;
    private static final int COLUMNS = 1 + 3 * PLANE_SIZE;
    private final IntArrayList data = new IntArrayList(180_000);
    private final Long2IntOpenHashMap materials = new Long2IntOpenHashMap();
    private int[] low = new int[0];
    private int[] high = new int[0];
    private int originX;
    private int originZ;
    private final long[] recentKeys = new long[256];
    private final int[] recentOffsets = new int[256];

    void begin(int x, int z, int rows) {
        this.originX = x - BORDER;
        this.originZ = z;
        if (this.low.length < rows) {
            this.low = new int[rows];
            this.high = new int[rows];
        }
        Arrays.fill(this.low, Integer.MAX_VALUE);
        Arrays.fill(this.high, Integer.MIN_VALUE);
        this.materials.clear();
        Arrays.fill(this.recentOffsets, 0);
        this.data.clear();
        this.data.size(COLUMNS + rows * COLS);
        this.data.set(0, rows);
    }

    void hit(IsoTileBaker baker, IsoBlockLooks looks, int pixel, int x, int by, int z,
            float y, boolean top, double localZ) {
        int id = baker.stateIdAt(x, by, z);
        byte kind = looks.kind(id);
        int material = top && kind == IsoBlockLooks.WATER ? IsoCinematicLighting.WATER
                : kind == IsoBlockLooks.SOLID && looks.foliage(id) ? IsoCinematicLighting.LEAVES
                : IsoCinematicLighting.DIFFUSE;
        int row = z - this.originZ;
        int base = 1 + pixel * 3;
        int floor = (int) Math.floor(y + (top ? 0.003F : 0));
        int flags = material | (top ? 4 : 0) | (top && baker.aboveNeighbors(x, floor, z) ? 8 : 0);
        this.data.set(base, (row << 4) | flags | (baker.cave ? Integer.MIN_VALUE : 0));
        this.data.set(base + 1, Float.floatToRawIntBits(y));
        this.data.set(base + 2, Float.floatToRawIntBits((float) Math.clamp(localZ, 0.0, 0.999)));
        // 日光只向上，半球和反射在 8 格内。仅打包次级射线可能经过的高度范围。
        this.low[row] = Math.min(this.low[row], floor - IsoTileBaker.SKY_REACH);
        this.high[row] = Math.max(this.high[row], floor + (baker.cave ? REACH : BORDER));
    }

    void pack(IsoTileBaker baker, IsoBlockLooks looks) {
        int rows = this.data.getInt(0);
        for (int row = 0; row < rows; row++) {
            int bottom = Integer.MAX_VALUE;
            int ceiling = Integer.MIN_VALUE;
            for (int r = Math.max(0, row - REACH); r <= Math.min(rows - 1, row + REACH); r++) {
                bottom = Math.min(bottom, this.low[r]);
                ceiling = Math.max(ceiling, this.high[r]);
            }
            if (bottom > ceiling) continue;
            int z = this.originZ + row;
            int margin = baker.cave ? BORDER - REACH : 0;
            for (int col = margin; col < COLS - margin; col++) {
                int x = this.originX + col;
                float top = baker.columnTop(x, z);
                if (top <= bottom) continue;
                int last = Math.min(ceiling, (int) Math.ceil(top) - 1);
                int offset = this.data.size();
                this.data.set(COLUMNS + row * COLS + col, offset);
                this.data.add(Float.floatToRawIntBits(top));
                this.data.add(bottom);
                this.data.add(last);
                this.data.size(offset + 4 + last - bottom);
                for (int y = bottom; y <= last; y++) {
                    int id = baker.stateIdAt(x, y, z);
                    if (id < 0 || !baker.reflects(id)) continue;
                    int tint = looks.tint(id);
                    int color = tint > 0 ? baker.biomeTints(x, z)[tint] : 0;
                    int light = baker.reflectedLight(id, x, z);
                    long key = ((long) id << 32) | (light << 24) | (color & 0xFFFFFFL);
                    int slot = (id ^ color) & 255;
                    int index = this.recentKeys[slot] == key ? this.recentOffsets[slot] : 0;
                    if (index == 0) index = this.materials.get(key);
                    if (index == 0) {
                        index = this.data.size();
                        this.materials.put(key, index);
                        float h = looks.topHeight(id);
                        this.data.add(Float.floatToRawIntBits(looks.foliage(id) ? -h : h));
                        this.rgb(baker.reflectedColor(id, x, z, true, light));
                        this.rgb(baker.reflectedColor(id, x, z, false, light));
                    }
                    this.recentKeys[slot] = key;
                    this.recentOffsets[slot] = index;
                    this.data.set(offset + 3 + y - bottom, index);
                }
            }
        }
    }

    private void rgb(float[] color) {
        for (float c : color) this.data.add(Float.floatToRawIntBits(c));
    }

    public int bytes() {
        return this.data.size() * Integer.BYTES;
    }

    public void writeTo(ByteBuffer buffer) {
        buffer.asIntBuffer().put(this.data.elements(), 0, this.data.size());
    }
}
