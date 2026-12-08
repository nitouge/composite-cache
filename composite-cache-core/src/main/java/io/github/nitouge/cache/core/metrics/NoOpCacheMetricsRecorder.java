package io.github.nitouge.cache.core.metrics;

import java.util.concurrent.TimeUnit;

/**
 * 空实现的指标记录器（关闭监控时使用），单例。
 *
 */
public final class NoOpCacheMetricsRecorder implements CacheMetricsRecorder {

    /** 全局共享的空实现实例（无需新建）。 */
    public static final NoOpCacheMetricsRecorder INSTANCE = new NoOpCacheMetricsRecorder();

    private NoOpCacheMetricsRecorder() {
    }

    /** 空实现：不记录。 */
    @Override
    public void recordHit(String cacheName, String level) {
    }

    /** 空实现：不记录。 */
    @Override
    public void recordMiss(String cacheName) {
    }

    /** 空实现：不记录。 */
    @Override
    public void recordEviction(String cacheName) {
    }

    /** 空实现：不记录。 */
    @Override
    public void recordHit(String cacheName, String level, int count) {
    }

    /** 空实现：不记录。 */
    @Override
    public void recordMiss(String cacheName, int count) {
    }

    /** 空实现：不记录。 */
    @Override
    public void recordEviction(String cacheName, int count) {
    }

    /** 空实现：不记录。 */
    @Override
    public void recordLatency(String cacheName, String operation, long duration, TimeUnit unit) {
    }
}
