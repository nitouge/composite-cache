package io.github.nitouge.cache.autoconfigure;

import io.github.nitouge.cache.core.api.CacheManager;
import io.github.nitouge.cache.core.api.CacheTemplate;
import io.github.nitouge.cache.core.config.CacheConfig;
import io.github.nitouge.cache.core.metrics.CacheMetricsRecorder;
import io.github.nitouge.cache.core.metrics.NoOpCacheMetricsRecorder;
import io.github.nitouge.cache.core.consistency.CacheDeleteCompensation;
import io.github.nitouge.cache.core.consistency.MasterSlaveConsistencyHandler;
import io.micrometer.core.instrument.MeterRegistry;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import org.junit.jupiter.api.Test;
import org.redisson.api.RedissonClient;
import org.springframework.boot.autoconfigure.AutoConfigurations;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;

/**
 * 使用 {@link ApplicationContextRunner} 对 {@link CompositeCacheConfiguration} 进行端到端冒烟测试。
 * 验证starter在L1-only模式（无Redis）下正确装配，以及可选的一致性bean仅在相应属性启用时注册。
 *
 */
public class CompositeCacheConfigurationTest {

    private final ApplicationContextRunner runner = new ApplicationContextRunner()
            .withConfiguration(AutoConfigurations.of(CompositeCacheConfiguration.class));

    @Test
    public void whenDisabled_shouldNotCreateBeans() {
        runner.run(ctx -> assertThat(ctx).doesNotHaveBean(CacheManager.class));
    }

    @Test
    public void whenEnabledL1Only_shouldWireCoreBeans() {
        runner.withPropertyValues(
                        "composite-cache.enabled=true",
                        "composite-cache.config.cache-mode=L1")
                .run(ctx -> {
                    assertThat(ctx).hasNotFailed();
                    assertThat(ctx).hasSingleBean(CacheManager.class);
                    assertThat(ctx).hasSingleBean(CacheTemplate.class);
                    // 统一指标记录器始终存在（无监控后端时为 NoOp）
                    assertThat(ctx).hasSingleBean(CacheMetricsRecorder.class);
                    // 一致性能力默认关闭
                    assertThat(ctx).doesNotHaveBean(CacheDeleteCompensation.class);
                    assertThat(ctx).doesNotHaveBean(MasterSlaveConsistencyHandler.class);
                });
    }

    @Test
    public void whenConsistencyEnabled_shouldRegisterOptInBeans() {
        runner.withBean(RedissonClient.class, () -> mock(RedissonClient.class))
                .withPropertyValues(
                        "composite-cache.enabled=true",
                        "composite-cache.config.cache-mode=L1",
                        "composite-cache.config.consistency.delete-compensation=true",
                        "composite-cache.config.consistency.master-slave=true")
                .run(ctx -> {
                    assertThat(ctx).hasNotFailed();
                    assertThat(ctx).hasSingleBean(CacheDeleteCompensation.class);
                    assertThat(ctx).hasSingleBean(MasterSlaveConsistencyHandler.class);
                });
    }

    @Test
    public void whenDeleteCompensationEnabledWithoutRedisson_shouldNotRegisterBean() {
        // S1-6：补偿记录依赖 Redis 队列，无 RedissonClient 时不注册（避免空转的后台线程与周期 warn）
        runner.withPropertyValues(
                        "composite-cache.enabled=true",
                        "composite-cache.config.cache-mode=L1",
                        "composite-cache.config.consistency.delete-compensation=true")
                .run(ctx -> {
                    assertThat(ctx).hasNotFailed();
                    assertThat(ctx).doesNotHaveBean(CacheDeleteCompensation.class);
                });
    }

    @Test
    public void whenDelayedDoubleDeleteEnabled_contextShouldStartCleanly() {
        runner.withPropertyValues(
                        "composite-cache.enabled=true",
                        "composite-cache.config.cache-mode=L1",
                        "composite-cache.config.consistency.delayed-double-delete=true")
                .run(ctx -> {
                    assertThat(ctx).hasNotFailed();
                    assertThat(ctx).hasSingleBean(CacheManager.class);
                });
    }

    @Test
    public void whenL1OnlyWithRedisSyncConfigured_contextShouldStartCleanly() {
        // 回归：没有RedissonClient时自动降级为L1，但cache-sync-policy.msg-type=REDIS会把
        // 一个"需要Redis客户端"的同步策略挂到L1上，启动阶段run()里NPE → 应用起不来。
        runner.withPropertyValues(
                        "composite-cache.enabled=true",
                        "composite-cache.config.cache-mode=L1",
                        "composite-cache.config.cache-sync-policy.msg-type=REDIS")
                .run(ctx -> {
                    assertThat(ctx).hasNotFailed();
                    assertThat(ctx).hasSingleBean(CacheManager.class);
                    // L1-only下同步策略应被关闭，避免后台线程与启动期NPE
                    assertThat(ctx.getBean(CacheConfig.class).getCacheSyncPolicy().getMsgType()).isNull();
                });
    }

    @Test
    public void whenMeterRegistryPresent_metricsRecorderComposesToMicrometer() {
        // 回归：指标记录器必须真正接到MeterRegistry上（否则cache.hit/miss指标恒为空且无任何报错）。
        // 注意：CacheMetrics / CacheStatisticsAggregator本身也实现CacheMetricsRecorder，
        // 故按类型存在多个候选，注入点依赖@Primary的组合记录器——这里验证按类型解析到的就是它。
        runner.withBean(MeterRegistry.class, SimpleMeterRegistry::new)
                .withPropertyValues(
                        "composite-cache.enabled=true",
                        "composite-cache.config.cache-mode=L1")
                .run(ctx -> {
                    assertThat(ctx).hasNotFailed();
                    assertThat(ctx.getBean(CacheMetricsRecorder.class))
                            .isNotSameAs(NoOpCacheMetricsRecorder.INSTANCE);
                });
    }
}
