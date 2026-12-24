package dev.dubhe.map.iso;

/// 单块 2.5D 瓦片的烘焙结果：像素缓冲（ABGR，供 NativeImage 上传）与 1× 表面高度/Z 查表。
public final class IsoTileImage {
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

    public int tileU() {
        return this.tileU;
    }

    public int tileV() {
        return this.tileV;
    }

    public int[] pixels() {
        return this.pixels;
    }

    public boolean isEmpty() {
        return this.empty;
    }

    /// 给定瓦片内地图单位偏移 `(localU, localV)`（0..63），返回命中表面的世界高度；无表面返回 {@link #NO_SURFACE}。
    public short surfaceYAt(int localU, int localV) {
        if (localU < 0 || localU >= IsoProjection.SURFACE_SIZE
                || localV < 0 || localV >= IsoProjection.SURFACE_SIZE) {
            return NO_SURFACE;
        }
        return this.surfaceY[localV * IsoProjection.SURFACE_SIZE + localU];
    }

    /// 给定瓦片内地图单位偏移 `(localU, localV)`（0..63），返回命中表面的世界 Z 坐标。
    public int surfaceZAt(int localU, int localV) {
        if (localU < 0 || localU >= IsoProjection.SURFACE_SIZE
                || localV < 0 || localV >= IsoProjection.SURFACE_SIZE) {
            return 0;
        }
        return this.surfaceZ[localV * IsoProjection.SURFACE_SIZE + localU];
    }

    /// 将任意颜色混合结果转为小端 ABGR（适配 Minecraft `NativeImage`）。
    public static int abgr(int a, int r, int g, int b) {
        return ((a & 0xFF) << 24) | ((b & 0xFF) << 16) | ((g & 0xFF) << 8) | (r & 0xFF);
    }
}
