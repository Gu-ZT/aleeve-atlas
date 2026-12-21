package dev.dubhe.map.client.map;

import dev.dubhe.map.config.ConfigBounds;

/// 全屏世界地图的帧率无关缩放与锚点控制器。
///
/// 在对数缩放空间按真实经过时间指数衰减，避免 20 TPS 步进与连续滚轮重置插值导致的卡顿。
public final class WorldMapZoom {
    static final double TIME_CONSTANT_NANOS = 85_000_000.0;
    private static final double SNAP_LOG_EPSILON = 0.0015;
    private static final long STALE_FRAME_NANOS = 2_000_000_000L;

    public record Camera(double centerX, double centerZ, float pixelsPerChunk) {
    }

    private final double min;
    private final double max;
    private double current;
    private double target;
    private long lastUpdateNanos;
    private boolean hasTimestamp;
    private boolean anchored;
    private double anchorWorldX;
    private double anchorWorldZ;
    private double anchorScreenX;
    private double anchorScreenY;

    public WorldMapZoom(float initial, float min, float max) {
        this.min = min;
        this.max = max;
        double clamped = this.bounded(initial);
        this.current = clamped;
        this.target = clamped;
    }

    public float current() {
        return (float) this.current;
    }

    public float target() {
        return (float) this.target;
    }

    public boolean isAnimating() {
        return this.current != this.target;
    }

    public boolean isAnchored() {
        return this.anchored;
    }

    public void clearAnchor() {
        this.anchored = false;
    }

    public void snapTo(float value, long now) {
        if (Float.isFinite(value)) {
            double clamped = this.bounded(value);
            this.current = clamped;
            this.target = clamped;
        }
        this.anchored = false;
        this.lastUpdateNanos = now;
        this.hasTimestamp = true;
    }

    /// 按当前时间戳推进缩放动画，并在锚点有效时保持锚点世界坐标不变。
    public Camera advance(double centerX, double centerZ, int viewWidth, int viewHeight,
            boolean smooth, long now) {
        if (!this.isAnimating()) {
            this.lastUpdateNanos = now;
            this.hasTimestamp = true;
            this.anchored = false;
            return new Camera(centerX, centerZ, (float) this.current);
        }
        if (!smooth || !this.hasTimestamp || now - this.lastUpdateNanos > STALE_FRAME_NANOS) {
            this.current = this.target;
        } else if (now > this.lastUpdateNanos) {
            double dt = now - this.lastUpdateNanos;
            double decay = Math.exp(-dt / TIME_CONSTANT_NANOS);
            double logCurrent = Math.log(this.current);
            double logTarget = Math.log(this.target);
            double nextLog = logTarget + (logCurrent - logTarget) * decay;
            if (Math.abs(logTarget - nextLog) <= SNAP_LOG_EPSILON) {
                this.current = this.target;
            } else {
                this.current = this.bounded(Math.exp(nextLog));
            }
        }
        this.lastUpdateNanos = now;
        this.hasTimestamp = true;
        double nextCenterX = centerX;
        double nextCenterZ = centerZ;
        if (this.anchored) {
            nextCenterX = this.anchorWorldX - (this.anchorScreenX - viewWidth / 2.0) / this.current;
            nextCenterZ = this.anchorWorldZ - (this.anchorScreenY - viewHeight / 2.0) / this.current;
            if (!this.isAnimating()) {
                this.anchored = false;
            }
        }
        return new Camera(nextCenterX, nextCenterZ, (float) this.current);
    }

    /// 处理一次滚轮缩放输入：先推进现有动画到当前时刻，再叠加新目标并更新锚点。
    public Camera scroll(double centerX, double centerZ, int viewWidth, int viewHeight,
            double anchorScreenX, double anchorScreenY, double factor, boolean smooth, long now) {
        Camera synced = this.advance(centerX, centerZ, viewWidth, viewHeight, smooth, now);
        double worldX = synced.centerX() + (anchorScreenX - viewWidth / 2.0) / this.current;
        double worldZ = synced.centerZ() + (anchorScreenY - viewHeight / 2.0) / this.current;
        this.target = this.bounded(this.target * factor);
        this.anchorWorldX = worldX;
        this.anchorWorldZ = worldZ;
        this.anchorScreenX = anchorScreenX;
        this.anchorScreenY = anchorScreenY;
        this.lastUpdateNanos = now;
        this.hasTimestamp = true;
        if (!smooth) {
            this.current = this.target;
            this.anchored = false;
            double nextX = worldX - (anchorScreenX - viewWidth / 2.0) / this.current;
            double nextZ = worldZ - (anchorScreenY - viewHeight / 2.0) / this.current;
            return new Camera(nextX, nextZ, (float) this.current);
        }
        this.anchored = this.current != this.target;
        return synced;
    }

    public double targetCenterX(double fallbackCenterX, int viewWidth) {
        if (this.anchored) {
            return this.anchorWorldX - (this.anchorScreenX - viewWidth / 2.0) / this.target;
        }
        return fallbackCenterX;
    }

    public double targetCenterZ(double fallbackCenterZ, int viewHeight) {
        if (this.anchored) {
            return this.anchorWorldZ - (this.anchorScreenY - viewHeight / 2.0) / this.target;
        }
        return fallbackCenterZ;
    }

    private double bounded(double value) {
        return Double.isFinite(value) ? ConfigBounds.clamp(value, this.min, this.max) : this.min;
    }
}
