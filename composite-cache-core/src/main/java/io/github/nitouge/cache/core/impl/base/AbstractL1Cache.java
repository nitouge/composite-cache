package io.github.nitouge.cache.core.impl.base;

import com.github.benmanes.caffeine.cache.Cache;
import com.github.benmanes.caffeine.cache.Caffeine;
import io.github.nitouge.cache.core.spi.CacheLoader;
import io.github.nitouge.cache.core.api.CacheSyncPolicy;
import io.github.nitouge.cache.core.api.L1Cache;
import io.github.nitouge.cache.core.config.CacheConfig;
import io.github.nitouge.cache.core.consts.enums.CacheSyncTypeEnum;
import io.github.nitouge.cache.core.impl.level1.CaffeineCache;
import io.github.nitouge.cache.core.impl.level1.GuavaCache;
import io.github.nitouge.cache.core.metrics.CacheMetricsRecorder;
import io.github.nitouge.cache.core.metrics.NoOpCacheMetricsRecorder;
import io.github.nitouge.cache.core.schedule.ExpiredCacheRefreshSupport;
import io.github.nitouge.cache.core.schedule.NullValueClearTask;
import io.github.nitouge.cache.core.schedule.NullValueClearSupport;
import io.github.nitouge.cache.core.schedule.ExpiredCacheRefreshTask;
import io.github.nitouge.cache.core.sync.listener.CacheSyncMessage;
import io.github.nitouge.cache.core.pool.MdcForkJoinPool;
import io.github.nitouge.cache.core.wrapper.NullValueWrapper;
import lombok.extern.slf4j.Slf4j;

import java.util.ArrayList;
import java.util.Collection;
import java.util.Collections;
import java.util.List;
import java.util.Set;
import java.util.concurrent.Callable;
import java.util.concurrent.ScheduledFuture;
import java.util.concurrent.TimeUnit;

/**
 * L1（本地缓存）抽象基类。
 *
 * <p>抽取 {@link CaffeineCache} / {@link GuavaCache} 共用逻辑，消除两者间的重复：
 * <ul>
 *   <li>构造期初始化：NullValue防穿透簿记缓存 + 过期刷新调度（{@link #init}）</li>
 *   <li>写路径：{@link #put}/{@link #evict}/{@link #clear}/{@link #invalidateCache}</li>
 *   <li>其它：{@link #isExists}/{@link #size}/{@link #keys}/{@link #values} 与同步消息构造</li>
 * </ul>
 *
 * <p>子类只需实现"原生缓存"差异点：一组原子操作（{@code nativePut/nativeInvalidate/...}）、
 * 读路径（{@code get/get(key,callable)/batchGet}）、刷新与 {@code isLoadingCache}。
 *
 */
@Slf4j
public abstract class AbstractL1Cache extends AbstractAdaptingCache implements L1Cache {

    /** 缓存加载器（loading模式异步加载；manual模式为null）。 */
    protected final CacheLoader<Object, Object> cacheLoader;

    /** 缓存同步策略（跨节点L1失效广播；可为null）。 */
    protected final CacheSyncPolicy<?> cacheSyncPolicy;

    /** 记录NullValue的key，用于控制其有效期（内部簿记，统一复用Caffeine以保证两种L1实现语义一致）。 */
    protected Cache<Object, Integer> nullValueCache;

    /**
     * 过期刷新周期任务的句柄。
     *
     * <p>必须保存：任务由进程级共享调度器持有，并对本缓存实例形成强引用；动态缓存（按cacheName懒加载）
     * 场景下若不保存句柄则无法取消，任务与其引用的缓存对象永远不会被回收。
     */
    private volatile ScheduledFuture<?> refreshFuture;

    /**
     * NullValue清理周期任务的句柄（理由同 {@link #refreshFuture}）。
     */
    private volatile ScheduledFuture<?> nullValueClearFuture;

