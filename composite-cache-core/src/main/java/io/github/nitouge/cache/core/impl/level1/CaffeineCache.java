package io.github.nitouge.cache.core.impl.level1;

import com.github.benmanes.caffeine.cache.Cache;
import com.github.benmanes.caffeine.cache.LoadingCache;
import io.github.nitouge.cache.core.spi.CacheLoader;
import io.github.nitouge.cache.core.api.CacheSyncPolicy;
import io.github.nitouge.cache.core.config.CacheConfig;
import io.github.nitouge.cache.core.consts.enums.CacheTypeEnum;
import io.github.nitouge.cache.core.impl.base.AbstractL1Cache;
import io.github.nitouge.cache.core.loader.ValueLoadFunction;
import io.github.nitouge.cache.core.loader.task.LoadValueTask;
import lombok.extern.slf4j.Slf4j;

import java.util.*;
import java.util.concurrent.Callable;
import java.util.concurrent.TimeUnit;

/**
 * Caffeine Cache（L1本地缓存实现）。
 *
 * <p>共用逻辑（NullValue簿记、过期刷新调度、写路径put/evict/clear、同步消息等）见父类 {@link AbstractL1Cache}；
 * 本类只实现Caffeine原生差异：读路径、刷新与一组原子操作。
 *
 */
@SuppressWarnings("unchecked")
@Slf4j
public class CaffeineCache extends AbstractL1Cache {

    /**
     * L1底层的Caffeine缓存实例
     */
    private final Cache<Object, Object> caffeineCache;

    public CaffeineCache(String cacheName,
                         CacheConfig cacheConfig,
                         CacheLoader<Object, Object> cacheLoader,
                         CacheSyncPolicy<?> cacheSyncPolicy,
                         Cache<Object, Object> caffeineCache) {
        super(cacheName, cacheConfig, cacheLoader, cacheSyncPolicy);
        this.caffeineCache = caffeineCache;
        // 原生缓存字段已就绪后再做共用初始化（NullValue簿记 + 刷新调度）
        init(cacheConfig.getCaffeine());
    }

    /** 缓存类型标识：CAFFEINE。 */
    @Override
    public String getCacheType() {
        return CacheTypeEnum.CAFFEINE.name();
    }

    /** 返回原生Caffeine缓存对象。 */
    @Override
    public Cache<Object, Object> getActualCache() {
        return this.caffeineCache;
    }

    /** 是否为LoadingCache模式（原生缓存是LoadingCache且注入了加载器）。 */
    @Override
    public boolean isLoadingCache() {
        return this.caffeineCache instanceof LoadingCache && null != getCacheLoader();
    }

    /** 读：LoadingCache会走加载器；manual模式等价getIfPresent。 */
    @SuppressWarnings("unchecked")
    @Override
    public Object get(Object key) {
        if (isLoadingCache()) {
            // refreshAfterWrite策略下只阻塞加载线程，其它线程返回旧值（异步加载则全部返回旧值）
            Object value = ((LoadingCache) this.caffeineCache).get(key);
            if (log.isDebugEnabled()) {
                log.debug("LoadingCache.get cache, cacheName={}, key={}, hit={}", getCacheName(), key, value != null);
            }
            return fromCacheValue(value);
        }
        return fromCacheValue(this.caffeineCache.getIfPresent(key));
    }

    /** 只读探测，不触发加载；顺带记录L1命中统计。 */
    @Override
    public Object getIfPresent(Object key) {
        Object raw = this.caffeineCache.getIfPresent(key);
        recordL1Access(raw != null); // L1-only部署的命中/未命中统计（NoOp时无开销）
        return fromCacheValue(raw);
    }

    /** 未命中时用valueLoader加载并回填（同一key单飞）。 */
    @SuppressWarnings("unchecked")
    @Override
    public <T> T get(Object key, Callable<T> callable) {
        // L1-only部署时cache.load埋点（组合层已在CompositeCache包了同语义埋点，避免重复）
        Callable<T> loader = wrapWithLoadMetrics(callable);
        if (isLoadingCache()) {
            // 仅在L1-only注入了真实记录器时才预探命中（避免组合层下的多余探测）
            boolean hit = isMetricsRecording() && this.caffeineCache.getIfPresent(key) != null;
            // 将Callable设置到自定义CacheLoader，以便load()中执行业务方法加载数据
            getCacheLoader().addValueLoaderTask(key, loader);
            Object value = ((LoadingCache) this.caffeineCache).get(key);
            if (isMetricsRecording()) {
                recordL1Access(hit);
            }
            if (log.isDebugEnabled()) {
                log.debug("LoadingCache.get(key, callable) cache, cacheName={}, key={}, hit={}", getCacheName(), key, value != null);
            }
            return (T) fromCacheValue(value);
        }
        boolean hit = isMetricsRecording() && this.caffeineCache.getIfPresent(key) != null;

        // 同步加载：仅一个线程加载，其它线程阻塞（Caffeine get(key, Function) 保证单飞）
        Object value = this.caffeineCache.get(
                key,
                new ValueLoadFunction(getInstanceId(),
                        getCacheType(),
                        getCacheName(),
                        null,
                        getCacheSyncPolicy(),
                        new LoadValueTask(getCacheName(), key, loader),
                        isAllowNullValues(),
                        nullValueCache)
        );

        if (isMetricsRecording()) {
            recordL1Access(hit);
        }
        if (log.isDebugEnabled()) {
            log.debug("Cache.get(key, callable) cache, cacheName={}, key={}, hit={}", getCacheName(), key, value != null);
        }
        return (T) fromCacheValue(value);
    }

