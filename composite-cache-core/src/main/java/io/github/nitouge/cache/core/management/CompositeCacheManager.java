package io.github.nitouge.cache.core.management;

import io.github.nitouge.cache.core.api.Cache;
import io.github.nitouge.cache.core.api.CacheManager;
import io.github.nitouge.cache.core.api.CacheProvider;
import io.github.nitouge.cache.core.api.CacheSyncPolicy;
import io.github.nitouge.cache.core.api.L1Cache;
import io.github.nitouge.cache.core.config.CacheConfig;
import io.github.nitouge.cache.core.config.setting.CacheSetting;
import io.github.nitouge.cache.core.consistency.CacheDeleteCompensation;
import io.github.nitouge.cache.core.impl.base.AbstractL1Cache;
import io.github.nitouge.cache.core.impl.CompositeCache;
import io.github.nitouge.cache.core.impl.level2.RedissonRBucketCache;
import io.github.nitouge.cache.core.provider.CacheProviderHolder;
import io.github.nitouge.cache.core.schedule.ExpiredCacheRefreshSupport;
import io.github.nitouge.cache.core.schedule.NullValueClearSupport;
import io.github.nitouge.cache.core.support.penetration.CacheBloomFilter;
import io.github.nitouge.cache.core.metrics.CacheMetricsRecorder;
import io.github.nitouge.cache.core.sync.EnhancedRedisCacheSyncPolicy;
import io.github.nitouge.cache.core.sync.RedisCacheSyncPolicy;
import io.github.nitouge.cache.core.sync.listener.CacheMessageListener;
import lombok.Setter;
import lombok.extern.slf4j.Slf4j;
import org.redisson.api.RedissonClient;
import org.springframework.beans.factory.DisposableBean;
import org.springframework.beans.factory.InitializingBean;

import java.util.Collection;
import java.util.Collections;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;

/**
 * 中央缓存管理器：按cacheName懒加载式动态创建并缓存各 {@link Cache} 实例，
 * 并为新建缓存按其实际类型注入metrics记录器、一致性（延迟双删调度 + 删除补偿）与布隆过滤器等可选组件。
 *
 * <p>实现 {@link InitializingBean} 在初始化时启动L1的同步策略（注册RTopic监听 + 可能的补偿线程），
 * 实现 {@link DisposableBean} 在销毁时关闭这些后台资源，避免上下文关闭/重建时监听器与线程泄漏。
 *
 * <p>线程安全：缓存容器是并发Map，同一cacheName的创建由 {@code computeIfAbsent} 串行化；
 * 创建后的 {@link Cache} 实例本身线程安全，可被任意线程共享使用。
 *
 */
@Slf4j
public class CompositeCacheManager implements CacheManager, InitializingBean, DisposableBean {

    /**
     * 缓存实例容器：{@code cacheName -> Cache}。
     *
     * <p>并发安全；{@link #getMissingCache} 通过 {@link ConcurrentHashMap#computeIfAbsent} 保证同一
     * cacheName只会被创建一次——并发首次访问时不会重复构建，也不会出现"两个实例并存、其中一个被覆盖丢失"。
     *
     * <p>初始容量32：注意这里的参数是"预期条目数"，不是表大小——ConcurrentHashMap会按
     * {@code tableSizeFor(32 + (32 >>> 1) + 1)} 预分配表容量64，配合0.75装载因子，
     * 前47个cacheName不会触发扩容、第48个才翻倍到128（实测sizeCtl=48）。
     * 按业务领域拆分的微服务通常有十几个到几十个cacheName，32足够覆盖；
     * 表数组在首次put时才分配（64个槽位约256B），对单机小服务也几乎无额外开销。
     */
    private final Map<String, Cache> cacheContainer = new ConcurrentHashMap<>(32);

    /**
     * 全局缓存配置（只读）：instanceId、cacheMode、同步策略、降级/一致性等运行期参数都从这里取。
     */
    private final CacheConfig cacheConfig;

    /**
     * L1/L2 provider与同步策略的一次性装配结果（见 {@link CacheProviderHolder}），
     * 缓存实例的真正创建都委托给它。
     */
    private final CacheProviderHolder cacheProviderHolder;

    /**
     * L2（Redis）客户端；仅L1模式或未提供RedissonClient时为 {@code null}。
     */
    private final RedissonClient redissonClient;