    /**
     * NullValue簿记缓存的异步维护线程池（Caffeine的removalListener等回调用）。
     * <p><b>全局共享单例 + 守护线程</b>：避免按cacheName各自 {@code new MdcForkJoinPool(...)}（且从不shutdown、
     * 旧实现还是非守护线程）造成线程/池泄漏——多缓存名场景会累积非守护线程甚至阻止JVM退出。
     */
    private static final java.util.concurrent.Executor NULL_VALUE_MAINTENANCE_EXECUTOR = MdcForkJoinPool.sharedPool();

    /**
     * 指标记录器：<b>仅在L1-only（独立L1、无组合层）部署</b>时由CacheManager注入并记录命中/未命中；
     * 作为CompositeCache的内层L1时保持NoOp，避免与组合层重复计数。默认NoOp。
     */
    private CacheMetricsRecorder metricsRecorder = NoOpCacheMetricsRecorder.INSTANCE;

    /** 注入指标记录器（仅L1-only部署时由CacheManager调用）。 */
    public void setMetricsRecorder(CacheMetricsRecorder metricsRecorder) {
        if (metricsRecorder != null) {
            this.metricsRecorder = metricsRecorder;
        }
    }

    /** 是否已注入真实记录器（用于在热路径上避免为统计做多余探测）。 */
    protected boolean isMetricsRecording() {
        return metricsRecorder != NoOpCacheMetricsRecorder.INSTANCE;
    }

    /** 记录一次L1访问：hit=true记L1命中，否则记未命中（NoOp时无开销）。 */
    protected void recordL1Access(boolean hit) {
        if (hit) {
            metricsRecorder.recordHit(getCacheName(), "L1");
        } else {
            metricsRecorder.recordMiss(getCacheName());
        }
    }

    /**
     * L1-only部署时给回源加载器补 {@code cache.load} 埋点（耗时/成败）。
     *
     * <p>仅当本缓存注入了真实recorder（L1-only模式）时才包装：作为CompositeCache内层L1时
     * 组合层已在 {@code CompositeCache} 包了同语义埋点，这里再包会重复计数。
     */
    protected <T> Callable<T> wrapWithLoadMetrics(Callable<T> callable) {
        if (callable == null || !isMetricsRecording()) {
            return callable;
        }
        return () -> {
            long loadStart = System.nanoTime();
            boolean success = false;
            try {
                T loaded = callable.call();
                success = true;
                return loaded;
            } finally {
                metricsRecorder.recordLoad(getCacheName(),
                        System.nanoTime() - loadStart, TimeUnit.NANOSECONDS, success);
            }
        };
    }

    protected AbstractL1Cache(String cacheName, CacheConfig cacheConfig,
                              CacheLoader<Object, Object> cacheLoader, CacheSyncPolicy<?> cacheSyncPolicy) {
        super(cacheName, cacheConfig);
        this.cacheLoader = cacheLoader;
        this.cacheSyncPolicy = cacheSyncPolicy;
    }

