package dev.dubhe.map.client.radar;

import org.jspecify.annotations.Nullable;

import java.util.LinkedHashMap;

/// 两张地图共享的图集槽位。每帧只允许提取一个新类型，失败的槽位也会缓存，避免反复触发异常。
final class RadarIconCache<K> {
    private final LinkedHashMap<K, Slot> slots = new LinkedHashMap<>(32, 0.75F, true);
    private final int capacity;
    private long frame;
    private boolean reserved;

    RadarIconCache(int capacity) {
        this.capacity = capacity;
    }

    @Nullable Slot get(K key) {
        Slot slot = slots.get(key);
        if (slot != null) {
            slot.lastUsed = frame;
        }
        return slot;
    }

    @Nullable Slot reserve(K key) {
        if (reserved || slots.containsKey(key)) return null;
        reserved = true;
        int index = slots.size();
        if (index == capacity) {
            // 本帧已提交的图标仍会读取旧 UV，上一帧可见的类型也优先保留，防止满载时轮流淘汰。
            if (slots.firstEntry().getValue().lastUsed >= frame - 1) return null;
            index = slots.pollFirstEntry().getValue().index;
        }
        Slot slot = new Slot(index, frame);
        slots.put(key, slot);
        return slot;
    }

    void nextFrame() {
        frame++;
        reserved = false;
    }

    void clear() {
        slots.clear();
        reserved = false;
    }

    static final class Slot {
        final int index;
        private long lastUsed;
        boolean ready;

        private Slot(int index, long lastUsed) {
            this.index = index;
            this.lastUsed = lastUsed;
        }
    }
}
