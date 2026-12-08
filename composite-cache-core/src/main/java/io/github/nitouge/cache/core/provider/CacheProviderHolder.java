package io.github.nitouge.cache.core.provider;

import io.github.nitouge.cache.core.api.Cache;
import io.github.nitouge.cache.core.api.CacheProvider;
import io.github.nitouge.cache.core.api.CacheSyncPolicy;
import io.github.nitouge.cache.core.api.L1Cache;
import io.github.nitouge.cache.core.api.L2Cache;
import io.github.nitouge.cache.core.config.CacheConfig;
import io.github.nitouge.cache.core.config.setting.CacheSetting;
import io.github.nitouge.cache.core.consts.enums.CacheModeEnum;
import io.github.nitouge.cache.core.consts.enums.CacheMsgTypeEnum;
import io.github.nitouge.cache.core.consts.enums.CacheTypeEnum;
import io.github.nitouge.cache.core.impl.CompositeCache;
import io.github.nitouge.cache.core.provider.factory.CacheProviderFactory;
import io.github.nitouge.cache.core.sync.factory.CacheSyncPolicyFactory;
import lombok.Getter;
import lombok.extern.slf4j.Slf4j;
import org.redisson.api.RedissonClient;

/**
 * 缓存Provider持有者：依据 {@link CacheConfig#getCacheMode() cacheMode} 一次性装配并持有
 * L1 / L2 {@link CacheProvider} 及同步策略，作为后续按cacheName创建缓存实例的工厂。
 *
 * <p>L1模式只装配L1 provider，L2模式只装配L2 provider，COMPOSITE（默认分支）两者皆装配。
 * 同步策略仅注入L1 provider（跨节点失效广播的发送方）。
 *
 */
@Getter
@Slf4j
public class CacheProviderHolder {

    /** L1 provider（L2-only模式下为null）。 */
    private final CacheProvider<?, ?> l1CacheProvider;

    /** L2 provider（仅L1或未提供Redisson时为null）。 */
    private final CacheProvider<?, ?> l2CacheProvider;

    /** 全局配置（只读）。 */
    private final CacheConfig cacheConfig;

    /**
     * 构造期完成装配：按cacheMode装配对应层级的provider，并为L1注入同步策略、为L2注入Redisson客户端。
     *
     * <p>装配逻辑收敛进构造器（字段final），避免旧实现"静态工厂 + 私有空构造器 + 工厂内改实例字段"的混合形态。
     *
     * @param cacheConfig       全局缓存配置，不可为null
     * @param actualCacheClient L2（Redis）实际客户端；L1模式下可不参与装配
     */
    private CacheProviderHolder(CacheConfig cacheConfig, RedissonClient actualCacheClient) {
        this.cacheConfig = cacheConfig;

        CacheModeEnum cacheModeEnum = cacheConfig.getCacheMode();
        CacheSyncPolicy<?> cacheSyncPolicy = initSyncPolicy(cacheConfig);

        logInitInfo(cacheConfig, cacheModeEnum);

        CacheProvider<?, ?> l1 = null;
        CacheProvider<?, ?> l2 = null;
        switch (cacheModeEnum) {
            case L1:
                l1 = initL1Provider(cacheConfig, cacheSyncPolicy);
                break;
            case L2:
                l2 = initL2Provider(cacheConfig, actualCacheClient);
                break;
            default:
                l1 = initL1Provider(cacheConfig, cacheSyncPolicy);
                l2 = initL2Provider(cacheConfig, actualCacheClient);
                break;
        }
        this.l1CacheProvider = l1;
        this.l2CacheProvider = l2;
    }

