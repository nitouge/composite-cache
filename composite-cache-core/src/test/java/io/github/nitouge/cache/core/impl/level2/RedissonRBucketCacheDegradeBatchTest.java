package io.github.nitouge.cache.core.impl.level2;

import io.github.nitouge.cache.core.config.CacheConfig;
import io.github.nitouge.cache.core.config.setting.CacheSetting;
import io.github.nitouge.cache.core.config.setting.L2CacheSetting;
import io.github.nitouge.cache.core.consts.enums.RedisLoadStrategyEnum;
import io.github.nitouge.cache.core.support.degrade.L2CircuitBreaker;
import org.junit.jupiter.api.Test;
import org.redisson.api.BatchResult;
import org.redisson.api.RBatch;
import org.redisson.api.RBucket;
import org.redisson.api.RBucketAsync;
import org.redisson.api.RFuture;
import org.redisson.api.RedissonClient;
import org.redisson.client.RedisException;

import java.util.HashMap;
import java.util.Map;
import java.util.function.BiConsumer;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

/**
 * L2降级路径回归测试：
 * <ol>
 *   <li><b>降级批量读</b>：{@code batchGet} 的降级回退值必须是可变Map，否则
 *       {@code batchGetOrLoad} 里的 {@code putAll} 抛 {@code UnsupportedOperationException}
 *       ——恰好在Redis不可用、最需要回源DB时把批量读打挂。</li>
 *   <li><b>补偿用严格删除</b>：{@code evictStrictly} 必须让"熔断跳过删除"表现为异常，
 *       否则删除补偿器会把"根本没删"的记录当成功丢弃，脏数据永久残留。</li>
 * </ol>
 */
public class RedissonRBucketCacheDegradeBatchTest {

    private static final String CACHE_NAME = "user";

    private CacheConfig degradeConfig(boolean degradeEnabled) {
        CacheConfig config = new CacheConfig();
        config.getRedis().setLoadStrategy(RedisLoadStrategyEnum.NONE);
        config.getRedis().setDegradeEnabled(degradeEnabled);
        config.getRedis().setDegradeFailureThreshold(1);
        config.getRedis().setDegradeOpenMillis(10_000L);
        return config;
    }

    private CacheSetting setting() {
        CacheSetting setting = new CacheSetting();
        setting.setL2CacheSetting(new L2CacheSetting());
        return setting;
    }

    @SuppressWarnings("unchecked")
    private RedissonRBucketCache buildCache(CacheConfig config, RedissonClient client) {
        return new RedissonRBucketCache(CACHE_NAME, config, setting(), client);
    }

    @Test
    public void batchGet_whenCircuitOpen_returnsMutableEmptyMap() {
        CacheConfig config = degradeConfig(true);
        RedissonClient client = mock(RedissonClient.class);
        RedissonRBucketCache cache = buildCache(config, client);

        // 触发熔断打开：连续失败达阈值（threshold=1）
        when(client.createBatch()).thenThrow(new RedisException("redis down"));
        Map<Object, Object> probe = new HashMap<>();
        probe.put("k0", "k0");
        assertThat(cache.batchGet(probe, true)).isEmpty(); // 熔断打开，走降级回退

        Map<Object, Object> keyMap = new HashMap<>();
        keyMap.put("k1", "k1");
        Map<Object, Object> degraded = cache.batchGet(keyMap, true);

        assertThat(degraded).isEmpty();
        // 关键：降级返回值必须可写（上层 batchGetOrLoad 会 putAll 回源结果）
        degraded.put("k2", "v2");
        assertThat(degraded).containsEntry("k2", "v2");
    }

    @SuppressWarnings("unchecked")
    @Test
    public void batchGetOrLoad_whenCircuitOpen_stillLoadsFromSource() {
        CacheConfig config = degradeConfig(true);
        RedissonClient client = mock(RedissonClient.class);
        when(client.createBatch()).thenThrow(new RedisException("redis down"));

        // 先把熔断器打开
        RedissonRBucketCache warmup = buildCache(config, client);
        Map<Object, Object> probe = new HashMap<>();
        probe.put("k0", "k0");
        warmup.batchGet(probe, true);

        RedissonRBucketCache cache = buildCache(config, client);
        // 复用一个已打开的熔断器不现实（每个实例各自持有），这里直接验证同一实例的降级回源
        Map<Object, Object> keyMap = new HashMap<>();
        keyMap.put("k1", "k1");
        cache.batchGet(keyMap, true); // 打开熔断

        Map<Object, Object> result = cache.batchGetOrLoad(keyMap, keys -> {
            Map<Object, Object> loaded = new HashMap<>();
            for (Object k : keys) {
                loaded.put(k, "db-" + k);
            }
            return loaded;
        }, false);

        assertThat(result).containsEntry("k1", "db-k1");
    }

    @Test
    public void evictStrictly_whenCircuitOpen_throwsSoCompensationCanRetry() {
        CacheConfig config = degradeConfig(true);
        RedissonClient client = mock(RedissonClient.class);
        RBucket<Object> bucket = mock(RBucket.class);
        when(client.getBucket(anyString())).thenReturn(bucket);

        RedissonRBucketCache cache = buildCache(config, client);

        // 打开熔断：让一个读写调用失败达阈值
        when(client.getBucket(anyString())).thenThrow(new RedisException("redis down"));
        cache.isExists("x");
        assertThat(cache.getL2DegradeState()).isEqualTo(L2CircuitBreaker.State.OPEN);

        // 严格删除必须抛异常（而不是像普通evict那样静默跳过）
        assertThatThrownBy(() -> cache.evictStrictly("k1")).isInstanceOf(RedisException.class);
    }

    @Test
    public void evict_whenCircuitOpen_staysSilentForBusinessPath() {
        CacheConfig config = degradeConfig(true);
        RedissonClient client = mock(RedissonClient.class);
        RedissonRBucketCache cache = buildCache(config, client);

        when(client.getBucket(anyString())).thenThrow(new RedisException("redis down"));
        cache.isExists("x"); // 打开熔断
        assertThat(cache.getL2DegradeState()).isEqualTo(L2CircuitBreaker.State.OPEN);

        // 业务路径的evict仍按降级语义静默跳过（不打断业务）
        cache.evict("k1");
    }

    @SuppressWarnings("unchecked")
    private RedissonClient batchClientReturningNull() {
        RedissonClient client = mock(RedissonClient.class);
        RBatch batch = mock(RBatch.class);
        when(client.createBatch()).thenReturn(batch);
        RBucketAsync<Object> bucketAsync = mock(RBucketAsync.class);
        when(batch.getBucket(anyString())).thenReturn(bucketAsync);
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
        return client;
    }

    @Test
    public void batchPut_whenNullValuesDisallowed_deletesInsteadOfThrowing() {
        CacheConfig config = degradeConfig(false);
        config.setAllowNullValues(false);
        config.getRedis().setSupportBatch(true);

        RedissonClient client = mock(RedissonClient.class);
        RBatch batch = mock(RBatch.class);
        when(client.createBatch()).thenReturn(batch);
        RBucketAsync<Object> bucketAsync = mock(RBucketAsync.class);
        when(batch.getBucket(anyString())).thenReturn(bucketAsync);
        when(batch.execute()).thenReturn(mock(BatchResult.class));

        RedissonRBucketCache cache = buildCache(config, client);

        Map<Object, Object> dataMap = new HashMap<>();
        dataMap.put("k1", null);
        // 不允许空值时：批量put里的null应与单key put语义一致（删除），而不是抛IllegalArgumentException
        cache.batchPut(dataMap);
    }
}