    /**
     * 统一指标记录器（可选）：新建缓存时按类型注入；为 {@code null} 时不记录指标，缓存本身照常工作。
     */
    @Setter
    private CacheMetricsRecorder metricsRecorder;

    /**
     * 一致性调度器（用于延迟双删，可选）
     */
    @Setter
    private ScheduledExecutorService consistencyScheduler;

    /**
     * 删除失败补偿器（可选）
     */
    @Setter
    private CacheDeleteCompensation deleteCompensation;

    /**
     * 布隆过滤器（可选）：防穿透前置拦截
     */
    @Setter
    private CacheBloomFilter bloomFilter;

    /**
     * afterPropertiesSet中实际启动的同步策略（注册了RTopic监听 + 可能的补偿调度线程）。
     * 持有引用以便在destroy()时关闭，避免上下文关闭/重建时监听器与线程泄漏。
     */
    private CacheSyncPolicy<?> startedSyncPolicy;

    /**
     * 进程内活跃的本类实例数量。
     *
     * <p>过期刷新 / NullValue清理用的是<b>进程级共享调度器</b>（{@code ExpiredCacheRefreshSupport} /
     * {@code NullValueClearSupport}），其 {@code shutdown()} 会永久停掉调度器（且已提交的周期任务被取消、
     * 不会自动重建）。若任一实例销毁就无条件停掉共享调度器，其它仍存活的管理器（父子容器、
     * 上下文refresh、同JVM多Spring上下文）下的缓存会<b>静默失去</b>过期刷新与空值清理能力。
     * 故仅在"最后一个"管理器销毁时才停。
     */
    private static final AtomicInteger ACTIVE_MANAGERS = new AtomicInteger(0);

    /** destroy()幂等标记：避免重复调用把引用计数减成负数、提前停掉共享调度器。 */
    private final AtomicBoolean destroyed = new AtomicBoolean(false);

    /**
     * 创建管理器并完成一次性装配：解析cacheMode、构建L1/L2 provider与跨节点同步策略
     * （装配细节见 {@link CacheProviderHolder}）。
     *
     * <p>构造期<b>不创建任何 {@link Cache} 实例</b>，只准备工厂；缓存按cacheName在首次访问时懒加载创建，
     * 因此本类的构造开销与业务缓存数量无关。
     *
     * @param cacheConfig    全局缓存配置，不能为 {@code null}；其中instanceId用于过滤本实例广播的同步消息
     * @param redissonClient L2（Redis）客户端；为 {@code null} 时按配置降级为仅L1
     */
    public CompositeCacheManager(CacheConfig cacheConfig, RedissonClient redissonClient) {
        this.cacheConfig = cacheConfig;
        this.redissonClient = redissonClient;
        this.cacheProviderHolder = CacheProviderHolder.init(cacheConfig, redissonClient);
        ACTIVE_MANAGERS.incrementAndGet();
    }

    /**
     * 按需获取缓存：命中容器直接返回；未命中时，仅在配置开启 {@link CacheConfig#isDynamic() dynamic}
     * 且提供了cacheSetting的情况下，原子地创建新缓存并按其实际类型注入可选组件后缓存返回，否则返回 {@code null}。
     */
    @Override
    public Cache getMissingCache(String cacheName, CacheSetting cacheSetting) {
        Cache cache = cacheContainer.get(cacheName);
        if (cache != null) {
            return cache;
        }
        if (cacheSetting == null || !cacheConfig.isDynamic()) {
            return null;
        }
        return cacheContainer.computeIfAbsent(cacheName, name -> {
            Cache newCache = cacheProviderHolder.getCache(name, cacheSetting);
            if (newCache instanceof CompositeCache) {
                CompositeCache compositeCache = (CompositeCache) newCache;
                if (metricsRecorder != null) {
                    compositeCache.setMetricsRecorder(metricsRecorder);
                    // 同步注入L2：LoadingCache模式下加载器下沉到L2，由L2记录L2命中/回源未命中
                    if (compositeCache.getL2Cache() instanceof RedissonRBucketCache) {
                        ((RedissonRBucketCache) compositeCache.getL2Cache()).setMetricsRecorder(metricsRecorder);
                    }
                }
                if (consistencyScheduler != null) {
                    compositeCache.setConsistencyScheduler(consistencyScheduler);
                }
                if (deleteCompensation != null) {
                    compositeCache.setDeleteCompensation(deleteCompensation);
                }
                if (bloomFilter != null) {
                    compositeCache.setBloomFilter(bloomFilter);
                }
            } else if (newCache instanceof RedissonRBucketCache) {
                // L2-only模式：缓存本身即L2，由其记录L2命中/回源未命中
                if (metricsRecorder != null) {
                    ((RedissonRBucketCache) newCache).setMetricsRecorder(metricsRecorder);
                    // L2-only场景下由其自身记录cache.load（组合层不存在，不会重复计数）
                    ((RedissonRBucketCache) newCache).setRecordLoadMetrics(true);
                }
            } else if (newCache instanceof AbstractL1Cache) {
                // L1-only模式：独立L1缓存（无组合层），由其自身记录命中/未命中
                if (metricsRecorder != null) {
                    ((AbstractL1Cache) newCache).setMetricsRecorder(metricsRecorder);
                }
            }
            return newCache;
        });
    }

