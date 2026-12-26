package dev.dubhe.map.config;

import dev.anvilcraft.lib.v2.config.util.TranslatableEnum;

/// 实体类别的雷达显示模式覆盖项；{@link #INHERIT} 继承通用配置。
public enum RadarDisplayModeOverride implements TranslatableEnum {
    INHERIT,
    ICON,
    DOT,
    HYBRID,
    OFF;

    public RadarDisplayMode resolve(RadarDisplayMode fallback) {
        return switch (this) {
            case INHERIT -> fallback;
            case ICON -> RadarDisplayMode.ICON;
            case DOT -> RadarDisplayMode.DOT;
            case HYBRID -> RadarDisplayMode.HYBRID;
            case OFF -> RadarDisplayMode.OFF;
        };
    }
}
