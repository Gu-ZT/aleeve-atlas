package dev.dubhe.map.iso;

import java.util.Arrays;

import static dev.dubhe.map.iso.IsoTileBaker.SHADOW_REACH;
import static dev.dubhe.map.iso.IsoTileBaker.SKY_REACH;
import static dev.dubhe.map.iso.IsoTileImage.PLANE_SIZE;

/// 只在电影级后台烘焙时使用。所有方向在世界空间固定，换瓦片、移动地图或改变时间都不会改变样本。
/// 太阳轨迹上每隔 15° 存一个横跨日面的可见度，显示时再沿轨迹插值，正午东西两侧共享同一个值。
final class IsoCinematicLighting {
    static final int DIFFUSE = 1;
    static final int LEAVES = 2;
    static final int WATER = 3;
    private static final int SUN_STEPS = 11;
    private static final int SKY_SAMPLES = 12;
    private static final float EPSILON = 0.003F;
    // 最偏南北的日光射线覆盖 40 * 0.13 格，低于已有的 8 格刷新余量。
    private static final float SUN_RADIUS = 0.13F;
    private static final float[] SUN_X = new float[SUN_STEPS];
    private static final float[] SUN_Y = new float[SUN_STEPS];
    private static final float[] U = new float[SKY_SAMPLES];
    private static final float[] V = new float[SKY_SAMPLES];
    private static final float[] N = new float[SKY_SAMPLES];

    static {
        for (int i = 0; i < SUN_STEPS; i++) {
            double angle = Math.toRadians(15 * (i + 1));
            SUN_X[i] = i == 5 ? 0 : (float) Math.cos(angle);
            SUN_Y[i] = (float) Math.sin(angle);
        }
        // 余弦加权半球，成对镜像使开阔面的弯曲法线无偏。
        for (int i = 0; i < SKY_SAMPLES; i += 2) {
            double r = Math.sqrt((i + 1.0) / SKY_SAMPLES);
            double phi = i * 1.1999816148643265 + 0.35;
            U[i] = (float) (r * Math.cos(phi));
            V[i] = (float) (r * Math.sin(phi));
            N[i] = N[i + 1] = (float) Math.sqrt(1 - r * r);
            U[i + 1] = -U[i];
            V[i + 1] = -V[i];
        }
    }

    private final IsoTileBaker scene;
    private final IsoBlockLooks looks;
    // 烘焙沿 X 逐列进行。每四列共用一组高度上界，Z 槽位绕回时以坐标核对。
    private final int[] rows = new int[128];
    private final float[] ceilings = new float[4 * this.rows.length];
    private int groupX = Integer.MAX_VALUE;
    private int lastX;
    private int lastZ;
    private float lastY = Float.NaN;
    private int lastMaterial;
    private long arc;
    private int ambient;
    private int bent;

    // 单条次级光线的首个命中。与主射线分开，不能改动地形颜色、深度、拾取和方块光。
    private int hit;
    private int hitX;
    private int hitY;
    private int hitZ;
    private boolean hitTop;
    private float distance;

    IsoCinematicLighting(IsoTileBaker scene, IsoBlockLooks looks) {
        this.scene = scene;
        this.looks = looks;
    }

