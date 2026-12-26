package dev.dubhe.map.config;

import dev.anvilcraft.lib.v2.config.util.TranslatableEnum;

/// 路径点标签显示策略：始终显示、仅准星指向/悬停时显示，或隐藏。
public enum WaypointLabelDisplay implements TranslatableEnum {
    ALWAYS,
    LOOKING_AT,
    OFF;

    public boolean visible(boolean lookingAt) {
        return this == ALWAYS || (this == LOOKING_AT && lookingAt);
    }
}
