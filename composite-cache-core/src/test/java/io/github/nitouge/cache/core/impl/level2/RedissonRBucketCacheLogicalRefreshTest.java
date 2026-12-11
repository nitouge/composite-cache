package io.github.nitouge.cache.core.impl.level2;

import io.github.nitouge.cache.core.wrapper.LogicalExpireWrapper;
import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * 逻辑过期异步刷新回写前的冲突判断（{@link RedissonRBucketCache#shouldSkipRefresh(Object, long)}）。
 *
 * <p>目标：刷新回源期间若缓存已被删除或已被更新写入，旧刷新结果不能覆盖新状态。
 */
public class RedissonRBucketCacheLogicalRefreshTest {

    @Test
    public void skip_whenValueDeletedDuringRefresh() {
        // evict/clear 或物理过期后，回写会"复活"已删除数据
        assertThat(RedissonRBucketCache.shouldSkipRefresh(null, 100L)).isTrue();
    }

    @Test
    public void skip_whenValueReplacedByOtherShape() {
        // 策略切换/手工写入后不再是逻辑过期包装器，不能用旧包装回填
        assertThat(RedissonRBucketCache.shouldSkipRefresh("raw-value", 100L)).isTrue();
    }

    @Test
    public void skip_whenNewerWriteAlreadyStored() {
        LogicalExpireWrapper newer = new LogicalExpireWrapper("v2", Long.MAX_VALUE, 200L);
        assertThat(RedissonRBucketCache.shouldSkipRefresh(newer, 100L)).isTrue();
    }

    @Test
    public void notSkip_whenTriggeredValueIsStillLatest() {
        LogicalExpireWrapper same = new LogicalExpireWrapper("v1", 0L, 100L);
        assertThat(RedissonRBucketCache.shouldSkipRefresh(same, 100L)).isFalse();
    }

    @Test
    public void notSkip_whenLatestIsOlderThanTrigger() {
        // 缓存里的写入时间比触发时还早（如节点时钟偏差）：本次回源结果仍应覆盖更旧的值
        LogicalExpireWrapper older = new LogicalExpireWrapper("v0", 0L, 50L);
        assertThat(RedissonRBucketCache.shouldSkipRefresh(older, 100L)).isFalse();
    }

    @Test
    public void notSkip_forLegacyWrapperWithoutCreateTime() {
        LogicalExpireWrapper legacy = new LogicalExpireWrapper();
        legacy.setData("v");
        legacy.setLogicalExpireAt(1L);
        assertThat(RedissonRBucketCache.shouldSkipRefresh(legacy, 0L)).isFalse();
    }
}
