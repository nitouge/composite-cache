package io.github.nitouge.cache.core.impl;

import com.github.benmanes.caffeine.cache.Cache;
import com.github.benmanes.caffeine.cache.Caffeine;
import com.github.benmanes.caffeine.cache.LoadingCache;
import io.github.nitouge.cache.core.config.CacheConfig;
import io.github.nitouge.cache.core.impl.base.AbstractL1Cache;
import io.github.nitouge.cache.core.impl.level1.CaffeineCache;
import io.github.nitouge.cache.core.spi.CacheLoader;
import io.github.nitouge.cache.core.wrapper.NullValueWrapper;
import org.junit.jupiter.api.Test;
import org.mockito.Mockito;

import java.lang.reflect.Field;
import java.util.Map;
import java.util.concurrent.ScheduledFuture;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * {@link CaffeineCache} 的单元测试。
 *
 * <p>补齐默认L1实现的关键路径覆盖：manual模式CRUD、NullValue防穿透簿记、
 * {@code values()} 解包语义，以及 {@code close()} 对周期任务的取消（动态缓存下防止任务与对象泄漏）。
 */
public class CaffeineCacheTest {

    private CaffeineCache newManualCache(boolean allowNullValues) {
        CacheConfig cacheConfig = new CacheConfig().setAllowNullValues(allowNullValues);
        cacheConfig.getCaffeine().setManualCache(true);
        Cache<Object, Object> nativeCache = Caffeine.newBuilder().maximumSize(100).build();
        return new CaffeineCache("testCaffeine", cacheConfig, null, null, nativeCache);
    }

    private Object field(Object target, String name) throws Exception {
        Field f = AbstractL1Cache.class.getDeclaredField(name);
        f.setAccessible(true);
        return f.get(target);
    }

    @Test
    public void putAndGet_shouldReturnStoredValue() {
        CaffeineCache cache = newManualCache(true);

        cache.put("k1", "v1");

        assertThat(cache.get("k1")).isEqualTo("v1");
        assertThat(cache.getIfPresent("k1")).isEqualTo("v1");
        assertThat(cache.isExists("k1")).isTrue();
        assertThat(cache.size()).isEqualTo(1);
        assertThat(cache.getCacheType()).isNotBlank();
    }

    @Test
    public void get_whenMissing_shouldReturnNull() {
        CaffeineCache cache = newManualCache(true);

        assertThat(cache.get("missing")).isNull();
        assertThat(cache.getIfPresent("missing")).isNull();
        assertThat(cache.isExists("missing")).isFalse();
    }

    @Test
    public void putNull_whenAllowNullValues_shouldStoreNullWrapperAndReturnNull() {
        CaffeineCache cache = newManualCache(true);

        cache.put("nullKey", null);

        // 物理上是NullValueWrapper（防穿透），逻辑读出来是null，且isExists为true
        assertThat(cache.get("nullKey")).isNull();
        assertThat(cache.isExists("nullKey")).isTrue();
    }

    @Test
    public void putNull_whenNotAllowNullValues_shouldInvalidateKey() {
        CaffeineCache cache = newManualCache(false);
        cache.put("k", "v");

        cache.put("k", null);

        assertThat(cache.get("k")).isNull();
        assertThat(cache.isExists("k")).isFalse();
    }

    @Test
    public void batchGet_whenNullValueHit_shouldKeepNullKey() {
        CaffeineCache cache = newManualCache(true);
        cache.put("n", null);
        cache.put("v", "value");

        java.util.Map<Object, Object> keyMap = new java.util.HashMap<>();
        keyMap.put("n", "n");
        keyMap.put("v", "v");

        Map<Object, Object> result = cache.batchGet(keyMap, true);

        assertThat(result).containsKeys("n", "v");
        assertThat(result.get("n")).isNull();
        assertThat(result.get("v")).isEqualTo("value");
    }

    @Test
    public void values_shouldUnwrapNullValuePlaceholder() {
        CaffeineCache cache = newManualCache(true);
        cache.put("v", "value");
        cache.put("n", null);

        assertThat(cache.values()).hasSize(2);
        assertThat(cache.values()).contains("value", (Object) null);
        assertThat(cache.values()).noneMatch(value -> value instanceof NullValueWrapper);
    }

    @Test
    public void close_shouldCancelNullValueClearTask_andBeIdempotent() throws Exception {
        CaffeineCache cache = newManualCache(true);

        // allowNullValues=true 时 init 会注册 NullValue 清理任务并保存句柄
        ScheduledFuture<?> future = (ScheduledFuture<?>) field(cache, "nullValueClearFuture");
        assertThat((Object) future).isNotNull();
        assertThat(future.isCancelled()).isFalse();

        cache.close();

        assertThat(future.isCancelled()).isTrue();
        Object remaining = field(cache, "nullValueClearFuture");
        assertThat(remaining).isNull();
        // 幂等：重复调用不抛异常
        cache.close();
    }

    // ===== loading模式 / 主动刷新 / 过期sweep的覆盖 =====

    @SuppressWarnings("unchecked")
    private CaffeineCache newLoadingCache(CaffeineCacheTest.LoadingSource source) {
        CacheConfig cacheConfig = new CacheConfig();
        LoadingCache<Object, Object> nativeCache = Caffeine.newBuilder().maximumSize(100).build(source::load);
        CacheLoader<Object, Object> loader = Mockito.mock(CacheLoader.class);
        return new CaffeineCache("testLoading", cacheConfig, loader, null, nativeCache);
    }

    @FunctionalInterface
    private interface LoadingSource {
        Object load(Object key);
    }

    @Test
    public void loadingCache_get_shouldDelegateToNativeLoader() {
        CaffeineCache cache = newLoadingCache(key -> "loaded:" + key);

        assertThat(cache.get("k1")).isEqualTo("loaded:k1");
        assertThat(cache.isExists("k1")).isTrue();
    }

    @Test
    public void loadingCache_refresh_shouldNotThrow() {
        CaffeineCache cache = newLoadingCache(key -> "loaded:" + key);
        cache.get("k1");

        cache.refresh("k1");

        assertThat(cache.get("k1")).isEqualTo("loaded:k1");
    }

    @Test
    public void loadingCache_refreshAllExpiredCache_shouldHandleSweepBudget() {
        CaffeineCache cache = newLoadingCache(key -> "loaded:" + key);
        cache.get("a");
        cache.get("b");

        // 默认预算（10s）下正常完成
        cache.refreshAllExpiredCache();

        // 极端小预算：只处理部分key即提前结束，且不抛异常
        CacheConfig tightConfig = new CacheConfig();
        tightConfig.getCaffeine().setRefreshSweepTimeoutMillis(1L);
        LoadingCache<Object, Object> nativeCache =
                Caffeine.newBuilder().maximumSize(100).build(key -> {
                    try {
                        Thread.sleep(5L);
                    } catch (InterruptedException e) {
                        Thread.currentThread().interrupt();
                    }
                    return "loaded:" + key;
                });
        @SuppressWarnings("unchecked")
        CacheLoader<Object, Object> loader = Mockito.mock(CacheLoader.class);
        CaffeineCache tight = new CaffeineCache("tight", tightConfig, loader, null, nativeCache);
        for (int i = 0; i < 5; i++) {
            tight.get("k" + i);
        }

        tight.refreshAllExpiredCache();

        assertThat(tight.size()).isEqualTo(5);
    }
}