    /**
     * 共用初始化：过期刷新调度 + NullValue簿记缓存与清理任务。
     *
     * <p><b>必须由子类在构造函数末尾调用</b>——此时原生缓存字段已就绪，removalListener内的
     * {@link #nativeInvalidate} 才安全（removalListener只在淘汰时异步触发，远晚于构造）。
     */
    protected final void init(CacheConfig.AbstractL1Config l1Config) {
        if (!l1Config.isManualCache() && l1Config.isAutoRefreshExpireCache()) {
            this.refreshFuture = ExpiredCacheRefreshSupport
                    .getInstance(l1Config.getRefreshThreadPoolSize())
                    .scheduleWithFixedDelay(
                            new ExpiredCacheRefreshTask(this),
                            5,
                            l1Config.getRefreshPeriod(),
                            TimeUnit.SECONDS
                    );
        }
        if (this.isAllowNullValues()) {
            this.nullValueCache = Caffeine.newBuilder()
                    // 复用共享守护线程池（见NULL_VALUE_MAINTENANCE_EXECUTOR），避免每个缓存名各new 一个永不shutdown的池
                    .executor(NULL_VALUE_MAINTENANCE_EXECUTOR)
                    .expireAfterWrite(getNullValueExpireTimeSeconds(), TimeUnit.SECONDS)
                    .maximumSize(cacheConfig.getNullValueMaxSize())
                    .removalListener((key, value, cause) -> {
                        log.debug("[NullValueCache] remove NullValue, removalCause={}, cacheName={}, key={}", cause, getCacheName(), key);
                        if (null != key) {
                            nativeInvalidate(key);
                            if (null != cacheSyncPolicy) {
                                cacheSyncPolicy.publish(createSyncMessage(key, CacheSyncTypeEnum.EVICT, "RemoveNullValue"));
                            }
                        }
                    })
                    .build();
            // manual模式cacheLoader为null，无需交给加载器
            if (null != cacheLoader) {
                cacheLoader.setNullValueCache(this.nullValueCache);
            }
            this.nullValueClearFuture = NullValueClearSupport.getInstance().scheduleWithFixedDelay(
                    new NullValueClearTask(getCacheName(), this.nullValueCache), 5,
                    cacheConfig.getNullValueClearPeriodSeconds(), TimeUnit.SECONDS);
            log.info("NullValueCache初始化成功, cacheName={}, expireTime={}s, maxSize={}, clearPeriodSeconds={}s",
                    getCacheName(), getNullValueExpireTimeSeconds(), cacheConfig.getNullValueMaxSize(), cacheConfig.getNullValueClearPeriodSeconds());
        }
    }

    /** 回源加载器（manual模式为null）。 */
    @Override
    public CacheLoader<Object, Object> getCacheLoader() {
        return this.cacheLoader;
    }

    /** 跨节点同步策略（未配置时为null）。 */
    @Override
    public CacheSyncPolicy<?> getCacheSyncPolicy() {
        return this.cacheSyncPolicy;
    }

    /** 写L1并广播REFRESH；允许空值时登记NullValue簿记。 */
    @Override
    public void put(Object key, Object value) {
        if (!isAllowNullValues() && value == null) {
            nativeInvalidate(key);
            return;
        }
        nativePut(key, toCacheValue(value));
        if (log.isDebugEnabled()) {
            log.debug("put cache, cacheName={}, cacheSize={}, key={}", getCacheName(), nativeSize(), key);
        }
        // 允许null值且值为空，则记录到nullValueCache，用于淘汰NullValue
        if (isAllowNullValues() && (value == null || value instanceof NullValueWrapper)) {
            if (null != nullValueCache) {
                nullValueCache.put(key, 1);
            }
        }
        if (null != cacheSyncPolicy) {
            cacheSyncPolicy.publish(createSyncMessage(key, CacheSyncTypeEnum.REFRESH, "put"));
        }
    }

    /** 删L1并广播EVICT，同时清理NullValue簿记。 */
    @Override
    public void evict(Object key) {
        log.debug("evict cache, cacheName={}, key={}", getCacheName(), key);
        nativeInvalidate(key);
        if (null != nullValueCache) {
            nullValueCache.invalidate(key);
        }
        if (null != cacheSyncPolicy) {
            cacheSyncPolicy.publish(createSyncMessage(key, CacheSyncTypeEnum.EVICT, "evict"));
        }
    }

    /** 清空L1并广播CLEAR。 */
    @Override
    public void clear() {
        if (log.isDebugEnabled()) {
            log.debug("clear cache, cacheName={}, deleteCount={}", getCacheName(), nativeSize());
        }
        nativeInvalidateAll();
        if (null != nullValueCache) {
            nullValueCache.invalidateAll();
        }
        if (null != cacheSyncPolicy) {
            cacheSyncPolicy.publish(createSyncMessage(null, CacheSyncTypeEnum.CLEAR, "clear"));
        }
    }

    /** 只删本地L1、不广播（供远端失效消息处理用）。 */
    @Override
    public void invalidateCache(Object key) {
        if (null == key) {
            nativeInvalidateAll();
            if (null != nullValueCache) {
                nullValueCache.invalidateAll();
            }
        } else {
            nativeInvalidate(key);
            if (null != nullValueCache) {
                nullValueCache.invalidate(key);
            }
        }
    }

