package io.github.nitouge.cache.core.loader.task;

import lombok.Getter;
import lombok.Setter;
import lombok.extern.slf4j.Slf4j;

import java.util.concurrent.Callable;

/**
 * 缓存加载任务
 *
 * <p>把"业务回源方法（{@link Callable}）"桥接到LoadingCache的单一loader：
 * 每个key对应一个 {@code ValueLoaderTask}，{@code load(key)} 时取出并执行对应的回源逻辑。
 *
 * <p>同一key的并发/重复刷新单飞由底层缓存自身保证（Caffeine/Guava的LoadingCache对同一key
 * 只会有一个加载/刷新在途），本类不再自管"刷新中"标记。
 *
 */
@Slf4j
public class LoadValueTask implements Callable<Object> {

    /** 缓存名。 */
    private final String cacheName;

    /** 缓存key。 */
    private final Object key;

    /** 业务回源方法；可为null（仅刷新时持有）。 */
    @Getter
    @Setter
    private Callable<?> valueLoader;

    public LoadValueTask(String cacheName, Object key, Callable<?> valueLoader) {
        if (cacheName == null || cacheName.isEmpty()) {
            throw new IllegalArgumentException("cacheName cannot be null or empty");
        }
        this.cacheName = cacheName;
        this.key = key;
        this.valueLoader = valueLoader;
    }

    /** 执行回源；valueLoader为空时返回null并告警。 */
    @Override
    public Object call() throws Exception {
        if (valueLoader == null) {
            log.warn("ValueLoader is null, skip loading, cacheName={}, key={}", cacheName, key);
            return null;
        }

        long startTime = System.currentTimeMillis();
        try {
            Object result = valueLoader.call();
            if (log.isDebugEnabled()) {
                long duration = System.currentTimeMillis() - startTime;
                log.debug("ValueLoader executed successfully, cacheName={}, key={}, duration={}ms", cacheName, key, duration);
            }
            return result;
        } catch (Exception e) {
            log.error("ValueLoader execution failed, cacheName={}, key={}", cacheName, key, e);
            throw e;
        }
    }
}
