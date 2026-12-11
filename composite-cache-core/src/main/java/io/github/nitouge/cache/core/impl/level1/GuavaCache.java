package io.github.nitouge.cache.core.impl.level1;

import com.google.common.cache.CacheLoader.InvalidCacheLoadException;
import com.google.common.cache.LoadingCache;
import com.google.common.util.concurrent.UncheckedExecutionException;
import io.github.nitouge.cache.core.spi.CacheLoader;
import io.github.nitouge.cache.core.api.CacheSyncPolicy;
import io.github.nitouge.cache.core.config.CacheConfig;
import io.github.nitouge.cache.core.consts.enums.CacheTypeEnum;
import io.github.nitouge.cache.core.exception.CacheException;
import io.github.nitouge.cache.core.impl.base.AbstractL1Cache;
import io.github.nitouge.cache.core.loader.ValueLoadFunction;
import io.github.nitouge.cache.core.loader.task.LoadValueTask;
import io.github.nitouge.cache.core.wrapper.NullValueWrapper;
import lombok.extern.slf4j.Slf4j;

import java.util.Collection;
import java.util.HashMap;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.Callable;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.TimeUnit;

/**
 * Guava Cache（L1本地缓存实现，Caffeine的可选替代）。
 *
 * <p>共用逻辑（NullValue簿记、过期刷新调度、写路径put/evict/clear、同步消息等）见父类 {@link AbstractL1Cache}；
 * 本类只实现Guava原生差异。
 *
 * <h3>与Caffeine的关键差异</h3>
 * <ul>
 *   <li>Guava缓存<b>不允许null值</b>。框架通过 {@link NullValueWrapper} 将null包装为占位对象后存储；
 *       当 {@code allowNullValues=false} 且数据缺失时，LoadingCache的load返回null会抛
 *       {@link InvalidCacheLoadException}，此处统一捕获并按"未命中"处理（返回null）。</li>
 *   <li>内部记录NullValue TTL的 {@code nullValueCache} 复用Caffeine实现（见父类），
 *       以保证NullValue语义在不同L1实现间完全一致，并直接复用现有加载器集成。</li>
 * </ul>
 *
 * @see CaffeineCache 对等的Caffeine实现
 */
@Slf4j
public class GuavaCache extends AbstractL1Cache {

    /**
     * L1 底层的Guava缓存实例
     */
    private final com.google.common.cache.Cache<Object, Object> guavaCache;

    public GuavaCache(String cacheName,
                      CacheConfig cacheConfig,
                      CacheLoader<Object, Object> cacheLoader,
                      CacheSyncPolicy<?> cacheSyncPolicy,
                      com.google.common.cache.Cache<Object, Object> guavaCache) {
        super(cacheName, cacheConfig, cacheLoader, cacheSyncPolicy);
        this.guavaCache = guavaCache;
        // 原生缓存字段已就绪后再做共用初始化（NullValue簿记 + 刷新调度）
        init(cacheConfig.getGuava());
    }

    /** 缓存类型标识：GUAVA。 */
    @Override
    public String getCacheType() {
        return CacheTypeEnum.GUAVA.name();
    }

    /** 返回原生Guava缓存对象。 */
    @Override
    public com.google.common.cache.Cache<Object, Object> getActualCache() {
        return this.guavaCache;
    }

    /** 是否为LoadingCache模式（原生缓存是LoadingCache且注入了加载器）。 */
    @Override
    public boolean isLoadingCache() {
        return this.guavaCache instanceof LoadingCache && null != getCacheLoader();
    }

    /** 读：LoadingCache会走加载器；manual模式等价getIfPresent。 */
    @Override
    public Object get(Object key) {
        if (isLoadingCache()) {
            // LoadingCache在数据过期时（若配置了refresh）会先返回旧值，再异步加载
            Object value = loadingGet(key);
            if (log.isDebugEnabled()) {
                log.debug("LoadingCache.get cache, cacheName={}, key={}, hit={}", getCacheName(), key, value != null);
            }
            return fromCacheValue(value);
        }
        return fromCacheValue(this.guavaCache.getIfPresent(key));
    }

    /** 只读探测，不触发加载；顺带记录L1命中统计。 */
    @Override
    public Object getIfPresent(Object key) {
        Object raw = this.guavaCache.getIfPresent(key);
        recordL1Access(raw != null); // L1-only部署的命中/未命中统计（NoOp时无开销）
        return fromCacheValue(raw);
    }