    /**
     * 构建持有者：按cacheMode装配对应层级的provider。
     *
     * @param cacheConfig       全局缓存配置，不可为null
     * @param actualCacheClient L2（Redis）实际客户端；L1模式下可不参与装配
     * @return 装配完成的持有者
     * @throws IllegalArgumentException cacheConfig 为 null时
     */
    public static CacheProviderHolder init(CacheConfig cacheConfig, RedissonClient actualCacheClient) {
        if (cacheConfig == null) {
            throw new IllegalArgumentException("缓存配置不能为null");
        }
        return new CacheProviderHolder(cacheConfig, actualCacheClient);
    }

    /** 按sync配置创建同步策略；msg-type未配置时返回null并告警。 */
    private static CacheSyncPolicy<?> initSyncPolicy(CacheConfig cacheConfig) {
        // 传入完整同步配置：REDIS默认走可靠版增强策略，可通过cacheSyncPolicy.enhanced=false回退基础版
        CacheSyncPolicy<?> cacheSyncPolicy = CacheSyncPolicyFactory.create(cacheConfig.getCacheSyncPolicy());
        if (cacheSyncPolicy == null) {
            // msg-type未配置时策略为null：跨节点广播完全不发消息。多实例部署下这会造成"各节点L1互不失效、
            // 读到旧值"且没有任何报错，属最难排查的静默失效，故显式告警（单机部署可忽略）。
            log.warn("Cross-node L1 sync is DISABLED: composite-cache.config.cache-sync-policy.msg-type is not configured. "
                    + "Multi-instance deployments will NOT invalidate each other's L1; configure msg-type=REDIS (or KAFKA).");
        }
        return cacheSyncPolicy;
    }

    /** 创建L1provider并注入同步策略（L1为跨节点失效广播的发送方）。 */
    private static CacheProvider<?, ?> initL1Provider(CacheConfig cacheConfig, CacheSyncPolicy<?> cacheSyncPolicy) {
        CacheTypeEnum l1CacheType = cacheConfig.getComposite().getL1CacheType();
        CacheProvider<?, ?> provider = CacheProviderFactory.getCacheProvider(l1CacheType, cacheConfig);
        provider.setCacheSyncPolicy(cacheSyncPolicy);
        log.debug("L1 cache provider initialized: type={}", l1CacheType);
        return provider;
    }

    /** 创建L2 provider并注入Redisson客户端。 */
    @SuppressWarnings("unchecked")
    private static CacheProvider<?, ?> initL2Provider(CacheConfig cacheConfig, RedissonClient actualCacheClient) {
        // 无Redisson客户端时不创建L2 provider（L2依赖Redisson实现）：
        // 交由validateAndAdjustCacheMode按"实际可用provider"统一降级，避免provider存在但build恒返回null的模糊状态。
        // 此时RedisCacheProvider的"client为null"分支属真正的装配错误 → fail-fast。
        if (actualCacheClient == null) {
            log.warn("RedissonClient is null, skip initializing L2 provider (L2 requires Redisson)");
            return null;
        }
        CacheTypeEnum l2CacheType = cacheConfig.getComposite().getL2CacheType();
        CacheProvider<?, RedissonClient> provider =
                (CacheProvider<?, RedissonClient>) CacheProviderFactory.getCacheProvider(l2CacheType, cacheConfig);
        provider.setActualCacheClient(actualCacheClient);
        log.debug("L2 cache provider initialized: type={}", l2CacheType);
        return provider;
    }

    /** 打印装配结果（模式、层级类型、同步类型）。 */
    private static void logInitInfo(CacheConfig cacheConfig, CacheModeEnum cacheModeEnum) {
        CacheTypeEnum l1Type = cacheConfig.getComposite().getL1CacheType();
        CacheTypeEnum l2Type = cacheConfig.getComposite().getL2CacheType();
        CacheMsgTypeEnum msgType = cacheConfig.getCacheSyncPolicy().getMsgType();

        log.info("CacheProviderHolder initialized: mode={}, L1={}, L2={}, sync={}",
                cacheModeEnum, l1Type, l2Type, msgType);
    }

