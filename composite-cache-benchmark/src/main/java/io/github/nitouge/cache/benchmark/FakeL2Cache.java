package io.github.nitouge.cache.benchmark;

import io.github.nitouge.cache.core.api.L2Cache;
import io.github.nitouge.cache.core.config.CacheConfig;
import io.github.nitouge.cache.core.consts.CacheConsts;
import io.github.nitouge.cache.core.impl.base.AbstractAdaptingCache;

import java.util.HashMap;
import java.util.Map;
import java.util.concurrent.Callable;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.TimeUnit;

/**
 * 进程内L2替身：用 {@link ConcurrentHashMap} 模拟远端缓存。
 *
 * <p>用途：把CompositeCache的L1+L2编排、回填、批处理等路径放进JMH测量，
 * <b>同时排除Redis网络往返与序列化</b>。真实L2的吞吐/延迟应以独立基准（真Redis）
 * 或端到端压测为准，不能直接用本类的数字下结论。
 */
public class FakeL2Cache extends AbstractAdaptingCache implements L2Cache {

    private final ConcurrentHashMap<Object, Object> store = new ConcurrentHashMap<>();

    /**
     * 是否保留写入：false时put为no-op、读永远未命中。
     * 用于批量回源基准（持续新key场景），避免L2无界增长把GC噪声带进测量。
     */
    private final boolean retainValues;

    public FakeL2Cache(String cacheName, CacheConfig cacheConfig) {
        this(cacheName, cacheConfig, true);
    }

    public FakeL2Cache(String cacheName, CacheConfig cacheConfig, boolean retainValues) {
        super(cacheName, cacheConfig);
        this.retainValues = retainValues;
    }

    @Override
    public Object get(Object key) {
        if (!retainValues) {
            return null;
        }
        Object raw = store.get(key);
        return fromCacheValue(raw);
    }

    @Override
    @SuppressWarnings("unchecked")
    public <T> T get(Object key, Callable<T> valueLoader) {
        Object value = get(key);
        if (value != null) {
            return (T) value;
        }
        if (isExists(key)) {
            // 命中空值占位
            return null;
        }
        try {
            T loaded = valueLoader.call();
            put(key, loaded);
            return loaded;
        } catch (Exception e) {
            throw new RuntimeException("fake L2 loader failed", e);
        }
    }

    @Override
    public void put(Object key, Object value) {
        if (retainValues) {
            store.put(key, toCacheValue(value));
        }
    }

    @Override
    public void evict(Object key) {
        store.remove(key);
    }

    @Override
    public void clear() {
        store.clear();
    }

    @Override
    public boolean isExists(Object key) {
        return retainValues && store.containsKey(key);
    }

    @Override
    public String getCacheType() {
        return "FAKE_L2";
    }

    @Override
    public Object getActualCache() {
        return store;
    }

    @Override
    public Object buildKey(Object key) {
        return getCacheName() + CacheConsts.SPLIT_MULTI + key;
    }

    @Override
    public long getExpireTime() {
        return -1L;
    }

    @Override
    public TimeUnit getExpireTimeUnit() {
        return TimeUnit.SECONDS;
    }

    @Override
    @SuppressWarnings("unchecked")
    public <K, V> Map<K, V> batchGet(Map<K, Object> keyMap, boolean returnNullValueKey) {
        if (!retainValues) {
            return new HashMap<>();
        }
        Map<K, V> result = new HashMap<>();
        for (Map.Entry<K, Object> entry : keyMap.entrySet()) {
            Object raw = store.get(entry.getKey());
            if (raw == null && !store.containsKey(entry.getKey())) {
                continue;
            }
            V value = (V) fromCacheValue(raw);
            if (value != null) {
                result.put(entry.getKey(), value);
            } else if (returnNullValueKey) {
                result.put(entry.getKey(), null);
            }
        }
        return result;
    }
}
