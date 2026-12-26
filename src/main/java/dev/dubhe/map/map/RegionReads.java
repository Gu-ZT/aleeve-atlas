package dev.dubhe.map.map;

import it.unimi.dsi.fastutil.longs.Long2ObjectLinkedOpenHashMap;

import java.util.concurrent.CompletableFuture;
import java.util.concurrent.Executor;
import java.util.concurrent.Executors;
import java.util.function.Supplier;

/// 由各维度缓存持锁访问。后台只解码独立的 RegionFile，不在工作线程修改活动缓存。
public final class RegionReads<T> {
    private static final Executor READER = Executors.newFixedThreadPool(2,
            Thread.ofPlatform().daemon().name("atlas-region-", 0).factory());
    private static final int LIMIT = 16;
    private final Long2ObjectLinkedOpenHashMap<CompletableFuture<T>> pending = new Long2ObjectLinkedOpenHashMap<>();

    public CompletableFuture<T> request(long key, Supplier<T> read) {
        var future = this.pending.get(key);
        if (future != null) return future;
        if (this.pending.size() >= LIMIT) {
            var oldest = this.pending.get(this.pending.firstLongKey());
            if (!oldest.isDone()) return null;
            this.pending.removeFirst();
        }
        future = CompletableFuture.supplyAsync(read, READER);
        this.pending.put(key, future);
        return future;
    }

    public T take(long key, Supplier<T> read) {
        var future = this.pending.remove(key);
        return future == null ? read.get() : future.join();
    }
}
