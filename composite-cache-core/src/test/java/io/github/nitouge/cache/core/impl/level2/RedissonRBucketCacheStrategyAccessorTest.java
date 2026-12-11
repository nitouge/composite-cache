package io.github.nitouge.cache.core.impl.level2;

import io.github.nitouge.cache.core.config.CacheConfig;
import io.github.nitouge.cache.core.config.setting.CacheSetting;
import io.github.nitouge.cache.core.config.setting.L2CacheSetting;
import io.github.nitouge.cache.core.consts.enums.RedisLoadStrategyEnum;
import io.github.nitouge.cache.core.metrics.CacheMetricsRecorder;
import org.junit.jupiter.api.Test;
import org.redisson.api.RedissonClient;

import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.TimeUnit;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;

/**
 * 只读出口 + 解析来源 + 刷新结果埋点的回归测试。
 *
 * <p>对应 {@code docs/design/回源策略分层决策记录.md} 的 3.4：
 * <ul>
 *   <li>「实际生效的配置」可读（此前只能反射读私有字段）；</li>
 *   <li>解析结果带来源（注解 / 全局 / 旧 lock 字段），事后能回答"这个 cacheName 为什么用了这个策略"；</li>
 *   <li>逻辑过期刷新区分 success / skip / fail 可计数。</li>
 * </ul>
 */
public class RedissonRBucketCacheStrategyAccessorTest {

    private static final String CACHE_NAME = "user";

    private RedissonRBucketCache build(CacheConfig config, CacheSetting setting) {
        return new RedissonRBucketCache(CACHE_NAME, config, setting, mock(RedissonClient.class));
    }

    private static CacheSetting settingWith(RedisLoadStrategyEnum strategy, Integer factor) {
        L2CacheSetting l2 = new L2CacheSetting();
        if (strategy != null) {
            l2.setLoadStrategy(strategy);
        }
        if (factor != null) {
            l2.setLogicalExpirePhysicalTtlFactor(factor);
        }
        CacheSetting setting = new CacheSetting();
        setting.setL2CacheSetting(l2);
        return setting;
    }

    // ===== 策略只读出口 + 来源 =====

    @Test
    public void globalConfigStrategy_exposedWithSourceGlobalConfig() {
        CacheConfig config = new CacheConfig();
        config.getRedis().setLoadStrategy(RedisLoadStrategyEnum.LOGICAL_EXPIRE);

        RedissonRBucketCache cache = build(config, settingWith(null, null));

        assertThat(cache.getLoadStrategy()).isEqualTo(RedisLoadStrategyEnum.LOGICAL_EXPIRE);
        assertThat(cache.resolveStrategySource())
                .isEqualTo(RedissonRBucketCache.StrategySource.GLOBAL_CONFIG);
    }

    @Test
    public void legacyLockFlag_stillDerivesStrategy_withSourceLegacyLockFlag() {
        CacheConfig config = new CacheConfig();
        // loadStrategy 未配置，仅旧字段 lock=true（向后兼容路径）
        config.getRedis().setLock(true);

        RedissonRBucketCache cache = build(config, settingWith(null, null));

        assertThat(cache.getLoadStrategy()).isEqualTo(RedisLoadStrategyEnum.LOCK);
        assertThat(cache.resolveStrategySource())
                .isEqualTo(RedissonRBucketCache.StrategySource.LEGACY_LOCK_FLAG);
    }

    @Test
    public void settingLevelStrategy_winsOverGlobal_withSourceSetting() {
        CacheConfig config = new CacheConfig();
        config.getRedis().setLoadStrategy(RedisLoadStrategyEnum.LOGICAL_EXPIRE);

        RedissonRBucketCache cache = build(config, settingWith(RedisLoadStrategyEnum.LOCK, null));

        assertThat(cache.getLoadStrategy()).isEqualTo(RedisLoadStrategyEnum.LOCK);
        assertThat(cache.resolveStrategySource())
                .isEqualTo(RedissonRBucketCache.StrategySource.SETTING);
    }

    @Test
    public void autoInSetting_fallsBackToGlobal() {
        CacheConfig config = new CacheConfig();
        config.getRedis().setLoadStrategy(RedisLoadStrategyEnum.NONE);

        // AUTO 表示"未声明"，不得被当成独立策略
        RedissonRBucketCache cache = build(config, settingWith(RedisLoadStrategyEnum.AUTO, null));

        assertThat(cache.getLoadStrategy()).isEqualTo(RedisLoadStrategyEnum.NONE);
        assertThat(cache.resolveStrategySource())
                .isEqualTo(RedissonRBucketCache.StrategySource.GLOBAL_CONFIG);
    }

    // ===== 物理TTL倍数只读出口 =====

    @Test
    public void physicalTtlFactor_settingLevelWinsOverGlobal() {
        CacheConfig config = new CacheConfig();
        config.getRedis().setLogicalExpirePhysicalTtlFactor(2);

        RedissonRBucketCache cache = build(config, settingWith(null, 0));

        assertThat(cache.getLogicalExpirePhysicalTtlFactor()).isZero();
    }

    @Test
    public void physicalTtlFactor_undeclaredFallsBackToGlobal() {
        CacheConfig config = new CacheConfig();
        config.getRedis().setLogicalExpirePhysicalTtlFactor(3);

        // -1 = 沿用全局
        RedissonRBucketCache cache = build(config, settingWith(null, -1));

        assertThat(cache.getLogicalExpirePhysicalTtlFactor()).isEqualTo(3);
    }

    // ===== 刷新结果埋点 =====

    /** 记录埋点调用的测试替身。 */
    private static final class RecordingRecorder implements CacheMetricsRecorder {
        private final List<String> latencyOps = new ArrayList<>();
        private final List<String> exceptionOps = new ArrayList<>();

        @Override
        public void recordHit(String cacheName, String level) {
        }

        @Override
        public void recordMiss(String cacheName) {
        }

        @Override
        public void recordEviction(String cacheName) {
        }

        @Override
        public void recordLatency(String cacheName, String operation, long duration, TimeUnit unit) {
            latencyOps.add(operation);
        }

        @Override
        public void recordException(String cacheName, String operation) {
            exceptionOps.add(operation);
        }
    }

    @Test
    public void refreshSkip_recordedAsOccurrenceNotAsException() {
        RedissonRBucketCache cache = build(new CacheConfig(), settingWith(null, null));
        RecordingRecorder recorder = new RecordingRecorder();
        cache.setMetricsRecorder(recorder);

        cache.recordRefreshSkip();

        // skip 是正常保护：记为发生次数，不进异常率、也不进回源成功率
        assertThat(recorder.latencyOps).containsExactly("l2-refresh-skip");
        assertThat(recorder.exceptionOps).isEmpty();
    }

    @Test
    public void refreshFailure_recordedAsException() {
        RedissonRBucketCache cache = build(new CacheConfig(), settingWith(null, null));
        RecordingRecorder recorder = new RecordingRecorder();
        cache.setMetricsRecorder(recorder);

        cache.recordRefreshFailure();

        assertThat(recorder.exceptionOps).containsExactly("l2-refresh-fail");
        assertThat(recorder.latencyOps).isEmpty();
    }
}
