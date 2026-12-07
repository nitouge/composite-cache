package io.github.nitouge.cache.core.metrics;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.assertj.core.api.Assertions.within;

/**
 * {@link CacheStatisticsAggregator} 的聚合、快照与生命周期测试。
 */
public class CacheStatisticsAggregatorTest {

    private CacheStatisticsAggregator aggregator;

    @AfterEach
    public void tearDown() {
        if (aggregator != null) {
            aggregator.shutdown();
            aggregator = null;
        }
    }

    @Test
    public void shouldAggregateHitsMissesAndEvictions() {
        aggregator = new CacheStatisticsAggregator(3600, null);

        aggregator.recordHit("user");
        aggregator.recordHit("user", "L1");
        aggregator.recordHit("user", "L1", 2);
        aggregator.recordHit("user", "L2");
        aggregator.recordMiss("user", 3);
        aggregator.recordEviction("user", 1);
        // 非正数应被忽略
        aggregator.recordHit("user", "L1", 0);
        aggregator.recordMiss("user", -1);

        CacheStatisticsAggregator.CacheStats stats = aggregator.getStats("user");
        assertThat(stats).isNotNull();
        assertThat(stats.getHitCount()).isEqualTo(5);
        assertThat(stats.getL1HitCount()).isEqualTo(3);
        assertThat(stats.getL2HitCount()).isEqualTo(1);
        assertThat(stats.getMissCount()).isEqualTo(3);
        assertThat(stats.getEvictionCount()).isEqualTo(1);
        assertThat(stats.getTotalRequests()).isEqualTo(8);
        assertThat(stats.getHitRate()).isCloseTo(5.0 / 8, within(1e-9));

        CacheStatisticsAggregator.GlobalCacheStats global = aggregator.getGlobalStats();
        assertThat(global.getTotalHits()).isEqualTo(5);
        assertThat(global.getTotalMisses()).isEqualTo(3);
        assertThat(global.getTotalRequests()).isEqualTo(8);
        assertThat(global.getHitRate()).isCloseTo(5.0 / 8, within(1e-9));
    }

    @Test
    public void getAllStatsShouldReturnSnapshotOfKeys() {
        aggregator = new CacheStatisticsAggregator(3600, null);
        aggregator.recordHit("user");
        aggregator.recordHit("order");

        java.util.Map<String, CacheStatisticsAggregator.CacheStats> snapshot = aggregator.getAllStats();
        assertThat(snapshot).containsKeys("user", "order");

        // 新增缓存不影响已取出的快照
        aggregator.recordHit("product");
        assertThat(snapshot).doesNotContainKey("product");
        assertThat(aggregator.getAllStats()).containsKey("product");
    }

    @Test
    public void getStatsShouldReturnNullForUnknownCache() {
        aggregator = new CacheStatisticsAggregator(3600, null);
        assertThat(aggregator.getStats("missing")).isNull();
    }

    @Test
    public void shouldRejectNonPositiveReportInterval() {
        assertThatThrownBy(() -> new CacheStatisticsAggregator(0, null))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("reportIntervalSeconds");
        assertThatThrownBy(() -> new CacheStatisticsAggregator(-1, null))
                .isInstanceOf(IllegalArgumentException.class);
    }
}
