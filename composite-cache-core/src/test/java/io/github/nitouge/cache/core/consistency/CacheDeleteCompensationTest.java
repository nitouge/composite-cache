package io.github.nitouge.cache.core.consistency;

import io.github.nitouge.cache.core.api.CacheManager;
import io.github.nitouge.cache.core.impl.CompositeCache;
import org.junit.jupiter.api.Test;
import org.redisson.api.RQueue;
import org.redisson.api.RedissonClient;

import static org.assertj.core.api.Assertions.assertThatCode;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.argThat;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * {@link CacheDeleteCompensation} 回归测试（C9-1 / C9-2 / C9-3）。
 *
 */
public class CacheDeleteCompensationTest {

    /** 大间隔，避免后台补偿任务在短测试期内运行。 */
    private CacheDeleteCompensation newCompensation(RedissonClient client) {
        return new CacheDeleteCompensation(client, 3, 3600L);
    }

    @Test
    public void recordDeleteFailure_nullKey_shouldNotThrowNorTouchQueue() {
        RedissonClient client = mock(RedissonClient.class);
        try (CacheDeleteCompensation compensation = newCompensation(client)) {
            // C9-2：key 为 null 时此前 key.toString() 会 NPE；现应安全返回、不触碰队列
            assertThatCode(() -> compensation.recordDeleteFailure("user", null)).doesNotThrowAnyException();
            verify(client, never()).getQueue(anyString());
        }
    }

    @Test
    public void deleteCacheWithRecord_whenCacheManagerNotWired_shouldNotThrow() {
        RedissonClient client = mock(RedissonClient.class);
        try (CacheDeleteCompensation compensation = newCompensation(client)) {
            // C9-3：未注入 CacheManager 时此前会 NPE；现应安全返回
            assertThatCode(() -> compensation.deleteCacheWithRecord("user", "k1")).doesNotThrowAnyException();
        }
    }

    @SuppressWarnings("unchecked")
    @Test
    public void compensate_whenCompositeL2EvictFails_shouldIncrementRetryCountAndRequeue() {
        RedissonClient client = mock(RedissonClient.class);
        RQueue<CacheDeleteCompensation.DeleteFailureRecord> queue = mock(RQueue.class);
        when(client.<CacheDeleteCompensation.DeleteFailureRecord>getQueue(anyString())).thenReturn(queue);
        when(queue.size()).thenReturn(1);

        CacheDeleteCompensation.DeleteFailureRecord record = new CacheDeleteCompensation.DeleteFailureRecord();
        record.setCacheName("user");
        record.setKey("k1");
        record.setRetryCount(0);
        when(queue.poll()).thenReturn(record);

        CacheManager manager = mock(CacheManager.class);
        CompositeCache composite = mock(CompositeCache.class);
        when(manager.getCache("user")).thenReturn(composite);
        doThrow(new RuntimeException("redis down")).when(composite).evictL2Only("k1");

        try (CacheDeleteCompensation compensation = newCompensation(client)) {
            compensation.setCacheManager(manager);

            compensation.compensateFailedDeletes();
        }

        // C9-1：补偿必须"感知"L2 删除失败（直接删 L2，绕过 CompositeCache 吞异常重记），
        // 从而 retryCount 递增并重新入队；旧实现会假成功并永久丢失该记录。
        verify(composite).evictL2Only("k1");
        verify(queue).add(argThat(requeued -> requeued != null
                && "k1".equals(requeued.getKey())
                && requeued.getRetryCount() == 1));
    }
}