    /**
     * 按缓存模式创建缓存实例：优先取 {@link CacheSetting} 上指定的模式，未指定则回退全局cacheMode。
     *
     * <p>当注解配置的cacheMode与全局配置文件的cache-mode不一致时：
     * <ul>
     *   <li>注解要求L1，但全局只初始化了L2 -> 降级为L2 only（L1不可用）</li>
     *   <li>注解要求L2，但全局只初始化了L1 -> 降级为L1 only（L2不可用）</li>
     *   <li>注解要求L1_L2，但全局只初始化了L1 -> 降级为L1 only</li>
     *   <li>注解要求L1_L2，但全局只初始化了L2 -> 降级为L2 only</li>
     * </ul>
     *
     * @param cacheName    缓存名，不可为空
     * @param cacheSetting 该缓存的独立设置，不可为null
     * @return 对应模式的缓存（L1 / L2 / 组合缓存）
     * @throws IllegalArgumentException cacheName为空或cacheSetting为null时
     */
    public Cache getCache(String cacheName, CacheSetting cacheSetting) {
        if (cacheName == null || cacheName.isEmpty()) {
            throw new IllegalArgumentException("缓存名称不能为null或空");
        }
        if (cacheSetting == null) {
            throw new IllegalArgumentException("缓存配置不能为null");
        }

        CacheModeEnum requestedMode = determineCacheMode(cacheSetting);
        CacheModeEnum effectiveMode = validateAndAdjustCacheMode(cacheName, requestedMode);

        switch (effectiveMode) {
            case L1:
                return getL1Cache(cacheName, cacheSetting);
            case L2:
                return getL2Cache(cacheName, cacheSetting);
            default:
                return getCompositeCache(cacheName, cacheSetting);
        }
    }

    /** 确定生效模式：优先cacheSetting，未指定则回退全局cacheMode。 */
    private CacheModeEnum determineCacheMode(CacheSetting cacheSetting) {
        CacheModeEnum cacheModeEnum = cacheSetting.getCacheModeEnum();
        if (cacheModeEnum != null) {
            return cacheModeEnum;
        }
        return cacheConfig.getCacheMode();
    }

    /**
     * 根据可用的缓存提供者校验并调整缓存模式。
     *
     * <p>请求模式所需层级都可用时走快路径直接返回；否则说明缺某一级provider，
     * 统一降级为"实际初始化的那一级"（{@code L1_L2} 只初始化一级时同样处理）。
     * 两级都不可用或模式为 {@code null} 时fail-fast（继续降级只会落到null provider上）。
     *
     * @param cacheName     缓存名称，用于日志记录
     * @param requestedMode 注解或配置中请求的缓存模式
     * @return 经过校验和调整后的实际生效模式
     */
    private CacheModeEnum validateAndAdjustCacheMode(String cacheName, CacheModeEnum requestedMode) {
        boolean hasL1 = l1CacheProvider != null;
        boolean hasL2 = l2CacheProvider != null;

        // 快路径：请求的模式所需层级都可用，无需调整
        if (requestedMode == CacheModeEnum.L1 && hasL1) {
            return CacheModeEnum.L1;
        }
        if (requestedMode == CacheModeEnum.L2 && hasL2) {
            return CacheModeEnum.L2;
        }
        if (requestedMode == CacheModeEnum.L1_L2 && hasL1 && hasL2) {
            return CacheModeEnum.L1_L2;
        }

        // 没有任何provider可用：继续降级只会落到null provider上（后续NPE），就地fail-fast并给出可操作提示
        if (!hasL1 && !hasL2) {
            throw new IllegalStateException(String.format(
                    "No cache provider available: cacheName=%s, requested=%s, globalMode=%s. "
                            + "请检查composite-cache.config.cache-mode配置，以及是否提供了RedissonClient（L2必需）",
                    cacheName,
                    requestedMode,
                    cacheConfig.getCacheMode())
            );
        }
        if (requestedMode == null) {
            throw new IllegalStateException(String.format(
                    "Invalid cache mode: cacheName=%s, requestedMode=null, globalMode=%s. "
                            + "请检查cacheSetting与全局cache-mode配置",
                    cacheName, cacheConfig.getCacheMode()));
        }

        // 走到这里只可能是"请求的模式缺某一级"：快速失败路径已经拦掉了"所求即所得"的情况，
        // 所以降级目标就是实际存在的那一级（L1/ L2 / L1_L2三种请求共用这一分支）。
        CacheModeEnum degradedMode = hasL1 ? CacheModeEnum.L1 : CacheModeEnum.L2;
        log.warn("Cache mode conflict: cacheName={}, requested={}, globalMode={}, available={}, degrade to {}",
                cacheName,
                requestedMode,
                cacheConfig.getCacheMode(),
                hasL1 ? "L1" : "L2",
                degradedMode
        );
        return degradedMode;
    }

