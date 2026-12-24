package dev.dubhe.map.config;

import dev.anvilcraft.lib.v2.config.util.TranslatableEnum;

/// 实体类别的雷达名称显示覆盖项；{@link #INHERIT} 继承通用配置。
public enum RadarNameDisplayOverride implements TranslatableEnum {
    INHERIT,
    OFF,
    ALWAYS,
    HOLD_PLAYER_LIST;

    public RadarNameDisplay resolve(RadarNameDisplay fallback) {
        return switch (this) {
            case INHERIT -> fallback;
            case OFF -> RadarNameDisplay.OFF;
            case ALWAYS -> RadarNameDisplay.ALWAYS;
            case HOLD_PLAYER_LIST -> RadarNameDisplay.HOLD_PLAYER_LIST;
        };
    }
}
