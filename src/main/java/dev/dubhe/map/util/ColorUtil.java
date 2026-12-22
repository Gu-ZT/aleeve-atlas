package dev.dubhe.map.util;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.util.HexFormat;

/// 颜色解析工具。
public final class ColorUtil {
    private static final Logger LOGGER =
            LoggerFactory.getLogger("aleeve_atlas/util");

    private ColorUtil() {
    }

    /// 解析 RGB、RGBA、RRGGBB 或 RRGGBBAA，转换为渲染使用的 ARGB。输入中的透明度在末尾。
    public static int parseRgba(String hex, int fallback) {
        if (hex == null) {
            return fallback;
        }
        String value = hex.trim();
        int start = value.startsWith("#") ? 1 : 0;
        int digits = value.length() - start;
        if (digits != 3 && digits != 4 && digits != 6 && digits != 8) {
            return fallback;
        }
        int color = 0;
        for (int index = start; index < value.length(); index++) {
            char digit = value.charAt(index);
            if (!HexFormat.isHexDigit(digit)) {
                return fallback;
            }
            int nibble = HexFormat.fromHexDigit(digit);
            color = digits <= 4 ? (color << 8) | (nibble * 17) : (color << 4) | nibble;
        }
        return digits == 3 || digits == 6 ? 0xFF000000 | color : Integer.rotateRight(color, 8);
    }

    /// 解析 `#RRGGBB` 或 `RRGGBB` 形式的颜色；非法输入返回回退色。
    public static int parseHex(String hex, int fallback) {
        if (hex == null) {
            return fallback;
        }
        String value = hex.trim();
        if (value.startsWith("#")) {
            value = value.substring(1);
        }
        if (value.length() != 6) {
            return fallback;
        }
        try {
            return 0xFF000000 | Integer.parseInt(value, 16);
        } catch (NumberFormatException e) {
            LOGGER.warn("Invalid hex color '{}', using fallback", hex, e);
            return fallback;
        }
    }
}
