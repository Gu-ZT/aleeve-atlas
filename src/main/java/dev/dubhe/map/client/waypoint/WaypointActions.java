package dev.dubhe.map.client.waypoint;

import net.minecraft.client.Minecraft;
import net.minecraft.core.BlockPos;
import net.minecraft.resources.ResourceKey;
import net.minecraft.world.level.Level;

/// 路径点传送与聊天坐标操作。
public final class WaypointActions {
    private WaypointActions() {
    }

    public static void teleport(BlockPos pos) {
        teleport(null, pos);
    }

    public static void teleport(ResourceKey<Level> dimension, BlockPos pos) {
        Minecraft minecraft = Minecraft.getInstance();
        if (minecraft.player != null) {
            if (minecraft.level != null && dimension != null && !dimension.equals(minecraft.level.dimension())) {
                minecraft.player.connection.sendCommand("execute in %s run tp @s %d %d %d".formatted(
                        dimension.identifier(), pos.getX(), pos.getY(), pos.getZ()));
            } else {
                minecraft.player.connection.sendCommand("tp @s %d %d %d".formatted(
                        pos.getX(), pos.getY(), pos.getZ()));
            }
            minecraft.gui.setScreen(null);
        }
    }

    public static void shareCoordinates(BlockPos pos) {
        Minecraft minecraft = Minecraft.getInstance();
        if (minecraft.player != null) {
            minecraft.player.connection.sendChat("%d %d %d".formatted(
                    pos.getX(), pos.getY(), pos.getZ()));
            minecraft.gui.setScreen(null);
        }
    }
}
