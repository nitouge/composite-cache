package io.github.nitouge.cache.core.sync;

import io.github.nitouge.cache.core.consts.enums.CacheSyncTypeEnum;
import io.github.nitouge.cache.core.sync.listener.CacheSyncMessage;
import org.junit.jupiter.api.Test;

import java.util.concurrent.ThreadPoolExecutor;

import static org.assertj.core.api.Assertions.assertThatCode;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.mock;

/**
 * 异步广播线程池拒绝时的降级回归测试（{@link AbstractCacheSyncPolicy#submitPublish}）。
 *
 * <p>历史bug：{@code RedisCacheSyncPolicy}/{@code EnhancedRedisCacheSyncPolicy} 的异步发布直接
 * {@code pool.execute(...)}，而 {@code ThreadPoolRegistry} 的拒绝策略是抛
 * {@link java.util.concurrent.RejectedExecutionException}。业务写路径（L1 put/evict/clear）里
 * "本地缓存已写入成功"后同步广播排不上队，异常会直接冒到业务调用方，把可选的旁路能力升级成写路径故障。
 */
public class CacheSyncPolicyPublishRejectTest {

    /** 暴露 protected 的 submitPublish 供测试调用。 */
    private static final class TestPolicy extends AbstractCacheSyncPolicy<Object> {
        void submit(ThreadPoolExecutor pool, Runnable task, CacheSyncMessage message) {
            submitPublish(pool, "test-pool", task, message);
        }

        @Override
        public void run() {
            // 测试用：无需建连
        }

        @Override
        public void publish(CacheSyncMessage message) {
            // 测试用：无需发布
        }

        @Override
        public void close() {
            // 测试用：无需断开
        }
    }

    private static CacheSyncMessage message() {
        return new CacheSyncMessage()
                .setCacheName("user")
                .setKey("1")
                .setCacheSyncType(CacheSyncTypeEnum.EVICT)
                .setMsgDesc("evict(user, 1)");
    }

    @Test
    public void submitPublish_whenPoolRejects_doesNotThrow() {
        ThreadPoolExecutor rejectingPool = mock(ThreadPoolExecutor.class);
        doThrow(new java.util.concurrent.RejectedExecutionException("queue full"))
                .when(rejectingPool).execute(any());

        TestPolicy policy = new TestPolicy();

        assertThatCode(() -> policy.submit(rejectingPool, () -> { }, message()))
                .doesNotThrowAnyException();
    }

    @Test
    public void submitPublish_whenMessageNull_doesNotThrow() {
        ThreadPoolExecutor rejectingPool = mock(ThreadPoolExecutor.class);
        doThrow(new java.util.concurrent.RejectedExecutionException("queue full"))
                .when(rejectingPool).execute(any());

        TestPolicy policy = new TestPolicy();

        assertThatCode(() -> policy.submit(rejectingPool, () -> { }, null))
                .doesNotThrowAnyException();
    }
}
