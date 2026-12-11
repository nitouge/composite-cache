package io.github.nitouge.cache.core.impl.level2;

import io.github.nitouge.cache.core.config.CacheConfig;
import io.github.nitouge.cache.core.config.setting.CacheSetting;
import io.github.nitouge.cache.core.config.setting.L2CacheSetting;
import io.github.nitouge.cache.core.consts.enums.RedisLoadStrategyEnum;
import io.github.nitouge.cache.core.wrapper.LogicalExpireWrapper;
import org.junit.jupiter.api.Test;
import org.redisson.api.RBucket;
import org.redisson.api.RedissonClient;

import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.ThreadPoolExecutor;
import java.util.concurrent.atomic.AtomicInteger;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

/**
 * 逻辑过期策略下"异步刷新排队失败"不应影响读请求的回归测试
 * （{@link RedissonRBucketCache#submitRefresh(ThreadPoolExecutor, Runnable, String, String)}）。
 *
 * <p>历史bug：{@code triggerAsyncRefresh} 在<b>调用方线程</b>上直接 {@code pool.execute(...)}，
 * 而线程池拒绝策略是抛 {@link RejectedExecutionException}。刷新队列被回源慢的key占满时
 * （恰恰是逻辑过期最该发挥作用的场景），读请求会直接抛异常——手里明明有可返回的旧值。
 */
public class RedissonRBucketCacheRefreshRejectTest {

    private static final String CACHE_NAME = "user";

    @SuppressWarnings("unchecked")
    private RedissonRBucketCache buildCache(ThreadPoolExecutor refreshPool, Object storedRaw) {
        CacheConfig config = new CacheConfig();
        config.getRedis().setLoadStrategy(RedisLoadStrategyEnum.LOGICAL_EXPIRE);

        L2CacheSetting l2 = new L2CacheSetting();
        l2.setExpireTime(60L);
        CacheSetting setting = new CacheSetting();
        setting.setL2CacheSetting(l2);

        RedissonClient client = mock(RedissonClient.class);
        RBucket<Object> bucket = mock(RBucket.class);
        when(client.getBucket(anyString())).thenReturn(bucket);
        when(bucket.get()).thenReturn(storedRaw);

        return new RedissonRBucketCache(CACHE_NAME, config, setting, client) {
            @Override
            ThreadPoolExecutor logicalRefreshPool() {
                return refreshPool;
            }
        };
    }

    private static ThreadPoolExecutor rejectingPool() {
        ThreadPoolExecutor pool = mock(ThreadPoolExecutor.class);
        doThrow(new RejectedExecutionException("queue full")).when(pool).execute(any());
        return pool;
    }

    @Test
    public void staleHit_whenRefreshPoolRejects_stillReturnsStaleValue() {
        // 已逻辑过期的旧值：读路径应返回旧值并异步刷新
        LogicalExpireWrapper stale = new LogicalExpireWrapper("old", System.currentTimeMillis() - 1_000L);
        RedissonRBucketCache cache = buildCache(rejectingPool(), stale);

        AtomicInteger loads = new AtomicInteger();
        Object value = cache.get("1", () -> {
            loads.incrementAndGet();
            return "new";
        });

        assertThat(value).isEqualTo("old");
        // 刷新任务被拒绝：本次不做回源（旧值照常返回，下个周期再刷新）
        assertThat(loads.get()).isZero();
    }

    @Test
    public void submitRefresh_whenRejected_returnsFalse() {
        boolean submitted = RedissonRBucketCache.submitRefresh(rejectingPool(), () -> { }, CACHE_NAME, "user:1");
        assertThat(submitted).isFalse();
    }
}
