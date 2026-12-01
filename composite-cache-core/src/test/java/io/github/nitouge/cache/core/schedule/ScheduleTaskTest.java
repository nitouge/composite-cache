package io.github.nitouge.cache.core.schedule;

import com.github.benmanes.caffeine.cache.Cache;
import io.github.nitouge.cache.core.api.L1Cache;
import io.github.nitouge.cache.core.consts.CacheConsts;
import org.junit.jupiter.api.Test;
import org.slf4j.MDC;

import java.util.concurrent.ScheduledExecutorService;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatCode;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

/**
 * 调度任务与调度器的回归测试（C14-5）。
 *
 * <p>关键契约：
 * <ul>
 *   <li>任务内部异常必须被吞掉，否则 {@code scheduleWithFixedDelay} 会静默终止周期任务</li>
 *   <li>任务结束后必须清理 MDC.SID，避免污染复用的调度线程</li>
 *   <li>两个 Support 的调度器是进程单例，shutdown 后可重建</li>
 * </ul>
 */
public class ScheduleTaskTest {

    @Test
    public void nullValueClearTask_whenCleanUpThrows_shouldSwallowAndClearMdc() {
        Cache<Object, Integer> cache = mock(Cache.class);
        when(cache.estimatedSize()).thenReturn(1L);
        doThrow(new RuntimeException("cleanUp boom")).when(cache).cleanUp();

        NullValueClearTask task = new NullValueClearTask("c1", cache);

        assertThatCode(task::run).doesNotThrowAnyException();
        assertThat(MDC.get(CacheConsts.SID)).isNull();
    }

    @Test
    public void nullValueClearTask_whenEmpty_shouldSkipWithoutError() {
        Cache<Object, Integer> cache = mock(Cache.class);
        when(cache.estimatedSize()).thenReturn(0L);

        assertThatCode(new NullValueClearTask("c1", cache)::run).doesNotThrowAnyException();
        assertThat(MDC.get(CacheConsts.SID)).isNull();
    }

    @Test
    public void expiredCacheRefreshTask_whenRefreshThrows_shouldSwallow() {
        L1Cache l1Cache = mock(L1Cache.class);
        when(l1Cache.getCacheName()).thenReturn("c1");
        doThrow(new RuntimeException("refresh boom")).when(l1Cache).refreshAllExpiredCache();

        assertThatCode(new ExpiredCacheRefreshTask(l1Cache)::run).doesNotThrowAnyException();
    }

    @Test
    public void supports_shouldBeSingletonAndRecreatableAfterShutdown() {
        ScheduledExecutorService refresh1 = ExpiredCacheRefreshSupport.getInstance(2);
        assertThat(ExpiredCacheRefreshSupport.getInstance(8)).isSameAs(refresh1);
        ExpiredCacheRefreshSupport.shutdown();

        ScheduledExecutorService refresh2 = ExpiredCacheRefreshSupport.getInstance(2);
        assertThat(refresh2).isNotSameAs(refresh1);
        ExpiredCacheRefreshSupport.shutdown();

        ScheduledExecutorService clear1 = NullValueClearSupport.getInstance();
        assertThat(NullValueClearSupport.getInstance()).isSameAs(clear1);
        NullValueClearSupport.shutdown();

        ScheduledExecutorService clear2 = NullValueClearSupport.getInstance();
        assertThat(clear2).isNotSameAs(clear1);
        NullValueClearSupport.shutdown();
    }
}