    /** 未命中时用valueLoader加载并回填（同一key单飞）。 */
    @SuppressWarnings("unchecked")
    @Override
    public <T> T get(Object key, Callable<T> callable) {
        // L1-only部署时cache.load埋点（组合层已包同语义埋点，避免重复）
        Callable<T> loader = wrapWithLoadMetrics(callable);
        if (isLoadingCache()) {
            boolean hit = isMetricsRecording() && this.guavaCache.getIfPresent(key) != null;
            // 将Callable设置到自定义CacheLoader，以便load()中执行业务方法加载数据
            getCacheLoader().addValueLoaderTask(key, loader);
            Object value = loadingGet(key);
            if (isMetricsRecording()) {
                recordL1Access(hit);
            }
            if (log.isDebugEnabled()) {
                log.debug("LoadingCache.get(key, callable) cache, cacheName={}, key={}, hit={}",
                        getCacheName(), key, value != null);
            }
            return (T) fromCacheValue(value);
        }
        boolean hit = isMetricsRecording() && this.guavaCache.getIfPresent(key) != null;
        // 同步加载：仅一个线程加载，其它线程阻塞（Guava的get(key, Callable)保证单飞）
        ValueLoadFunction valueLoadFunction = new ValueLoadFunction(
                getInstanceId(),
                getCacheType(),
                getCacheName(),
                null,
                getCacheSyncPolicy(),
                new LoadValueTask(getCacheName(), key, loader),
                isAllowNullValues(),
                nullValueCache);
        try {
            Object value = this.guavaCache.get(key, () -> valueLoadFunction.apply(key));
            if (isMetricsRecording()) {
                recordL1Access(hit);
            }
            if (log.isDebugEnabled()) {
                log.debug("Cache.get(key, callable) cache, cacheName={}, key={}, hit={}",
                        getCacheName(),
                        key,
                        value != null
                );
            }
            return (T) fromCacheValue(value);
        } catch (InvalidCacheLoadException e) {
            // 加载结果为null（不缓存），按未命中处理
            return null;
        } catch (ExecutionException | UncheckedExecutionException e) {
            throw unwrapLoadException(key, e);
        }
    }

    /**
     * 通过LoadingCache加载数据，统一处理Guava不允许null值带来的异常。
     */
    private Object loadingGet(Object key) {
        try {
            return ((LoadingCache<Object, Object>) this.guavaCache).get(key);
        } catch (InvalidCacheLoadException e) {
            // CacheLoader返回null（allowNullValues=false且数据缺失），按未命中处理
            return null;
        } catch (ExecutionException | UncheckedExecutionException e) {
            throw unwrapLoadException(key, e);
        }
    }

    /**
     * 将Guava包装的加载异常解包为框架运行时异常。
     */
    private RuntimeException unwrapLoadException(Object key, Exception e) {
        Throwable cause = e.getCause();
        if (cause instanceof RuntimeException) {
            return (RuntimeException) cause;
        }
        return new CacheException(getCacheName(),
                String.valueOf(key),
                "Guava cache load failed",
                cause != null ? cause : e
        );
    }

    /** 同步刷新单个key（仅LoadingCache生效）。 */
    @Override
    public void refresh(Object key) {
        if (isLoadingCache()) {
            // 确保该key已注册ValueLoaderTask（refresh触发的load()据此回源）。
            // 同一key的刷新单飞由Guava LoadingCache自身保证（在途加载不会重复触发）。
            if (getCacheLoader().getValueLoaderTask(key) == null) {
                getCacheLoader().addValueLoaderTask(key, null);
            }
            ((LoadingCache<Object, Object>) guavaCache).refresh(key);
        }
    }

    /** 刷新全部key。 */
    @Override
    public void refreshAll() {
        if (isLoadingCache()) {
            for (Object key : guavaCache.asMap().keySet()) {
                if (log.isDebugEnabled()) {
                    log.debug("refreshAll cache, cacheName={}, key={}", getCacheName(), key);
                }
                this.refresh(key);
            }
        }
    }