    void bake(int[] pixels, int index, int x, int blockY, int z, float y, boolean top, double localZ) {
        int id = this.scene.stateIdAt(x, blockY, z);
        byte kind = this.looks.kind(id);
        boolean water = top && kind == IsoBlockLooks.WATER;
        int material = water ? WATER : kind == IsoBlockLooks.SOLID && this.looks.foliage(id) ? LEAVES : DIFFUSE;
        float sy = y + (top ? EPSILON : 0);
        float sz = top ? 0.5F : 1 + EPSILON;
        // 顶面的纵向子像素共用光照，侧面保留逐行变化。水面倒影按实际入射点单独取样。
        if (!top || x != this.lastX || z != this.lastZ || y != this.lastY || material != this.lastMaterial) {
            this.lastX = x;
            this.lastZ = z;
            this.lastY = top ? y : Float.NaN;
            this.lastMaterial = material;
            this.arc = this.scene.cave ? 0 : this.sunArc(x, sy, z, sz);
            if (!water) {
                this.hemisphere(x, sy, z, sz, top, material);
            }
        }
        if (water) this.reflection(x, sy, z, (float) Math.clamp(localZ, 0.0, 0.999));
        // 层 1 的 RG 和层 2 的低 28 位共 11 个半字节。层 1 的 BA 仍留给 AO、玻璃和方块光。
        pixels[index + PLANE_SIZE] = (pixels[index + PLANE_SIZE] & 0xFFFF0000) | ((int) this.arc & 0xFFFF);
        pixels[index + 2 * PLANE_SIZE] = (int) (this.arc >>> 16) | (this.bent << 28);
        pixels[index + 3 * PLANE_SIZE] = this.ambient;
    }

    private long sunArc(int x, float y, int z, float sz) {
        int baseX = x & ~3;
        int baseZ = z & ~3;
        if (baseX != this.groupX) {
            this.groupX = baseX;
            Arrays.fill(this.rows, Integer.MAX_VALUE);
        }
        int slot = (baseZ >> 2) & (this.rows.length - 1);
        int offset = slot * 4;
        if (this.rows[slot] != baseZ) {
            this.rows[slot] = baseZ;
            for (int level = 0; level < 4; level++) {
                int radius = SHADOW_REACH >> level;
                int spread = (int) Math.ceil(1 + radius * SUN_RADIUS);
                this.ceilings[offset + level] = this.scene.maximumTop(baseX, baseZ, radius, spread);
            }
        }
        float rise = this.ceilings[offset] - y;
        if (rise <= 0) return 0xFFFFFFFFFFFL;
        long result = 0;
        for (int i = 0; i < SUN_STEPS; i++) {
            float dx = SUN_X[i];
            float dy = SUN_Y[i];
            // 若光线在进入外圈之前已经高于整个外圈，就只需检查更小的内圈。
            float reach = Math.min(SHADOW_REACH, rise / dy);
            for (int level = 1; level < 4 && reach <= (SHADOW_REACH >> level); level++) {
                reach = (this.ceilings[offset + level] - y) / dy;
            }
            if (reach <= 0) {
                result |= 15L << (4 * i);
                continue;
            }
            float center = this.trace(x, y, z, sz, dx, dy, 0, reach, true);
            float north = this.trace(x, y, z, sz, dx, dy, -SUN_RADIUS, reach, true);
            float south = this.trace(x, y, z, sz, dx, dy, SUN_RADIUS, reach, true);
            result |= (long) Math.round(7 * center + 4 * (north + south)) << (4 * i);
        }
        return result;
    }

    private void hemisphere(int x, float y, int z, float sz, boolean top, int material) {
        if (top && this.scene.aboveNeighbors(x, (int) Math.floor(y), z)) {
            this.ambient = ((material << 6) | 63) << 24;
            this.bent = 8;
            return;
        }
        float sky = 0;
        float openX = 0;
        float red = 0;
        float green = 0;
        float blue = 0;
        for (int i = 0; i < SKY_SAMPLES; i++) {
            float dy = top ? N[i] : V[i];
            float dz = top ? V[i] : N[i];
            this.trace(x, y, z, sz, U[i], dy, dz, SKY_REACH, false);
            if (this.hit < 0) {
                if (dy > 0) {
                    sky += 0.75F + 0.375F * dy;
                    openX += U[i];
                }
                continue;
            }
            // 只接收首个可见表面的漫反射。用反射点上方的遮挡和面向估算入射天光，避免封闭室内漏光。
            float cover = Math.max(0, this.scene.columnTop(this.hitX, this.hitZ) - this.hitY - 1);
            float source = (this.hitTop ? 1.0F : 0.52F) / (1 + 0.9F * cover);
            float weight = source / (1 + 0.035F * this.distance * this.distance);
            float[] rgb = this.reflectedColor();
            red += weight * rgb[0];
            green += weight * rgb[1];
            blue += weight * rgb[2];
        }
        this.bent = Math.clamp(8 + Math.round(24 * openX / SKY_SAMPLES), 0, 15);
        int visibility = Math.min(63, Math.round(63 * sky / SKY_SAMPLES));
        this.ambient = IsoTileImage.abgr((material << 6) | visibility,
                bounce(red), bounce(green), bounce(blue));
    }

