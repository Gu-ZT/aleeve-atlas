package dev.dubhe.map.client.map;

import net.minecraft.client.Minecraft;
import net.minecraft.resources.ResourceKey;
import net.minecraft.world.attribute.EnvironmentAttributes;
import net.minecraft.world.level.Level;

/// 两张地图共用的光源参数。仅在提取绘制状态时读取时间，后台瓦片与时刻无关。
final class IsoLighting {
    // 满日照且太阳恰好在地平线的编码不会由 fromSunAngle 产生，仍能放入有符号 short。
    static final int CAVE = 0x3F00;
    static final int NETHER = 0x3F01;
    private static final int FIXED = fromSunAngle(40.0);

    private IsoLighting() {
    }

    static int forView(Minecraft minecraft, ResourceKey<Level> dimension, boolean cave) {
        if (cave) return Level.NETHER.equals(dimension) ? NETHER : CAVE;
        var level = minecraft.level;
        if (level == null || level.dimension().equals(dimension)) return current(minecraft);
        return Level.OVERWORLD.equals(dimension) ? remoteOverworld(level) : FIXED;
    }

    static int current(Minecraft minecraft) {
        var level = minecraft.level;
        if (level == null || !level.dimensionType().hasSkyLight() || level.dimensionType().hasFixedTime()) {
            return FIXED;
        }
        // 与天空使用同一条时间线，支持暂停、时间跳转和自定义昼夜速度。
        return fromSunAngle(level.environmentAttributes().getValue(
                EnvironmentAttributes.SUN_ANGLE, minecraft.gameRenderer.getMainCamera().position()));
    }

    /// 跨维度浏览主世界时只有同步时钟，不能读取玩家所在维度的天空。
    private static int remoteOverworld(Level level) {
        double phase = Math.floorMod(level.getOverworldClockTime() - 6000L, 24000L) / 24000.0;
        double eased = (1.0 - Math.cos(phase * Math.PI)) * 0.5;
        return fromSunAngle((phase * 2.0 + eased) * 120.0);
    }

    /// 低 8 位为仰角斜率 m/(1+m)，接着 6 位为日照强度，第 15 位表示从西侧照射。
    /// 正午为 0°，早晨从东侧照射。入夜由反向的冷色月光接替。
    static int fromSunAngle(double degrees) {
        double angle = Math.toRadians(degrees);
        double height = Math.cos(angle);
        double west = Math.sin(angle);
        double elevation = Math.abs(height) / (Math.abs(height) + Math.abs(west));
        double day = Math.clamp((height + 0.24) / 0.62, 0.0, 1.0);
        int daylight = (int) Math.round(day * day * (3.0 - 2.0 * day) * 63);
        return (int) Math.round(elevation * 255) | (daylight << 8) | (west * height > 0 ? 1 << 14 : 0);
    }
}
