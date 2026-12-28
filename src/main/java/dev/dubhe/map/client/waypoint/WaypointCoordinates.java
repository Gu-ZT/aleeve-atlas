package dev.dubhe.map.client.waypoint;

import net.minecraft.core.BlockPos;
import org.jspecify.annotations.Nullable;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.text.Normalizer;
import java.util.List;
import java.util.regex.Pattern;

/// 从聊天、调试信息或传送指令中提取一组绝对方块坐标。
final class WaypointCoordinates {
    private static final String NUMBER = "([+-]?(?:[0-9]{1,10}(?:\\.[0-9]{1,20})?|\\.[0-9]{1,20}))";
    private static final String PUNCTUATION = "\\s*+[,、;/|]\\s*+";
    private static final String SEPARATOR = "(?:" + PUNCTUATION + "|\\s++)";
    private static final String TRIPLE = NUMBER + SEPARATOR + NUMBER + SEPARATOR + NUMBER;
    private static final String START = "(?iU)(?<![a-z0-9_.+~^\\-])";
    private static final String END = "(?![a-z0-9_]|\\.[0-9])";
    private static final String AXIS_VALUE = "[\"']?\\s*+(?:坐标)?\\s*+[:=]?\\s*+" + NUMBER;
    // 优先匹配明确标出的坐标；普通文本只接受相邻的三个数字，不能跨过任意文字拼凑。
    private static final List<Pattern> FORMATS = List.of(
            Pattern.compile("(?iU)(?<![a-z0-9_])x" + AXIS_VALUE + SEPARATOR + "?[\"']?y"
                    + AXIS_VALUE + SEPARATOR + "?[\"']?z" + AXIS_VALUE + END),
            Pattern.compile("(?iU)(?:xyz|坐标|coordinates?|block|(?:tp|teleport)\\s++(?:[@a-z_]\\w*\\s++)?)"
                    + "\\s*+[:=]?\\s*+[(\\[]?\\s*+" + TRIPLE + END),
            // 例如“队伍 2 -123, 64, 456”，先尝试有两个标点分隔的完整坐标。
            Pattern.compile(START + NUMBER + PUNCTUATION + NUMBER + PUNCTUATION + NUMBER + END),
            Pattern.compile(START + TRIPLE + END));

    private WaypointCoordinates() {
    }

    static @Nullable BlockPos find(String clipboard) {
        String text = Normalizer.normalize(clipboard, Normalizer.Form.NFKC).replace('−', '-');
        for (Pattern pattern : FORMATS) {
            var match = pattern.matcher(text);
            while (match.find()) {
                try {
                    return new BlockPos(block(match.group(1)), block(match.group(2)), block(match.group(3)));
                } catch (ArithmeticException ignored) {
                    // 整数溢出时继续搜索下一组，避免截断或饱和为错误坐标。
                }
            }
        }
        return null;
    }

    private static int block(String number) {
        return new BigDecimal(number).setScale(0, RoundingMode.FLOOR).intValueExact();
    }
}
