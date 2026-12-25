package dev.dubhe.map.api.map;

import net.minecraft.network.chat.Component;
import net.minecraft.resources.ResourceKey;
import net.minecraft.world.level.ChunkPos;
import net.minecraft.world.level.Level;
import org.jspecify.annotations.Nullable;

import java.util.List;
import java.util.Set;

/// 世界地图区块声明模式的数据与操作提供器。
///
/// 外部领地或区块管理模组实现本接口并经 {@link WorldMapClaimModeApi#register} 注册后，
/// 世界地图界面将展示切换入口，允许玩家通过点击与拖拽批量声明、取消声明或强加载区块。
public interface WorldMapChunkClaimProvider {
    /// 提供器唯一标识，用于注册去重与注销。
    String id();

    /// 当前客户端状态下该提供器是否可用（例如已连接支持声明功能的服务端）。
    boolean available();

    /// 世界地图顶部模式切换按钮的文案。
    Component buttonLabel();

    /// 声明模式下左上角状态卡片显示的行列表。
    List<Component> statusLines(ResourceKey<Level> dimension);

    /// 声明模式下底部居中的操作提示文案。
    default Component helpText() {
        return Component.translatable("aleeve_atlas.screen.world_map.claim_help");
    }

    /// 拖拽预览时某区块的填充颜色（ARGB）。
    int previewColorArgb(ResourceKey<Level> dimension, ChunkPos chunk, ClaimGesture gesture);

    /// 玩家松开鼠标完成一次点击或拖拽后提交的批量操作。
    void submit(ResourceKey<Level> dimension, Set<ChunkPos> chunks, ClaimGesture gesture);

    /// 最近一次操作反馈文案，显示在状态卡片末尾；无反馈时返回 {@code null}。
    default @Nullable Component lastFeedback() {
        return null;
    }

    /// 声明模式下的鼠标手势语义。
    enum ClaimGesture {
        CLAIM,
        UNCLAIM,
        FORCE_LOAD,
        UNFORCE_LOAD
    }
}
