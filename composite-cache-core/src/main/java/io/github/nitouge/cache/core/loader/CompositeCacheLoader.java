package io.github.nitouge.cache.core.loader;

import com.github.benmanes.caffeine.cache.Cache;
import com.github.benmanes.caffeine.cache.Caffeine;
import io.github.nitouge.cache.core.spi.CacheLoader;
import io.github.nitouge.cache.core.api.CacheSyncPolicy;
import io.github.nitouge.cache.core.api.L2Cache;
import io.github.nitouge.cache.core.loader.task.LoadValueTask;
import lombok.extern.slf4j.Slf4j;

import java.util.concurrent.Callable;

/**
 * 组合缓存加载器
 *
 * <p>主要目的是为了使用refreshAfterWrite策略的特性：
 * <ul>
 *   <li>仅加载数据的线程阻塞</li>
 *   <li>其他线程返回旧值（提高并发性能）</li>
 * </ul>
 *
 * <h3>核心功能</h3>
 * <ul>
 *   <li>管理ValueLoaderTask，为不同key维护对应的数据加载器</li>
 *   <li>使用Caffeine缓存管理ValueLoaderTask，防止内存溢出</li>
 *   <li>支持从L2缓存加载数据</li>
 *   <li>支持缓存同步策略</li>
 * </ul>
 *
 */
@Slf4j
public class CompositeCacheLoader implements CacheLoader<Object, Object> {

    /**
     * ValueLoaderTask缓存（key -> ValueLoaderTask）
     *
     * <p>用于保证并发场景下不同key能找到对应的数据加载器
     *
     * <p>使用Caffeine缓存的优势：
     * <ul>
     *   <li>基于大小的自动淘汰机制，防止内存溢出</li>
     *   <li>异步清理任务，不阻塞主线程</li>
     *   <li>支持移除监听器，方便调试</li>
     * </ul>
     *
     * <p>注意：极端情况下（大量不同key访问），清理任务可能堆积，
     * 导致缓存未及时清理。建议监控valueLoaderTaskCache的大小
     */
    private final Cache<Object, LoadValueTask> valueLoaderTaskCache;

    /** 本实例标识（随同步消息标明来源）。 */
    private final String instanceId;

    /** 缓存类型（如CAFFEINE），随同步消息带给对端。 */
    private final String cacheType;

    /** 缓存名。 */
    private final String cacheName;

    /** L2缓存引用，加载时读写；为null表示无L2。 */
    private L2Cache l2Cache;

    /** 同步策略，回源成功后按需广播；为null表示不广播。 */
    private CacheSyncPolicy<?> cacheSyncPolicy;

    /** 是否允许缓存空值（防穿透）。 */
    private boolean allowNullValues;

    /** NullValue簿记缓存（跟踪空值占位的有效期）。 */
    private Cache<Object, Integer> nullValueCache;

    /** 回源任务缓存的默认上限（未指定maxSize时使用）。 */
    private static final long DEFAULT_MAX_SIZE = 5000L;
    
    private CompositeCacheLoader(String instanceId, String cacheType, String cacheName, Long maxSize) {
        if (cacheName == null || cacheName.isEmpty()) {
            throw new IllegalArgumentException("cacheName cannot be null or empty");
        }
        
        this.instanceId = instanceId;
        this.cacheType = cacheType;
        this.cacheName = cacheName;
        
        long actualMaxSize = (maxSize != null && maxSize > 0) ? maxSize : DEFAULT_MAX_SIZE;
        
        valueLoaderTaskCache = Caffeine.newBuilder()
                .maximumSize(actualMaxSize)
                .removalListener((key, value, cause) -> {
                    log.debug("ValueLoader recycled: cacheName={}, cause={}, key={}", 
                            cacheName, cause, key);
                })
                .build();
                
        log.info("CompositeCacheLoader initialized: cacheName={}, maxSize={}", cacheName, actualMaxSize);
    }