    /** key是否存在（含NullValue占位）。 */
    @Override
    public boolean isExists(Object key) {
        boolean exist = nativeContainsKey(key);
        if (log.isDebugEnabled()) {
            log.debug("key is exists, cacheName={}, key={}, rslt={}", getCacheName(), key, exist);
        }
        return exist;
    }

    /** 当前L1条目数。 */
    @Override
    public long size() {
        return nativeSize();
    }

    /**
     * 返回L1全部key的<b>只读</b>视图。
     *
     * <p>底层 {@link #nativeKeys()} 是缓存的live视图，直接外泄会让调用方 {@code remove()/clear()}绕过
     * NullValue簿记与跨节点同步广播、误删L1条目；故包一层unmodifiable防止外部改动回写底层缓存。
     */
    @Override
    public Set<Object> keys() {
        return Collections.unmodifiableSet(nativeKeys());
    }

    /**
     * 返回L1全部value的<b>只读快照</b>，其中NullValue占位已按 {@link #fromCacheValue(Object)} 解包为
     * {@code null}，与 {@link #get(Object)} / {@link #getIfPresent(Object)} 的语义保持一致
     * （避免向外暴露 {@code _NULL_} 物理标记物）。
     */
    @Override
    public Collection<Object> values() {
        Collection<Object> raw = nativeValues();
        List<Object> unwrapped = new ArrayList<>(raw.size());
        for (Object value : raw) {
            unwrapped.add(fromCacheValue(value));
        }
        return Collections.unmodifiableList(unwrapped);
    }

    /**
     * 取消本L1缓存注册的周期任务（过期刷新 / NullValue清理），幂等。
     *
     * <p>取消后调度器已设置removeOnCancelPolicy，任务会立即从队列移除，其对缓存实例的强引用随之释放。
     */
    @Override
    public void close() {
        cancelFuture(this.refreshFuture);
        cancelFuture(this.nullValueClearFuture);
        this.refreshFuture = null;
        this.nullValueClearFuture = null;
        if (log.isDebugEnabled()) {
            log.debug("L1 cache background tasks released, cacheName={}", getCacheName());
        }
    }

    /** 取消周期任务（null安全，幂等）。 */
    private static void cancelFuture(ScheduledFuture<?> future) {
        if (future != null) {
            future.cancel(false);
        }
    }

    /**
     * 构造L1同步消息（跨节点广播用）。
     *
     * <p>{@code action} 只是动作标签（put/evict/clear/RemoveNullValue），desc 会由
     * {@link CacheSyncMessage#describe(String, String, Object)} 补齐缓存名与 key，
     * 例如 {@code evict(cacheName=user, key=1)}，避免日志里只有 "evict" 这种缺少上下文的描述。
     */
    protected CacheSyncMessage createSyncMessage(Object key, CacheSyncTypeEnum cacheSyncTypeEnum, String action) {
        return new CacheSyncMessage()
                .setMsgSrc(getInstanceId())
                .setCacheType(getCacheType())
                .setCacheName(getCacheName())
                .setKey(key)
                .setCacheSyncType(cacheSyncTypeEnum)
                .setMsgDesc(CacheSyncMessage.describe(action, getCacheName(), key));
    }

    // ---------- 原生缓存原子操作（由具体实现提供）----------

    protected abstract void nativePut(Object key, Object storeValue);

    /** 原生删除单个key（子类实现）。 */
    protected abstract void nativeInvalidate(Object key);

    /** 原生清空（子类实现）。 */
    protected abstract void nativeInvalidateAll();

    /** 原生条目数（子类实现）。 */
    protected abstract long nativeSize();

    /** 原生是否包含key（子类实现）。 */
    protected abstract boolean nativeContainsKey(Object key);

    /** 原生key视图（live视图，外泄前需包装）。 */
    protected abstract Set<Object> nativeKeys();

    /** 原生value集合。 */
    protected abstract Collection<Object> nativeValues();
}
