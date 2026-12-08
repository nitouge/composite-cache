package io.github.nitouge.cache.core.provider;


import io.github.nitouge.cache.core.api.L2Cache;
import io.github.nitouge.cache.core.config.CacheConfig;
import io.github.nitouge.cache.core.config.setting.CacheSetting;
import io.github.nitouge.cache.core.consts.enums.CacheDataTypeEnum;
import io.github.nitouge.cache.core.impl.level2.RedissonRBucketCache;
import lombok.extern.slf4j.Slf4j;
import org.redisson.api.RedissonClient;

/**
 * Redis缓存提供者
 */
@Slf4j
public class RedisCacheProvider extends AbstractCacheProvider<L2Cache, RedissonClient> {

    public RedisCacheProvider(CacheConfig cacheConfig) {
        super(cacheConfig);
    }

    /** 按cacheSetting创建Redis L2缓存（当前仅String/RBucket）。 */
    @Override
    public L2Cache build(String cacheName, CacheSetting cacheSetting) {
        if (cacheSetting == null || cacheSetting.getL2CacheSetting() == null) {
            throw new IllegalArgumentException("L2缓存的cacheSetting/L2CacheSetting不能为null: " + cacheName);
        }
        CacheDataTypeEnum dataType = cacheSetting.getL2CacheSetting().getDataType();
        // 目前仅String(RBucket) 已实现；Hash等结构预留待实现，配置后先回退String保证可用
        // 旧实现遇到Hash会返回null → 上层NPE，此处修正为安全回退 + 告警
        if (dataType != null && dataType != CacheDataTypeEnum.DATA_TYPE_STRING) {
            log.warn("L2 dataType={} not implemented yet, fallback to String(RBucket), cacheName={}",
                    dataType, cacheName);
        }
        return this.buildRedisStringCache(cacheName, cacheSetting);
    }

    /** 创建RBucket（String）实现；未注入RedissonClient时fail-fast。 */
    private L2Cache buildRedisStringCache(String cacheName, CacheSetting cacheSetting) {
        RedissonClient redissonClient = this.getActualCacheClient();
        if (redissonClient == null) {
            // 编程式直接new RedisCacheProvider却忘记setActualCacheClient属于装配错误：
            // fail-fast暴露问题，而不是返回null让上层在更晚的地方NPE。
            // 正常装配下"无Redisson"由CacheProviderHolder决定不创建L2 provider（并降级L1）。
            throw new IllegalStateException("RedissonClient is not set for RedisCacheProvider, cacheName=" + cacheName
                    + ". 请先调用setActualCacheClient(redissonClient)，或改用cacheMode=L1");
        }
        log.info("create a native Redisson RBucket instance, cacheName={}", cacheName);
        return new RedissonRBucketCache(cacheName, this.getCacheConfig(), cacheSetting, redissonClient);
    }
}
