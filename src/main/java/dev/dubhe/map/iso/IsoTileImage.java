package dev.dubhe.map.iso;

/// 2.5D 瓦片。正交视角下同一格内的横向光线完全相同，纵向仍保留 4 倍采样。
/// 前两层存放静态颜色和光照参数，电影级再附加日照与环境光两层。洞穴按子像素拾取以保留窄路。
public final class IsoTileImage {
    public static final int WIDTH = IsoProjection.TILE_UNITS;
    public static final int HEIGHT = IsoProjection.TILE_PIXELS;
    public static final int PLANE_SIZE = WIDTH * HEIGHT;
    public static final int BASE_PLANES = 2;
    public static final int CINEMATIC_PLANES = 4;
    public static final short NO_SURFACE = Short.MIN_VALUE;

    private final int tileU;
    private final int tileV;
    private final int[] pixels;
    private final short[] surfaceY;
    private final int[] surfaceZ;
    private final boolean empty;

    public IsoTileImage(int tileU, int tileV, int[] pixels, short[] surfaceY, int[] surfaceZ, boolean empty) {
        this.tileU = tileU;
        this.tileV = tileV;
        this.pixels = pixels;
        this.surfaceY = surfaceY;
        this.surfaceZ = surfaceZ;
        this.empty = empty;
    }

    public static IsoTileImage empty(int tileU, int tileV) {
        return new IsoTileImage(tileU, tileV, new int[0], new short[0], new int[0], true);
    }

    public int tileU() {
        return this.tileU;
    }

    public int tileV() {
        return this.tileV;
    }

    public int[] pixels() {
        return this.pixels;
    }

    public boolean samePixels(IsoTileImage other) {
        return java.util.Arrays.equals(this.pixels, other.pixels);
    }

    public int planes() {
        return this.pixels.length / PLANE_SIZE;
    }

    public boolean isEmpty() {
        return this.empty;
    }

    /// 给定瓦片内地图单位偏移 `(localU, localV)`（0..63），返回命中表面的世界高度；无表面返回 {@link #NO_SURFACE}。
    public short surfaceYAt(int localU, int localV) {
        return this.pickY(localU, localV + 0.5);
    }

    /// 给定瓦片内地图单位偏移 `(localU, localV)`（0..63），返回命中表面的世界 Z 坐标。
    public int surfaceZAt(int localU, int localV) {
        return this.pickZ(localU, localV + 0.5);
    }

    private int pickIndex(int x, double v) {
        if (this.empty || x < 0 || x >= WIDTH || !(v >= 0 && v < IsoProjection.TILE_UNITS)) return -1;
        int scale = this.surfaceY.length == PLANE_SIZE ? IsoProjection.PIXELS_PER_UNIT : 1;
        return (int) (v * scale) * WIDTH + x;
    }

    public short pickY(int x, double v) {
        int index = this.pickIndex(x, v);
        return index < 0 ? NO_SURFACE : this.surfaceY[index];
    }

    public int pickZ(int x, double v) {
        int index = this.pickIndex(x, v);
        return index < 0 ? 0 : this.surfaceZ[index];
    }

    /// 将任意颜色混合结果转为小端 ABGR（适配 Minecraft `NativeImage`）。
    public static int abgr(int a, int r, int g, int b) {
        return ((a & 0xFF) << 24) | ((b & 0xFF) << 16) | ((g & 0xFF) << 8) | (r & 0xFF);
    }
}
