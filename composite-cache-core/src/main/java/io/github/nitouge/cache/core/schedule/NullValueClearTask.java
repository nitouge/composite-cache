package io.github.nitouge.cache.core.schedule;

import com.github.benmanes.caffeine.cache.Cache;
import io.github.nitouge.cache.core.consts.CacheConsts;
import io.github.nitouge.cache.core.util.RandomUtil;
import lombok.extern.slf4j.Slf4j;
import org.slf4j.MDC;

/**
 * Caffeine NullValue缓存清理任务
 *
 * <p>定期清理NullValue缓存，防止缓存穿透。
 *
 */
@Slf4j
public class NullValueClearTask implements Runnable {

    /** 缓存名（日志用）。 */
    private final String cacheName;

    /** NullValue簿记缓存。 */
    private final Cache<Object, Integer> nullValueCache;

    public NullValueClearTask(String cacheName, Cache<Object, Integer> nullValueCache) {
        if (cacheName == null || cacheName.isEmpty()) {
            throw new IllegalArgumentException("cacheName不能为null或空");
        }
        if (nullValueCache == null) {
            throw new IllegalArgumentException("nullValueCache不能为null");
        }
        this.cacheName = cacheName;
        this.nullValueCache = nullValueCache;
    }

    /** 执行一次NullValue簿记清理（触发过期/容量淘汰）。 */
    @Override
    public void run() {
        long clearBeforeSize = nullValueCache.estimatedSize();

        // 设置trace_id，便于排查问题
        String traceId = CacheConsts.PREFIX_CLEAR_NULL_VALUE + CacheConsts.SPLIT_SINGLE + RandomUtil.getUUID();
        MDC.put(CacheConsts.SID, traceId);

        try {
            if (clearBeforeSize <= 0) {
                log.debug("[Caffeine] NullValue缓存为空，跳过清理, cacheName={}", cacheName);
                return;
            }

            // cleanUp会触发expireAfterWrite的过期淘汰和基于大小的淘汰
            nullValueCache.cleanUp();

            long clearAfterSize = nullValueCache.estimatedSize();
            long clearedCount = clearBeforeSize - clearAfterSize;

            if (clearedCount > 0) {
                log.info("[Caffeine] NullValue缓存已清理, cacheName={}, before={}, after={}, cleared={}",
                        cacheName, clearBeforeSize, clearAfterSize, clearedCount);
            } else {
                log.debug("[Caffeine] NullValue缓存清理完成, cacheName={}, size={}",
                        cacheName, clearAfterSize);
            }
        } catch (Exception e) {
            log.error("[Caffeine] 清理NullValue缓存失败, cacheName={}, beforeSize={}, currentSize={}",
                    cacheName, clearBeforeSize, nullValueCache.estimatedSize(), e);
        } finally {
            MDC.remove(CacheConsts.SID);
        }
    }
}