    /**
     * 创建并返回独立的L1缓存实例。
     */
    public L1Cache getL1Cache(String cacheName, CacheSetting cacheSetting) {
        if (l1CacheProvider == null) {
            throw new IllegalStateException("L1 cache provider not initialized, cacheName=" + cacheName
                    + ". 请检查cache-mode / L1 cache-type配置");
        }
        return (L1Cache) l1CacheProvider.build(cacheName, cacheSetting);
    }

    /**
     * 创建并返回L2缓存实例。
     *
     * <p>L2 provider缺失（如未配置Redis）时返回 {@code null}（仅告警，不抛异常），供上层降级判断；
     * provider存在但构建失败则包装为 {@link RuntimeException} 抛出。
     */
    public L2Cache getL2Cache(String cacheName, CacheSetting cacheSetting) {
        if (l2CacheProvider == null) {
            log.warn("L2CacheProvider is null, cannot create L2 cache: cacheName={}", cacheName);
            return null;
        }

        try {
            L2Cache l2Cache = (L2Cache) l2CacheProvider.build(cacheName, cacheSetting);
            log.debug("L2 cache created: cacheName={}, type={}",
                    cacheName, l2Cache != null ? l2Cache.getClass().getSimpleName() : "null");
            return l2Cache;
        } catch (Exception e) {
            log.error("Failed to create L2 cache: cacheName={}", cacheName, e);
            throw new RuntimeException("Failed to create L2 cache: " + cacheName, e);
        }
    }

    /**
     * 创建组合（L1 + L2）缓存实例。
     *
     * <p>当L2不可用（{@link #getL2Cache} 返回null）时<b>降级为纯L1</b>，直接返回L1缓存，
     * 避免以null的L2构造组合缓存后在读写路径上NPE。
     */
    public Cache getCompositeCache(String cacheName, CacheSetting cacheSetting) {
        try {
            L1Cache l1Cache = getL1Cache(cacheName, cacheSetting);
            L2Cache l2Cache = getL2Cache(cacheName, cacheSetting);

            // L2不可用（无RedissonClient / L2 provider缺失）时安全降级为纯L1，
            // 避免用null的l2Cache构造CompositeCache后在读写路径上NPE。
            // （Redisson为必需依赖；此分支对应"未配置/连不上Redis"的退化场景。）
            if (l2Cache == null) {
                log.warn("L2 cache unavailable (no RedissonClient?), degrade to L1-only for cacheName={}", cacheName);
                return l1Cache;
            }

            log.debug("CompositeCache created: cacheName={}, L1={}, L2={}",
                    cacheName,
                    l1Cache != null ? l1Cache.getClass().getSimpleName() : "null",
                    l2Cache.getClass().getSimpleName());

            return new CompositeCache(cacheName, cacheConfig, l1Cache, l2Cache);
        } catch (Exception e) {
            log.error("Failed to create CompositeCache: cacheName={}", cacheName, e);
            throw new RuntimeException("Failed to create CompositeCache: " + cacheName, e);
        }
    }
}
