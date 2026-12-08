package io.github.nitouge.cache.core.sync.listener;

import io.github.nitouge.cache.core.api.Cache;
import io.github.nitouge.cache.core.api.CacheManager;
import io.github.nitouge.cache.core.api.MessageListener;
import io.github.nitouge.cache.core.api.L1Cache;
import io.github.nitouge.cache.core.consts.enums.CacheSyncTypeEnum;
import io.github.nitouge.cache.core.impl.CompositeCache;
import io.github.nitouge.cache.core.util.MdcUtils;
import lombok.extern.slf4j.Slf4j;

import java.util.Map;

/**
 * 缓存消息监听器
 */
@Slf4j
public class CacheMessageListener implements MessageListener<CacheSyncMessage> {

    /** 本实例标识（用于忽略自己发出的消息）。 */
    private final String msgSrc;

    /** 用于按cacheName取本地缓存实例。 */
    private final CacheManager cacheManager;

    public CacheMessageListener(String msgSrc, CacheManager cacheManager) {
        this.msgSrc = msgSrc;
        this.cacheManager = cacheManager;
    }

    /** 处理远端失效消息：只动本地L1，不再广播。 */
    @Override
    public void onMessage(CacheSyncMessage message) {
        Map<String, String> oldContext = MdcUtils.beforeExecution(message.getMdcContextMap());
        try {
            Object key = message.getKey();
            String cacheName = message.getCacheName();
            CacheSyncTypeEnum cacheSyncType = message.getCacheSyncType();

            if (java.util.Objects.equals(this.msgSrc, message.getMsgSrc())) {
                log.debug("[SyncCache] don't need to process your own messages, msgSrc={}, message={}", this.msgSrc, message);
                return;
            }

            Cache cache = cacheManager.getCache(cacheName);
            if (null == cache) {
                // 本节点没有该cacheName的实例（从未创建过，或已被关闭），没有本地L1需要失效。
                // 旧实现直接静默返回，联调时无法区分"消息没发出来"与"消息到了但没有可失效的缓存"，这里补日志。
                log.debug("[SyncCache] no local cache to invalidate, cacheName={}, key={}, type={}",
                        cacheName, key, cacheSyncType);
                return;
            }
            L1Cache l1Cache;
            if (cache instanceof L1Cache) {
                l1Cache = (L1Cache) cache;
            } else if (cache instanceof CompositeCache) {
                l1Cache = ((CompositeCache) cache).getL1Cache();
            } else {
                return;
            }
            switch (cacheSyncType) {
                case EVICT:
                    // 必须用invalidateCache而不是evict：evict/clear会再次publish（见AbstractL1Cache），
                    // 跨节点回声会让A→B→A反复互发同一条失效消息，永不停止。
                    l1Cache.invalidateCache(key);
                    log.info("L1 cache={} evict the key={}", cacheName, key);
                    return;
                case CLEAR:
                    // 同上：invalidateCache(null) 等价于清空本地L1（不广播）
                    l1Cache.invalidateCache(null);
                    log.info("L1 cache={} clear all data", cacheName);
                    return;
                case REFRESH:
                    if (key == null) {
                        l1Cache.refreshAll();
                    } else {
                        l1Cache.refresh(key);
                    }
                    log.info("L1 cache={} refresh the key={}", cacheName, key);
                    return;
                default:
                    log.error("The cache sync type {} is not supported", cacheSyncType.name());
                    break;
            }
        } catch (Exception e) {
            log.error("[SyncCache] deal message error, msgSrc={}", this.msgSrc, e);
        } finally {
            MdcUtils.afterExecution(oldContext);
        }
    }

}
