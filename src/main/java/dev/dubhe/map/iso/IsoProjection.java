package dev.dubhe.map.iso;

/// 固定南向北正交斜投影（俯角 50°）。
///
/// 镜头从南向北俯视：
/// - `u = x`（东为右）
/// - `v = z * sin(pitch) - y * cos(pitch)`（南为下，越高在屏幕越靠上）
///
/// 仅支持单一北朝上视角，省去多朝向旋转缓存与变换开销。
public final class IsoProjection {
    public static final double PITCH_DEGREES = 50.0;
    public static final double SIN = Math.sin(Math.toRadians(PITCH_DEGREES));
    public static final double COS = Math.cos(Math.toRadians(PITCH_DEGREES));

    /// 每块瓦片覆盖的地图单位数（横向 64 格 = 4 个区块）。
    public static final int TILE_UNITS = 64;
    /// 每地图单位对应的烘焙像素数。
    public static final int PIXELS_PER_UNIT = 4;
    /// 单个瓦片的纹理边长（像素）。
    public static final int TILE_PIXELS = TILE_UNITS * PIXELS_PER_UNIT;
    /// 表面高度查表边长（每地图单位 1 个采样点）。
    public static final int SURFACE_SIZE = TILE_UNITS;

    private IsoProjection() {
    }

    public static double u(double worldX) {
        return worldX;
    }

    public static double v(double worldY, double worldZ) {
        return worldZ * SIN - worldY * COS;
    }

    /// 给定地图行坐标 `v` 和高度 `y`，反推对应世界 `z`。
    public static double zAt(double v, double worldY) {
        return (v + worldY * COS) / SIN;
    }

    /// 给定世界 `(x, y, z)` 所在的瓦片 U 索引。
    public static int tileU(double u) {
        return Math.floorDiv((int) Math.floor(u), TILE_UNITS);
    }

    /// 给定地图行坐标 `v` 所在的瓦片 V 索引。
    public static int tileV(double v) {
        return Math.floorDiv((int) Math.floor(v), TILE_UNITS);
    }

    /// 将瓦片坐标 `(tileU, tileV)` 打包为长整型键。
    public static long packTile(int tileU, int tileV) {
        return ((long) tileU << 32) | (tileV & 0xFFFFFFFFL);
    }

    public static int unpackTileU(long key) {
        return (int) (key >> 32);
    }

    public static int unpackTileV(long key) {
        return (int) key;
    }
}
