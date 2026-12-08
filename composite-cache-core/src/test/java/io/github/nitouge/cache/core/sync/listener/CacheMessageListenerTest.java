package io.github.nitouge.cache.core.sync.listener;

import io.github.nitouge.cache.core.api.CacheManager;
import io.github.nitouge.cache.core.api.L1Cache;
import io.github.nitouge.cache.core.consts.enums.CacheSyncTypeEnum;
import io.github.nitouge.cache.core.impl.CompositeCache;
import org.junit.jupiter.api.Test;

import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * {@link CacheMessageListener} 回归测试：远端失效消息必须走"只删本地L1、不再广播"的路径。
 *
 * <p>旧实现用 {@code l1Cache.evict(key)}/{@code clear()}，这两个方法内部会再次 publish，
 * 导致多实例之间（A→B→A）反复互发同一条失效消息。本测试锁定 {@code invalidateCache} 语义。
 */
public class CacheMessageListenerTest {

    private final CacheManager cacheManager = mock(CacheManager.class);
    private final CompositeCache compositeCache = mock(CompositeCache.class);
    private final L1Cache l1Cache = mock(L1Cache.class);

    private CacheMessageListener listener() {
        when(cacheManager.getCache("user")).thenReturn(compositeCache);
        when(compositeCache.getL1Cache()).thenReturn(l1Cache);
        return new CacheMessageListener("me", cacheManager);
    }

    private CacheSyncMessage message(String msgSrc, String cacheName, Object key, CacheSyncTypeEnum type) {
        return new CacheSyncMessage()
                .setMsgSrc(msgSrc)
                .setCacheName(cacheName)
                .setKey(key)
                .setCacheSyncType(type);
    }

    @Test
    public void evictMessage_shouldOnlyInvalidateLocalL1() {
        listener().onMessage(message("other", "user", "1", CacheSyncTypeEnum.EVICT));

        verify(l1Cache).invalidateCache("1");
        // evict/clear 会再次广播，绝不能出现在远端消息处理路径上
        verify(l1Cache, never()).evict(any());
        verify(l1Cache, never()).clear();
    }

    @Test
    public void clearMessage_shouldOnlyInvalidateLocalL1() {
        listener().onMessage(message("other", "user", null, CacheSyncTypeEnum.CLEAR));

        verify(l1Cache).invalidateCache(null);
        verify(l1Cache, never()).clear();
        verify(l1Cache, never()).evict(any());
    }

    @Test
    public void refreshMessage_shouldRefreshInsteadOfInvalidate() {
        listener().onMessage(message("other", "user", "1", CacheSyncTypeEnum.REFRESH));

        verify(l1Cache).refresh("1");
        verify(l1Cache, never()).invalidateCache(any());
    }

    @Test
    public void messageForUnknownCache_shouldBeIgnoredWithoutError() {
        when(cacheManager.getCache("notCreated")).thenReturn(null);

        listener().onMessage(message("other", "notCreated", "1", CacheSyncTypeEnum.EVICT));

        verify(l1Cache, never()).invalidateCache(any());
    }

    @Test
    public void selfMessage_shouldBeIgnored() {
        listener().onMessage(message("me", "user", "1", CacheSyncTypeEnum.EVICT));

        verify(l1Cache, never()).invalidateCache(any());
        verify(l1Cache, never()).evict(any());
    }
}
