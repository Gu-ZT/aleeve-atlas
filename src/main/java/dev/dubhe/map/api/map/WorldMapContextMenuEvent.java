package dev.dubhe.map.api.map;

import dev.dubhe.map.api.territory.TerritoryGroup;
import net.minecraft.core.BlockPos;
import net.minecraft.network.chat.Component;
import net.minecraft.resources.ResourceKey;
import net.minecraft.world.level.ChunkPos;
import net.minecraft.world.level.Level;
import net.neoforged.bus.api.Event;

import java.util.ArrayList;
import java.util.List;
import java.util.Objects;

/// 世界地图右键菜单打开事件。
///
/// 仅在客户端主线程打开世界地图右键菜单、内置菜单项加入完成后触发，
/// 供外部模组追加自定义菜单操作而无需注入界面实现。
public class WorldMapContextMenuEvent extends Event {
    private final ResourceKey<Level> dimension;
    private final BlockPos blockPos;
    private final ChunkPos chunkPos;
    private final List<TerritoryGroup> hitTerritories;
    private final List<Action> actions = new ArrayList<>();

    public WorldMapContextMenuEvent(ResourceKey<Level> dimension, BlockPos blockPos,
            ChunkPos chunkPos, List<TerritoryGroup> hitTerritories) {
        this.dimension = Objects.requireNonNull(dimension, "dimension");
        this.blockPos = Objects.requireNonNull(blockPos, "blockPos");
        this.chunkPos = Objects.requireNonNull(chunkPos, "chunkPos");
        this.hitTerritories = List.copyOf(Objects.requireNonNull(hitTerritories, "hitTerritories"));
    }

    /// 当前地图所属维度。
    public ResourceKey<Level> dimension() {
        return this.dimension;
    }

    /// 右键点击位置对应的方块坐标。
    public BlockPos blockPos() {
        return this.blockPos;
    }

    /// 右键点击位置对应的区块坐标。
    public ChunkPos chunkPos() {
        return this.chunkPos;
    }

    /// 点击区块命中的领地覆层列表，按 `zOrder` 降序排列。
    public List<TerritoryGroup> hitTerritories() {
        return this.hitTerritories;
    }

    /// 在当前右键菜单末尾追加一项操作。
    public void addAction(Component label, Runnable callback) {
        this.actions.add(new Action(label, callback));
    }

    /// 已追加的外部菜单项只读快照，保持注册顺序。
    public List<Action> actions() {
        return List.copyOf(this.actions);
    }

    /// 外部模组注册的单条右键菜单项。
    public record Action(Component label, Runnable callback) {
        public Action {
            Objects.requireNonNull(label, "label");
            Objects.requireNonNull(callback, "callback");
        }
    }
}
