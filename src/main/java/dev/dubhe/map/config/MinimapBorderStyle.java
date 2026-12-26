package dev.dubhe.map.config;

import dev.anvilcraft.lib.v2.config.util.TranslatableEnum;

/// 小地图边框风格。
public enum MinimapBorderStyle implements TranslatableEnum {
    SOLID,
    VANILLA,
    FADE;

    /// 旧边框从内缩 4 像素处到外扩 3 像素处的中点，单侧宽度为 (4 + 3) / 2。
    public static final double DEFAULT_WIDTH = 3.5;
    public static final double MAX_WIDTH = 32.0;
    public static final int DEFAULT_COLOR = 0xFF0F0F0F;
}