    /** 仅刷新指定key。 */
    @Override
    public void refreshExpiredCache(Object key) {
        if (isLoadingCache()) {
            if (log.isDebugEnabled()) {
                log.debug("refreshExpireCache, cacheName={}, key={}", getCacheName(), key);
            }
            // 通过LoadingCache.get(key)刷新过期缓存
            loadingGet(key);
        }
    }

    /** 扫描全部key并刷新过期项，带单次时间预算。 */
    @Override
    public void refreshAllExpiredCache() {
        if (!isLoadingCache()) {
            return;
        }
        if (null != nullValueCache) {
            log.debug("refreshAllExpireCache, cacheName={}, size={}, NullValueSize={}, stats={}",
                    getCacheName(),
                    guavaCache.size(),
                    nullValueCache.estimatedSize(),
                    guavaCache.stats()
            );
        } else {
            log.debug("refreshAllExpireCache, cacheName={}, size={}, stats={}",
                    getCacheName(),
                    guavaCache.size(),
                    guavaCache.stats()
            );
        }

        // 单次sweep的时间预算（同CaffeineCache，避免长期占用刷新调度线程）
        java.util.List<Object> keys = new java.util.ArrayList<>(guavaCache.asMap().keySet());
        long timeoutMillis = cacheConfig.getGuava().getRefreshSweepTimeoutMillis();
        long deadline = System.nanoTime() + TimeUnit.MILLISECONDS.toNanos(Math.max(0L, timeoutMillis));
        int processed = 0;
        for (Object key : keys) {
            if (timeoutMillis > 0 && System.nanoTime() > deadline) {
                break;
            }
            if (log.isDebugEnabled()) {
                log.debug("refreshAllExpireCache, cacheName={}, key={}", getCacheName(), key);
            }
            loadingGet(key);// 通过LoadingCache.get(key) 刷新过期缓存（未过期项为快速路径）
            processed++;
        }
        if (processed < keys.size()) {
            log.warn("refreshAllExpireCache sweep timed out, cacheName={}, processed={}/{}, timeoutMillis={}; "
                            + "remaining keys will be retried by the next refresh period",
                    getCacheName(), processed, keys.size(), timeoutMillis);
        }
    }

    /** 批量读：只查L1不触发加载；NullValue按需保留。 */
    @SuppressWarnings("unchecked")
    @Override
    public <K, V> Map<K, V> batchGet(Map<K, Object> keyMap, boolean returnNullValueKey) {
        // 命中列表
        Map<K, V> hitMap = new HashMap<>();
        keyMap.forEach((key, cacheKey) -> {
            // 仅获取，不触发load（与CaffeineCache.batchGet语义一致）
            Object value = this.guavaCache.getIfPresent(cacheKey);
            if (log.isDebugEnabled()) {
                log.debug("batchGet cache, cacheName={}, cacheKey={}, hit={}",
                        getCacheName(),
                        cacheKey,
                        value != null
                );
            }
            // value=null表示key不存在，不放入返回数据
            if (value == null) {
                return;
            }
            V warpValue = (V) fromCacheValue(value);
            if (warpValue != null) {
                hitMap.put(key, warpValue);
                return;
            }
            // value=NullValue且returnNullValueKey=true，放入返回数据（供上层过滤、防止穿透到下一层）
            if (returnNullValueKey) {
                hitMap.put(key, null);
            }
        });
        return hitMap;
    }

    // ---------- 原生缓存原子操作 ----------

    @Override
    protected void nativePut(Object key, Object storeValue) {
        guavaCache.put(key, storeValue);
    }

    /** 原生删除单个key。 */
    @Override
    protected void nativeInvalidate(Object key) {
        guavaCache.invalidate(key);
    }

    /** 原生清空。 */
    @Override
    protected void nativeInvalidateAll() {
        guavaCache.invalidateAll();
    }

    /** 原生条目数。 */
    @Override
    protected long nativeSize() {
        return guavaCache.size();
    }

    /** 原生是否包含key。 */
    @Override
    protected boolean nativeContainsKey(Object key) {
        return guavaCache.asMap().containsKey(key);
    }

    /** 原生key视图（live视图）。 */
    @Override
    protected Set<Object> nativeKeys() {
        return guavaCache.asMap().keySet();
    }

    /** 原生value集合。 */
    @Override
    protected Collection<Object> nativeValues() {
        return guavaCache.asMap().values();
    }
}
