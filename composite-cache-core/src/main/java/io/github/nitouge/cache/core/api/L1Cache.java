package io.github.nitouge.cache.core.api;

import io.github.nitouge.cache.core.spi.CacheLoader;

import java.util.Collection;
import java.util.Set;

/**
 * L1（本地）缓存接口。
 *
 * <p>在 {@link Cache} 基础上扩展本地缓存特有能力：缓存同步策略 {@link CacheSyncPolicy}（用于多节点间
 * 失效广播）、加载器 {@link CacheLoader}（LoadingCache 模式下的回源加载）、主动刷新，以及
 * {@link #keys()}/{@link #values()} 全量视图遍历。
 *
 * @see L2Cache 二级缓存（分布式缓存）
 */
public interface L1Cache extends Cache {

    CacheSyncPolicy<?> getCacheSyncPolicy();

    CacheLoader<Object, Object> getCacheLoader();

    boolean isLoadingCache();

    /**
     * 包含 evict 和 clear，不会发送消息同步缓存
     */
    void invalidateCache(Object key);

    /**
     * 当 isLoadingCache 返回 true 时执行
     * @param key 缓存键
     */
    void refresh(Object key);

    /**
     * 当 isLoadingCache 返回 true 时执行
     */
    void refreshAll();

    /**
     * 当 isLoadingCache 返回 true 时执行
     */
    void refreshExpiredCache(Object key);

    /**
     * 当 isLoadingCache 返回 true 时执行：逐 key 同步刷新（未过期项为快速路径，仅过期项真正回源）。
     *
     * <p>本方法通常在刷新调度线程上被周期任务调用，因此单次执行受
     * {@code refreshSweepTimeoutMillis}（默认 10s）时间预算约束：超预算后本轮停止处理剩余 key，
     * 交由下一次周期任务继续，避免大量过期项回源把调度线程长期占住（C2-4）。
     */
    void refreshAllExpiredCache();

    /**
     * 缓存数量
     * @return 缓存项数量
     */
    long size();

    default Set<Object> keys() {
        return null;
    }

    default Collection<Object> values() {
        return null;
    }

    /**
     * 释放该 L1 缓存持有的后台资源（过期刷新 / NullValue 清理的周期任务）。
     *
     * <p>周期任务被进程级共享调度器持有、并对缓存实例形成强引用；动态缓存场景下若不取消，
     * 任务与其引用的缓存对象永远不会被回收（调度与内存泄漏）。默认无操作，仅内部注册了周期任务的
     * 实现（{@code AbstractL1Cache}）需要重写；由 {@code CompositeCacheManager#destroy()}
     * 在容器关闭时统一调用。实现应保证幂等，可重复调用。
     */
    default void close() {
        // 默认无后台资源需要释放
    }

}
