package dev.dubhe.map.api.map;

import net.minecraft.core.BlockPos;
import net.minecraft.network.chat.Component;
import net.minecraft.resources.ResourceKey;
import net.minecraft.world.level.ChunkPos;
import net.minecraft.world.level.Level;
import net.neoforged.bus.api.Event;

import java.util.ArrayList;
import java.util.List;
import java.util.Objects;

/// 小地图信息栏扩展事件。
///
/// 仅在客户端渲染小地图信息栏时触发，供外部模组追加与玩家当前区块相关的提示行。
public class MinimapInfoLinesEvent extends Event {
    private final ResourceKey<Level> dimension;
    private final BlockPos blockPos;
    private final ChunkPos chunkPos;
    private final int maxWidth;
    private final List<Component> lines = new ArrayList<>();

    public MinimapInfoLinesEvent(ResourceKey<Level> dimension, BlockPos blockPos,
            ChunkPos chunkPos, int maxWidth) {
        this.dimension = Objects.requireNonNull(dimension, "dimension");
        this.blockPos = Objects.requireNonNull(blockPos, "blockPos");
        this.chunkPos = Objects.requireNonNull(chunkPos, "chunkPos");
        this.maxWidth = maxWidth;
    }

    /// 玩家当前所在维度。
    public ResourceKey<Level> dimension() {
        return this.dimension;
    }

    /// 玩家当前所在方块坐标。
    public BlockPos blockPos() {
        return this.blockPos;
    }

    /// 玩家当前所在区块坐标。
    public ChunkPos chunkPos() {
        return this.chunkPos;
    }

    /// 信息栏建议的最大文本换行宽度（像素）。
    public int maxWidth() {
        return this.maxWidth;
    }

    /// 在小地图信息栏末尾追加一行提示文本。
    public void addLine(Component line) {
        this.lines.add(Objects.requireNonNull(line, "line"));
    }

    /// 按顺序在小地图信息栏末尾追加多行提示文本。
    public void addLines(List<Component> extraLines) {
        Objects.requireNonNull(extraLines, "extraLines");
        for (Component line : extraLines) {
            this.addLine(line);
        }
    }

    /// 已追加的提示行只读快照，保持注册顺序。
    public List<Component> lines() {
        return List.copyOf(this.lines);
    }
}
