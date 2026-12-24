package dev.dubhe.map.client.radar;

import dev.dubhe.map.config.AtlasClientConfig;
import dev.dubhe.map.team.TeamProviders;
import dev.dubhe.map.util.ColorUtil;
import net.minecraft.client.Minecraft;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.player.Player;

/// 实体雷达的配色与显隐规则。
///
/// 配色取自客户端配置的 HEX 字符串，玩家可在设置中自定义并逐类开关。
public final class RadarStyle {
    private RadarStyle() {
    }

    /// 该类别当前是否启用。
    public static boolean visible(AtlasClientConfig.Radar.Categories categories,
            RadarCategory category) {
        return switch (category) {
            case PLAYER -> categories.showPlayers;
            case HOSTILE -> categories.showHostiles;
            case FRIENDLY -> categories.showFriendly;
            case AMBIENT -> categories.showAmbient;
            case ITEM -> categories.showItems;
            case MISC -> categories.showMisc;
        };
    }

    /// 该类别的标记颜色（ARGB）。
    public static int color(AtlasClientConfig.Radar.Categories categories, RadarCategory category,
            Entity entity) {
        String hex = switch (category) {
            case PLAYER -> isTeammate(entity) ? categories.teamPlayerColor
                    : categories.otherPlayerColor;
            case HOSTILE -> categories.hostileColor;
            case FRIENDLY -> categories.friendlyColor;
            case AMBIENT -> categories.ambientColor;
            case ITEM -> categories.itemColor;
            case MISC -> categories.miscColor;
        };
        return ColorUtil.parseHex(hex, defaultColor(category));
    }

    /// 同队判定：经队伍适配层决定，默认对接原版计分板队伍。
    public static boolean isTeammate(Entity entity) {
        Minecraft minecraft = Minecraft.getInstance();
        if (!(entity instanceof Player player) || minecraft.player == null
                || player == minecraft.player) {
            return false;
        }
        return TeamProviders.active()
                .sameTeam(minecraft.player.getUUID(), player.getUUID());
    }

    /// 单类实体解析后的最终雷达显示样式。
    public record ResolvedCategory(dev.dubhe.map.config.RadarDisplayMode displayMode,
            dev.dubhe.map.config.RadarNameDisplay nameDisplay,
            dev.dubhe.map.config.RadarDotShape dotShape,
            int dotSize) {
    }

    /// 当通用模式为 OFF 且所有可单独覆盖的类别均继承或关闭时，可整体跳过雷达渲染。
    public static boolean anyCategoryActive(AtlasClientConfig.Radar radar) {
        if (radar.displayMode != dev.dubhe.map.config.RadarDisplayMode.OFF) {
            return true;
        }
        return isOverrideActive(radar.categories.players)
                || isOverrideActive(radar.categories.hostiles)
                || isOverrideActive(radar.categories.friendly)
                || isOverrideActive(radar.categories.items);
    }

    private static boolean isOverrideActive(AtlasClientConfig.Radar.CategoryOverride override) {
        return override != null
                && override.displayMode != dev.dubhe.map.config.RadarDisplayModeOverride.INHERIT
                && override.displayMode != dev.dubhe.map.config.RadarDisplayModeOverride.OFF;
    }

    /// 解析指定实体类别的显示模式、名称显示、雷达点形状与大小；未覆盖项继承通用配置。
    public static ResolvedCategory resolve(AtlasClientConfig.Radar radar, RadarCategory category) {
        AtlasClientConfig.Radar.CategoryOverride override = switch (category) {
            case PLAYER -> radar.categories.players;
            case HOSTILE -> radar.categories.hostiles;
            case FRIENDLY -> radar.categories.friendly;
            case ITEM -> radar.categories.items;
            case AMBIENT, MISC -> null;
        };
        int defaultSize = dev.dubhe.map.config.ConfigBounds.clamp(radar.dotSize, 2, 12);
        if (override == null) {
            return new ResolvedCategory(radar.displayMode, radar.nameDisplay, radar.dotShape, defaultSize);
        }
        dev.dubhe.map.config.RadarDisplayMode mode = override.displayMode.resolve(radar.displayMode);
        dev.dubhe.map.config.RadarNameDisplay nameDisplay = override.nameDisplay.resolve(radar.nameDisplay);
        dev.dubhe.map.config.RadarDotShape dotShape = override.dotShape.resolve(radar.dotShape);
        int dotSize = override.dotSize <= 0
                ? defaultSize
                : dev.dubhe.map.config.ConfigBounds.clamp(override.dotSize, 2, 12);
        return new ResolvedCategory(mode, nameDisplay, dotShape, dotSize);
    }

    private static int defaultColor(RadarCategory category) {
        return switch (category) {
            case PLAYER -> 0xFFFFFFFF;
            case HOSTILE -> 0xFFFF5555;
            case FRIENDLY -> 0xFF7CFC00;
            case AMBIENT -> 0xFFB0B0B0;
            case ITEM -> 0xFFFF55FF;
            case MISC -> 0xFF9B59B6;
        };
    }
}
