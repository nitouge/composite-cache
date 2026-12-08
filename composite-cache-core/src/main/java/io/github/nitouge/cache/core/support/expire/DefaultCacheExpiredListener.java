package io.github.nitouge.cache.core.support.expire;


import lombok.extern.slf4j.Slf4j;

/**
 * 默认缓存过期监听器（一级缓存Caffeine/Guava的removalListener）。
 *
 * <p><b>仅记录L1缓存项被移除/过期的调试日志，不联动清理L2。</b>
 * 这是刻意的设计：L1与L2各自拥有独立TTL（L2的NullValue还会叠加随机抖动以防雪崩），
 * 按设计互不级联过期；若在L1过期时去删L2，反而会破坏L2自有TTL的语义，并可能在
 * REPLACED/EXPLICIT等"非真正过期"的移除原因下误删L2。
 *
 * <p>跨节点L1失效与NullValue簿记清理由 {@code AbstractL1Cache} 的nullValueCache
 * removalListener + 同步策略广播负责，不在本监听器内处理。
 *
 */
@Slf4j
public class DefaultCacheExpiredListener implements CacheExpiredListener<Object, Object> {

    /** 缓存项被移除时的回调，仅记录日志。 */
    @Override
    public void onExpired(Object key, Object value, String removalCause) {
        if (log.isDebugEnabled()) {
            log.debug("一级缓存项已移除, removalCause={}, key={}", removalCause, key);
        }
    }
}
