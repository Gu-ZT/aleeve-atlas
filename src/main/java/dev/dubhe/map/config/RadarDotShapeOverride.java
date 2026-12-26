package dev.dubhe.map.config;

import dev.anvilcraft.lib.v2.config.util.TranslatableEnum;

/// 实体类别的雷达点形状覆盖项；{@link #INHERIT} 继承通用配置。
public enum RadarDotShapeOverride implements TranslatableEnum {
    INHERIT,
    CIRCLE,
    DIAMOND;

    public RadarDotShape resolve(RadarDotShape fallback) {
        return switch (this) {
            case INHERIT -> fallback;
            case CIRCLE -> RadarDotShape.CIRCLE;
            case DIAMOND -> RadarDotShape.DIAMOND;
        };
    }
}