    /**
     * 返回当前已创建缓存的名称集合（只读视图，会随容器变化）。
     */
    @Override
    public Collection<String> getCacheNames() {
        return Collections.unmodifiableCollection(cacheContainer.keySet());
    }

    /**
     * 启动L1 provider上的同步策略：注入全局配置与本机消息监听器（携带instanceId以忽略自身广播），
     * 对策略注入Redisson客户端，随后 {@code run()} 启动并记录引用以便 {@link #destroy()} 关闭。
     */
    @SuppressWarnings("unchecked")
    @Override
    public void afterPropertiesSet() {
        CacheProvider<?, ?> l1CacheProvider = cacheProviderHolder.getL1CacheProvider();
        if (l1CacheProvider != null) {
            CacheSyncPolicy<?> cacheSyncPolicy = l1CacheProvider.getCacheSyncPolicy();
            if (cacheSyncPolicy != null) {
                cacheSyncPolicy.setCacheConfig(cacheConfig);
                cacheSyncPolicy.setCacheMessageListener(new CacheMessageListener(cacheConfig.getInstanceId(), this));
                if (cacheSyncPolicy instanceof RedisCacheSyncPolicy
                        || cacheSyncPolicy instanceof EnhancedRedisCacheSyncPolicy) {
                    ((CacheSyncPolicy<RedissonClient>) cacheSyncPolicy).setActualClient(redissonClient);
                }
                cacheSyncPolicy.run();
                this.startedSyncPolicy = cacheSyncPolicy;
            }
        }
    }

    /**
     * 关闭由本管理器启动的后台资源：同步策略（RTopic监听 + 补偿线程）与延迟双删调度器。
     * <p>由Spring在销毁Bean时自动调用，避免上下文关闭/刷新时监听器与线程泄漏。
     *
     * <p>进程级共享的刷新/空值清理调度器只在<b>最后一个</b>管理器销毁时关闭（见 {@code ACTIVE_MANAGERS}），
     * 避免拖垮同JVM内其它仍存活的管理器。
     */
    @Override
    public void destroy() {
        if (!destroyed.compareAndSet(false, true)) {
            return;
        }
        // 先取消每个缓存注册的周期任务（过期刷新 / NullValue清理）：动态缓存场景下这些任务由进程级
        // 共享调度器持有并强引用缓存实例，不取消则任务与其引用的缓存对象永远不会被回收。
        for (Cache cache : cacheContainer.values()) {
            closeCacheQuietly(cache);
        }
        if (startedSyncPolicy != null) {
            try {
                startedSyncPolicy.close();
            } catch (Exception e) {
                log.warn("Failed to close cache sync policy on shutdown", e);
            }
        }
        if (consistencyScheduler != null) {
            consistencyScheduler.shutdownNow();
        }
        // 最后一个管理器销毁时才停掉共享调度器（守护线程，本身不会阻止JVM退出）
        if (ACTIVE_MANAGERS.decrementAndGet() <= 0) {
            ExpiredCacheRefreshSupport.shutdown();
            NullValueClearSupport.shutdown();
        }
    }

    /**
     * 释放单个缓存持有的后台资源（组合缓存与其内层L1）。
     */
    private void closeCacheQuietly(Cache cache) {
        try {
            if (cache instanceof CompositeCache) {
                CompositeCache compositeCache = (CompositeCache) cache;
                if (compositeCache.getL1Cache() != null) {
                    compositeCache.getL1Cache().close();
                }
            } else if (cache instanceof L1Cache) {
                ((L1Cache) cache).close();
            }
        } catch (Exception e) {
            log.warn("Failed to release background tasks of cache on shutdown", e);
        }
    }
}
