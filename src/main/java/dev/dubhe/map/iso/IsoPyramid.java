package dev.dubhe.map.iso;

import java.nio.IntBuffer;
import java.util.Arrays;

/// 与 iso_reduce.csh 共用的时间无关降采样格式。左侧 64²，右侧依次为 32² 到 4²。
/// 三个平面为预乘颜色与覆盖率、七个日照方向的可见度、局部发光强度。
public final class IsoPyramid {
    public static final int SIDE = IsoTileImage.WIDTH;
    public static final int WIDTH = SIDE + SIDE / 2;
    public static final int HEIGHT = SIDE * 3;
    public static final int MAX_LEVEL = 4;
    private static final int PLANE = WIDTH * SIDE;
    private static final float[] SLOPE = { 0.211325F, 0.456256F, 0.681985F, 1.0F,
            0.681985F, 0.456256F, 0.211325F };
    private final float[] values = new float[12];

    public static int offsetX(int level) {
        return level == 0 ? 0 : SIDE;
    }

    public static int offsetY(int level) {
        return level == 0 ? 0 : SIDE - ((SIDE * 2) >> level);
    }

    /// 缺少计算着色器时用同样的覆盖权重。索引、位标志与光弧必须拆开后再累加。
    public void reduce(IsoTileImage tile, IntBuffer output) {
        int[] pixels = tile.pixels();
        for (int y = 0; y < SIDE; y++) {
            for (int x = 0; x < SIDE; x++) {
                Arrays.fill(this.values, 0);
                for (int i = 0; i < 4; i++) this.gather(pixels, (4 * y + i) * SIDE + x);
                for (int plane = 0; plane < 3; plane++) {
                    int base = plane * 4;
                    output.put(plane * PLANE + y * WIDTH + x, IsoTileImage.abgr(
                            encode(this.values[base + 3]), encode(this.values[base]),
                            encode(this.values[base + 1]), encode(this.values[base + 2])));
                }
            }
        }
        for (int level = 1; level <= MAX_LEVEL; level++) {
            int src = offsetY(level - 1) * WIDTH + offsetX(level - 1);
            int dst = offsetY(level) * WIDTH + offsetX(level);
            int n = SIDE >> level;
            for (int plane = 0; plane < 3; plane++) {
                for (int y = 0; y < n; y++) for (int x = 0; x < n; x++) {
                    int i = plane * PLANE + src + 2 * (y * WIDTH + x);
                    int a = output.get(i), b = output.get(i + 1);
                    int c = output.get(i + WIDTH), d = output.get(i + WIDTH + 1);
                    int color = 0;
                    for (int shift = 0; shift < 32; shift += 8) {
                        int sum = (a >>> shift & 255) + (b >>> shift & 255) + (c >>> shift & 255) + (d >>> shift & 255);
                        color |= ((sum + 2) >> 2) << shift;
                    }
                    output.put(plane * PLANE + dst + y * WIDTH + x, color);
                }
            }
        }
    }

    private static int encode(float sum) {
        return Math.min(255, Math.round(sum * 63.75F));
    }

    private void gather(int[] pixels, int i) {
        int color = pixels[i];
        int edge = color >>> 24;
        if (edge == 0) return;
        int light = pixels[i + IsoTileImage.PLANE_SIZE];
        int extra = pixels.length == 4 * IsoTileImage.PLANE_SIZE ? pixels[i + 3 * IsoTileImage.PLANE_SIZE] : 0;
        int kind = extra >>> 30;
        int arc = kind == 0 ? 0 : pixels[i + 2 * IsoTileImage.PLANE_SIZE];
        boolean special = edge != 255 && (edge & 128) != 0;
        int code = light >>> 24;
        float ao = special ? 0 : ((code >> 4) + (code & 15)) / 90F;
        float face = (light & 0x800000) == 0 ? 0.44F : 1;
        float power = (light >> 16 & 15) / 15F;
        if (special && (code >> 4) == (code & 15)) power = Math.max(power, code / 255F);
        float fraction = (edge & 4) != 0 ? 1 : 0.25F * Integer.bitCount(edge & 3);
        float ink = edge == 255 ? 0 : fraction * ((edge & 127) >> 3) / 31F * (kind == 0 ? 1 : 0.68F);
        for (int c = 0; c < 3; c++) {
            float value = (color >> (c * 8) & 255) / 255F * (1 - ink);
            float indirect = (extra >> (c * 8) & 255) / 255F;
            if (kind == IsoCinematicLighting.WATER) {
                float sky = (arc >>> 28) / 15F;
                float reflection = (float) Math.sqrt(indirect * (1 - sky)) + sky * (0.52F + 0.16F * c);
                value += 0.12F * (reflection - value);
            } else if (kind != 0) {
                float sky = (extra >>> 24 & 63) / 63F;
                value *= (float) Math.sqrt(0.33F + 0.67F * sky + indirect * 0.96F) * (1 - 0.68F * ao);
            } else {
                value *= 1 - ao;
            }
            this.values[c] += value;
        }
        this.values[3]++;
        for (int j = 0; j < 7; j++) {
            float visibility;
            if (kind != 0) {
                int k = (j * 5 + 1) / 3;
                int nibble = k < 4 ? light >>> (k * 4) : arc >>> ((k - 4) * 4);
                visibility = (nibble & 15) / 15F;
            } else {
                int h = (j < 3 ? light : light >> 8) & 255;
                float t = h == 255 ? 0 : Math.clamp((SLOPE[j] - h / 255F + 0.03F) / 0.06F, 0, 1);
                visibility = t * t * (3 - 2 * t);
            }
            this.values[4 + j] += face * visibility;
        }
        this.values[11] += power;
    }
}