    private static int bounce(float sum) {
        return Math.min(255, Math.round(sum * (510.0F / SKY_SAMPLES)));
    }

    private void reflection(int x, float y, int z, float sz) {
        float red = 0;
        float green = 0;
        float blue = 0;
        int sky = 0;
        // 入射方向关于水平面镜像。用一个小锥体模糊远处倒影，不读屏幕或相邻瓦片的纹理。
        for (int i = -1; i <= 1; i++) {
            float dx = i * 0.12F;
            float dz = (float) -IsoProjection.COS + i * 0.075F;
            this.trace(x, y, z, sz, dx, (float) IsoProjection.SIN, dz, SKY_REACH, false);
            if (this.hit < 0) {
                sky++;
                continue;
            }
            float[] color = this.reflectedColor();
            red += color[0];
            green += color[1];
            blue += color[2];
        }
        // 水面复用弯曲法线位保存天空比例。
        this.bent = sky * 5;
        this.ambient = IsoTileImage.abgr(WATER << 6, Math.round(red * 85),
                Math.round(green * 85), Math.round(blue * 85));
    }

    private float[] reflectedColor() {
        int light = this.scene.reflectedLight(this.hit, this.hitX, this.hitZ);
        return this.scene.reflectedColor(this.hit, this.hitX, this.hitZ, this.hitTop, light);
    }

    /// 从格心的局部坐标起步，避免大世界坐标的浮点精度损失。日光积累穿过叶片的实际光程。
    private float trace(int x, float y, int z, float sz, float dx, float dy, float dz, float reach, boolean sun) {
        this.hit = -1;
        int by = (int) Math.floor(y);
        int sx = dx > 0 ? 1 : -1;
        int sy = dy > 0 ? 1 : -1;
        int stepZ = dz > 0 ? 1 : -1;
        float ix = 1 / Math.abs(dx);
        float iy = 1 / Math.abs(dy);
        float iz = 1 / Math.abs(dz);
        float tx = 0.5F * ix;
        float ty = (dy > 0 ? by + 1 - y : y - by) * iy;
        float tz = (dz > 0 ? 1 - sz : sz) * iz;
        if (sz >= 1) {
            z++;
            tz = (dz > 0 ? 2 - sz : sz - 1) * iz;
        }
        float t = 0;
        float leaves = 0;
        boolean fromAbove = false;
        while (t < reach) {
            float end = Math.min(reach, Math.min(tx, Math.min(ty, tz)));
            if (this.scene.columnTop(x, z) > by) {
                int id = this.scene.stateIdAt(x, by, z);
                if (id >= 0 && this.scene.reflects(id)) {
                    float plane = (by + this.looks.topHeight(id) - y) / dy;
                    float near = dy > 0 ? t : Math.max(t, plane);
                    float far = dy > 0 ? Math.min(end, plane) : end;
                    if (far > near + 0.0001F) {
                        if (!sun || !this.looks.foliage(id)) {
                            this.hit = id;
                            this.hitX = x;
                            this.hitY = by;
                            this.hitZ = z;
                            this.hitTop = fromAbove || near > t;
                            this.distance = near;
                            return 0;
                        }
                        leaves += far - near;
                        if (leaves > 3.2F) return 0;
                    }
                }
            }
            t = end;
            if (t >= reach) break;
            fromAbove = false;
            if (tx == end) {
                x += sx;
                tx += ix;
            } else if (ty == end) {
                by += sy;
                ty += iy;
                fromAbove = sy < 0;
            } else {
                z += stepZ;
                tz += iz;
            }
        }
        return leaves == 0 ? 1 : (float) Math.exp(-leaves * 1.04F);
    }
}
