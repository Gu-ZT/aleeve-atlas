package dev.dubhe.map.api.map;

import dev.dubhe.map.client.map.AtlasWorldMap;
import org.jspecify.annotations.Nullable;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;

/// 世界地图区块声明模式提供器注册中心。
///
/// 维护按注册顺序排列的线程安全注册表；世界地图使用首个 {@link WorldMapChunkClaimProvider#available()}
/// 为 {@code true} 的提供器驱动声明模式按钮与交互。
public final class WorldMapClaimModeApi {
    private static final Object LOCK = new Object();
    private static final Map<String, WorldMapChunkClaimProvider> PROVIDERS = new LinkedHashMap<>();

    private WorldMapClaimModeApi() {
    }

    /// 注册声明模式提供器；同 ID 再次注册会覆盖原实例并保留原有顺序。
    public static void register(WorldMapChunkClaimProvider provider) {
        Objects.requireNonNull(provider, "provider");
        String id = Objects.requireNonNull(provider.id(), "provider.id()");
        synchronized (LOCK) {
            PROVIDERS.put(id, provider);
        }
    }

    /// 按唯一标识注销声明模式提供器。
    public static void unregister(String id) {
        if (id == null) {
            return;
        }
        synchronized (LOCK) {
            PROVIDERS.remove(id);
        }
    }

    /// 返回首个当前可用的提供器；无可用提供器时返回 {@code null}。
    public static @Nullable WorldMapChunkClaimProvider activeProvider() {
        List<WorldMapChunkClaimProvider> snapshot = providers();
        for (WorldMapChunkClaimProvider provider : snapshot) {
            if (provider.available()) {
                return provider;
            }
        }
        return null;
    }

    /// 返回按注册顺序排列的提供器只读快照。
    public static List<WorldMapChunkClaimProvider> providers() {
        synchronized (LOCK) {
            return List.copyOf(PROVIDERS.values());
        }
    }

    /// 打开或切换世界地图并进入区块声明模式（需存在可用提供器）。
    public static void openClaimMode() {
        AtlasWorldMap.openClaimMode();
    }

    /// 清空全部已注册提供器。
    public static void clear() {
        synchronized (LOCK) {
            PROVIDERS.clear();
        }
    }
}
