package io.github.nitouge.cache.core.provider;


import io.github.nitouge.cache.core.api.L2Cache;
import io.github.nitouge.cache.core.config.CacheConfig;
import io.github.nitouge.cache.core.config.setting.CacheSetting;
import io.github.nitouge.cache.core.consts.enums.CacheDataTypeEnum;
import io.github.nitouge.cache.core.impl.level2.RedissonRBucketCache;
import lombok.extern.slf4j.Slf4j;
import org.redisson.api.RedissonClient;

/**
 * Redis 缓存提供者
 */
@Slf4j
public class RedisCacheProvider extends AbstractCacheProvider<L2Cache, RedissonClient> {

    public RedisCacheProvider(CacheConfig cacheConfig) {
        super(cacheConfig);
    }

    @Override
    public L2Cache build(String cacheName, CacheSetting cacheSetting) {
        if (cacheSetting == null || cacheSetting.getL2CacheSetting() == null) {
            throw new IllegalArgumentException("L2缓存的cacheSetting/L2CacheSetting不能为null: " + cacheName);
        }
        CacheDataTypeEnum dataType = cacheSetting.getL2CacheSetting().getDataType();
        // 目前仅 String(RBucket) 已实现；Hash 等结构预留待实现，配置后先回退 String 保证可用
        // 旧实现遇到 Hash 会返回 null → 上层 NPE，此处修正为安全回退 + 告警
        if (dataType != null && dataType != CacheDataTypeEnum.DATA_TYPE_STRING) {
            log.warn("L2 dataType={} not implemented yet, fallback to String(RBucket), cacheName={}", dataType, cacheName);
        }
        return this.buildRedisStringCache(cacheName, cacheSetting);
    }

    private L2Cache buildRedisStringCache(String cacheName, CacheSetting cacheSetting) {
        RedissonClient redissonClient = this.getActualCacheClient();
        if (redissonClient == null) {
            // 编程式直接 new RedisCacheProvider 却忘记 setActualCacheClient 属于装配错误：
            // fail-fast 暴露问题，而不是返回 null 让上层在更晚的地方 NPE（C5-3）。
            // 正常装配下"无 Redisson"由 CacheProviderHolder 决定不创建 L2 provider（并降级 L1）。
            throw new IllegalStateException("RedissonClient is not set for RedisCacheProvider, cacheName=" + cacheName
                    + ". 请先调用 setActualCacheClient(redissonClient)，或改用 cacheMode=L1");
        }
        log.info("create a native Redisson RBucket instance, cacheName={}", cacheName);
        return new RedissonRBucketCache(cacheName, this.getCacheConfig(), cacheSetting, redissonClient);
    }
}