    /** 同步刷新单个key（仅LoadingCache生效）。 */
    @SuppressWarnings("unchecked")
    @Override
    public void refresh(Object key) {
        if (isLoadingCache()) {
            // 确保该key已注册ValueLoaderTask（refresh触发的load()据此回源）。
            // 同一key的刷新单飞由Caffeine LoadingCache自身保证（在途刷新不会重复触发）。
            if (getCacheLoader().getValueLoaderTask(key) == null) {
                getCacheLoader().addValueLoaderTask(key, null);
            }
            ((LoadingCache) caffeineCache).refresh(key);
        }
    }

    /** 刷新全部key。 */
    @Override
    public void refreshAll() {
        if (isLoadingCache()) {
            LoadingCache loadingCache = (LoadingCache) caffeineCache;
            for (Object key : loadingCache.asMap().keySet()) {
                if (log.isDebugEnabled()) {
                    log.debug("refreshAll cache, cacheName={}, key={}", getCacheName(), key);
                }
                this.refresh(key);
            }
        }
    }

    /** 仅刷新指定key（未过期时LoadingCache走快速路径）。 */
    @SuppressWarnings("unchecked")
    @Override
    public void refreshExpiredCache(Object key) {
        if (isLoadingCache()) {
            if (log.isDebugEnabled()) {
                log.debug("refreshExpireCache, cacheName={}, key={}", getCacheName(), key);
            }
            // 通过LoadingCache.get(key)刷新过期缓存
            ((LoadingCache) caffeineCache).get(key);
        }
    }

    /** 扫描全部key并刷新过期项，带单次时间预算。 */
    @Override
    public void refreshAllExpiredCache() {
        if (!isLoadingCache()) {
            return;
        }
        LoadingCache<Object, Object> loadingCache = (LoadingCache<Object, Object>) caffeineCache;
        if (null != nullValueCache) {
            log.debug("refreshAllExpireCache, cacheName={}, size={}, NullValueSize={}, stats={}",
                    getCacheName(),
                    loadingCache.estimatedSize(),
                    nullValueCache.estimatedSize(),
                    loadingCache.stats()
            );
        } else {
            log.debug("refreshAllExpireCache, cacheName={}, size={}, stats={}",
                    getCacheName(),
                    loadingCache.estimatedSize(),
                    loadingCache.stats()
            );
        }

        // 单次sweep的时间预算：本方法在刷新调度线程上同步执行，大量key同时过期且回源慢时
        // 会长期占用调度线程、造成后续刷新积压；超预算即停止本轮，剩余key由下次周期任务继续。
        List<Object> keys = new ArrayList<>(loadingCache.asMap().keySet());
        long timeoutMillis = cacheConfig.getCaffeine().getRefreshSweepTimeoutMillis();
        long deadline = System.nanoTime() + TimeUnit.MILLISECONDS.toNanos(Math.max(0L, timeoutMillis));
        int processed = 0;
        for (Object key : keys) {
            if (timeoutMillis > 0 && System.nanoTime() > deadline) {
                break;
            }
            if (log.isDebugEnabled()) {
                log.debug("refreshAllExpireCache, cacheName={}, key={}", getCacheName(), key);
            }
            loadingCache.get(key); // 通过LoadingCache.get(key)刷新过期缓存（未过期项为快速路径）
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
            // 仅获取，不触发load
            Object value = this.caffeineCache.getIfPresent(cacheKey);
            if (log.isDebugEnabled()) {
                log.debug("batchGet cache, cacheName={}, cacheKey={}, hit={}", getCacheName(), cacheKey, value != null);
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
        caffeineCache.put(key, storeValue);
    }

    /** 原生删除单个key。 */
    @Override
    protected void nativeInvalidate(Object key) {
        caffeineCache.invalidate(key);
    }

    /** 原生清空。 */
    @Override
    protected void nativeInvalidateAll() {
        caffeineCache.invalidateAll();
    }

    /** 原生条目数。 */
    @Override
    protected long nativeSize() {
        return caffeineCache.asMap().size();
    }

    /** 原生是否包含key。 */
    @Override
    protected boolean nativeContainsKey(Object key) {
        return caffeineCache.asMap().containsKey(key);
    }

    /** 原生key视图（live视图）。 */
    @Override
    protected Set<Object> nativeKeys() {
        return caffeineCache.asMap().keySet();
    }

    /** 原生value集合。 */
    @Override
    protected Collection<Object> nativeValues() {
        return caffeineCache.asMap().values();
    }
}
