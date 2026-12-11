package io.github.nitouge.cache.core.wrapper;

import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * {@link LogicalExpireWrapper} 过期逻辑与元数据的单元测试。
 *
 */
public class LogicalExpireWrapperTest {

    @Test
    public void notExpired_whenNowBeforeExpireAt() {
        LogicalExpireWrapper w = new LogicalExpireWrapper("v", 1000L);
        assertThat(w.isExpired(999L)).isFalse();
        assertThat(w.isExpired(1000L)).isFalse(); // 边界：等于不算过期
    }

    @Test
    public void expired_whenNowAfterExpireAt() {
        LogicalExpireWrapper w = new LogicalExpireWrapper("v", 1000L);
        assertThat(w.isExpired(1001L)).isTrue();
    }

    @Test
    public void neverExpires_whenMaxValue() {
        LogicalExpireWrapper w = new LogicalExpireWrapper("v", Long.MAX_VALUE);
        assertThat(w.isExpired(System.currentTimeMillis())).isFalse();
    }

    @Test
    public void dataIsPreserved() {
        LogicalExpireWrapper w = new LogicalExpireWrapper("hello", 1L);
        assertThat(w.getData()).isEqualTo("hello");
    }

    @Test
    public void writeTime_shouldDefaultToNow() {
        long before = System.currentTimeMillis();
        LogicalExpireWrapper w = new LogicalExpireWrapper("v", before + 10_000L);

        assertThat(w.getCreateTime()).isBetween(before, System.currentTimeMillis());
        assertThat(w.ttlMillis()).isEqualTo(10_000L);
        assertThat(w.ageMillis(System.currentTimeMillis())).isGreaterThanOrEqualTo(0L);
    }

    @Test
    public void explicitCreateTime_shouldBeKept() {
        LogicalExpireWrapper w = new LogicalExpireWrapper("v", 2000L, 1000L);

        assertThat(w.getCreateTime()).isEqualTo(1000L);
        assertThat(w.remainingMillis(1500L)).isEqualTo(500L);
        assertThat(w.ttlMillis()).isEqualTo(1000L);
        assertThat(w.ageMillis(1600L)).isEqualTo(600L);
    }

    @Test
    public void legacyValue_withoutCreateTime_shouldReportUnknownAgeAndTtl() {
        LogicalExpireWrapper w = new LogicalExpireWrapper();
        w.setData("v");
        w.setLogicalExpireAt(1000L);

        assertThat(w.getCreateTime()).isZero();
        assertThat(w.ageMillis(2000L)).isEqualTo(-1L);
        assertThat(w.ttlMillis()).isEqualTo(-1L);
        assertThat(w.isExpired(2000L)).isTrue();
    }

    @Test
    public void aboutToExpire_shouldHonorAdvanceWindow() {
        LogicalExpireWrapper w = new LogicalExpireWrapper("v", 10_000L, 0L);

        // 剩余5000ms：提前量6000 -> 即将过期；提前量4000 -> 未到
        assertThat(w.isAboutToExpire(5_000L, 6_000L)).isTrue();
        assertThat(w.isAboutToExpire(5_000L, 4_000L)).isFalse();
        // 提前量非法（负数）= 仅判断已过期
        assertThat(w.isAboutToExpire(10_001L, -1L)).isTrue();
        assertThat(w.isAboutToExpire(10_000L, -1L)).isFalse();
    }

    @Test
    public void toString_shouldContainKeyFields() {
        LogicalExpireWrapper w = new LogicalExpireWrapper("v", 2000L, 1000L);
        assertThat(w.toString()).contains("logicalExpireAt=2000", "createTime=1000");
    }
}
