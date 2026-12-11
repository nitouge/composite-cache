package io.github.nitouge.cache.core.impl.level2;

import io.github.nitouge.cache.core.config.CacheConfig;
import io.github.nitouge.cache.core.config.setting.CacheSetting;
import io.github.nitouge.cache.core.config.setting.L2CacheSetting;
import io.github.nitouge.cache.core.consts.enums.RedisLoadStrategyEnum;
import io.github.nitouge.cache.core.wrapper.NullValueWrapper;
import org.junit.jupiter.api.Test;
import org.redisson.api.BatchResult;
import org.redisson.api.RBatch;
import org.redisson.api.RBucketAsync;
import org.redisson.api.RFuture;
import org.redisson.api.RedissonClient;

import java.util.HashMap;
import java.util.Map;
import java.util.concurrent.TimeUnit;
import java.util.function.BiConsumer;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * {@code batchGetOrLoad} 在 {@code allowNullValues=false} 时的回归测试。
 *
 * <p>历史bug：{@code AbstractAdaptingCache#cacheNullValues} 无视 {@code allowNullValues} 配置，
 * 对回源未命中的 key 一律以 {@code null} 调 {@code batchPut}；{@code NullValueConverter#toStoreValue}
 * 在 {@code allowNullValues=false} 时对 null 直接抛 {@code IllegalArgumentException}，
 * 导致"关掉空值缓存"的 {@code batchGetOrLoad} 整个失败（CacheException），业务无法使用。
 */
public class RedissonRBucketCacheBatchGetOrLoadNullTest {

    /** 构造一个批量读全部未命中的L2缓存，返回缓存与用于断言写入的mock。 */
    private static final class Fixture {
        private final RedissonRBucketCache cache;
        private final RBucketAsync<Object> bucketAsync;

        private Fixture(RedissonRBucketCache cache, RBucketAsync<Object> bucketAsync) {
            this.cache = cache;
            this.bucketAsync = bucketAsync;
        }
    }

    @SuppressWarnings("unchecked")
    private Fixture buildCache(boolean allowNullValues) {
        CacheConfig config = new CacheConfig();
        config.setAllowNullValues(allowNullValues);
        config.getRedis().setLoadStrategy(RedisLoadStrategyEnum.NONE);

        CacheSetting setting = new CacheSetting();
        setting.setL2CacheSetting(new L2CacheSetting());

        RedissonClient client = mock(RedissonClient.class);
        RBatch batch = mock(RBatch.class);
        when(client.createBatch()).thenReturn(batch);

        RBucketAsync<Object> bucketAsync = mock(RBucketAsync.class);
        when(batch.getBucket(anyString())).thenReturn(bucketAsync);

        // 批量读全部未命中
        RFuture<Object> future = mock(RFuture.class);
        when(bucketAsync.getAsync()).thenReturn(future);
        doAnswer(invocation -> {
            Object callback = invocation.getArgument(0);
            if (callback instanceof BiConsumer) {
                ((BiConsumer<Object, Throwable>) callback).accept(null, null);
            }
            return future;
        }).when(future).whenComplete(any(BiConsumer.class));
        when(batch.execute()).thenReturn(mock(BatchResult.class));

        return new Fixture(new RedissonRBucketCache("user", config, setting, client), bucketAsync);
    }

    @Test
    public void batchGetOrLoad_whenNullValuesDisallowed_doesNotThrowAndSkipsNullWrite() {
        Fixture fixture = buildCache(false);

        Map<Object, Object> keyMap = new HashMap<>();
        keyMap.put("k1", "k1");

        Map<Object, Object> result = fixture.cache.batchGetOrLoad(keyMap, keys -> new HashMap<>(), false);

        assertThat(result).isEmpty();
        // 不允许空值时绝不能写入NullValue占位（否则会写死"查无此值"）
        verify(fixture.bucketAsync, never()).setAsync(any(NullValueWrapper.class));
    }

    @Test
    public void batchGetOrLoad_whenNullValuesAllowed_writesNullPlaceholder() {
        Fixture fixture = buildCache(true);

        Map<Object, Object> keyMap = new HashMap<>();
        keyMap.put("k1", "k1");

        fixture.cache.batchGetOrLoad(keyMap, keys -> new HashMap<>(), true);

        // 允许空值时，未命中的 key 应写入空值占位（防穿透）；NullValue使用更短的TTL，故走三参数setAsync
        verify(fixture.bucketAsync).setAsync(any(NullValueWrapper.class), anyLong(), any(TimeUnit.class));
    }
}