    /**
     * create CacheLoader instance
     */
    public static CompositeCacheLoader newInstance(String instanceId, String cacheType, String cacheName, Long maxSize) {
        return new CompositeCacheLoader(instanceId, cacheType, cacheName, maxSize);
    }

    /** 注入L2缓存，供加载时读写远端层。 */
    @Override
    public void setL2Cache(L2Cache l2Cache) {
        this.l2Cache = l2Cache;
    }

    /** 注入同步策略，回源成功后可按需广播。 */
    @Override
    public void setCacheSyncPolicy(CacheSyncPolicy<?> cacheSyncPolicy) {
        this.cacheSyncPolicy = cacheSyncPolicy;
    }

    /** 是否允许缓存空值（防穿透）。 */
    @Override
    public void setAllowNullValues(boolean allowNullValues) {
        this.allowNullValues = allowNullValues;
    }

    /**
     * 注入NullValue簿记缓存（强类型）。
     *
     * <p>此前接口入参为 {@code Object} 且实现用 {@code instanceof} 静默兜底，类型/接线错误会被悄悄吞掉
     * （nullValueCache恒为null，防穿透簿记静默失效）。收紧为Caffeine Cache后，错误在编译期暴露。
     */
    @Override
    public void setNullValueCache(Cache<Object, Integer> nullValueCache) {
        this.nullValueCache = nullValueCache;
    }

    /**
     * 登记/补全某key的回源任务
     *
     * <p>已存在同key任务时不覆盖整个任务，仅在原任务<b>缺少</b> valueLoader且本次传入非空时补上callable，
     * 以保留任务上已有状态、避免重复构造
     */
    @Override
    public void addValueLoaderTask(Object key, Callable<?> callable) {
        if (key == null) {
            log.warn("Key is null, skip adding ValueLoaderTask");
            return;
        }
        
        LoadValueTask existingTask = valueLoaderTaskCache.getIfPresent(key);
        if (existingTask == null) {
            // 创建新的ValueLoaderTask
            LoadValueTask newTask = new LoadValueTask(cacheName, key, callable);
            valueLoaderTaskCache.put(key, newTask);
            log.debug("Added new ValueLoaderTask: cacheName={}, key={}", cacheName, key);
        } else {
            // 更新现有的ValueLoaderTask
            if (existingTask.getValueLoader() == null && callable != null) {
                existingTask.setValueLoader(callable);
                log.debug("Updated ValueLoaderTask with new callable: cacheName={}, key={}", cacheName, key);
            }
        }
    }

    /** 移除key对应的回源任务，避免任务缓存长期占用。 */
    @Override
    public void removeValueLoaderTask(Object key) {
        valueLoaderTaskCache.invalidate(key);
    }

    /**
     * 由Caffeine在refreshAfterWrite触发时回调
     *
     * <p>每次调用都新建一个 {@link ValueLoadFunction}，将回源(valueLoader)、L2读写、NullValue防穿透与缓存同步串起来执行；
     * 此处取出的valueLoader可能为 {@code null}（尚未登记），具体兜底由 {@link ValueLoadFunction} 处理
     */
    @Override
    public Object load(Object key) {
        if (key == null) {
            log.warn("Key is null, return null");
            return null;
        }
        
        try {
            LoadValueTask valueLoader = valueLoaderTaskCache.getIfPresent(key);
            ValueLoadFunction valueLoadFunction = new ValueLoadFunction(
                    instanceId, cacheType, cacheName,
                    l2Cache, cacheSyncPolicy, valueLoader,
                    allowNullValues, nullValueCache
            );
            
            return valueLoadFunction.apply(key);
        } catch (Exception e) {
            log.error("Failed to load cache data: cacheName={}, key={}", cacheName, key, e);
            throw e;
        }
    }

    /** 取出key对应的回源任务（不存在返回null）。 */
    @Override
    public LoadValueTask getValueLoaderTask(Object key) {
        return valueLoaderTaskCache.getIfPresent(key);
    }

}
