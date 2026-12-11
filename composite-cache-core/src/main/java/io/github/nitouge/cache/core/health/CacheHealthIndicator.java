package io.github.nitouge.cache.core.health;

import io.github.nitouge.cache.core.api.Cache;
import io.github.nitouge.cache.core.api.CacheManager;
import io.github.nitouge.cache.core.api.L2Cache;
import io.github.nitouge.cache.core.impl.CompositeCache;
import io.github.nitouge.cache.core.impl.level2.RedissonRBucketCache;
import io.github.nitouge.cache.core.support.degrade.L2CircuitBreaker;
import lombok.extern.slf4j.Slf4j;
import org.springframework.boot.actuate.health.Health;
import org.springframework.boot.actuate.health.HealthIndicator;

import java.util.Collection;
import java.util.HashMap;
import java.util.Map;

/**
 * 缓存健康检查指示器
 *
 * <p>集成Spring Boot Actuator，提供缓存健康状态检查。
 *
 * <h3>设计原则</h3>
 * <ul>
 *   <li><b>缓存是辅助组件</b>：单个缓存探活失败/降级<b>不会</b>把整个应用health拉成DOWN
 *       （否则一次Redis抖动会让整个应用不可用，过于激进）。降级/异常信息体现在details中；
 *       仅当 {@link CacheManager} 不可用时才返回 DOWN。</li>
 *   <li><b>如实反映降级</b>：当开启L2运行期降级（熔断）时，{@code isExists} 探活会被熔断吞掉而恒为成功，
 *       易使健康检查“恒为UP、掩盖Redis故障”。故对每个缓存额外读取其L2熔断器状态，
 *       OPEN/HALF_OPEN时在details标注 {@code DEGRADED(L2:OPEN)}。</li>
 * </ul>
 *
 */
@Slf4j
public class CacheHealthIndicator implements HealthIndicator {

    /** 探活用的伪key（只判断Redis是否应答，不关心其值）。 */
    private static final String HEALTH_CHECK_KEY = "__health_check__";

    /** 被探测的缓存管理器。 */
    private final CacheManager cacheManager;

    public CacheHealthIndicator(CacheManager cacheManager) {
        this.cacheManager = cacheManager;
    }

    /** 汇总各缓存探活结果；仅CacheManager 不可用或探活异常时返回DOWN。 */
    @Override
    public Health health() {
        // 仅CacheManager不可用才视为DOWN（真正的基础设施故障）
        if (cacheManager == null) {
            return Health.down().withDetail("reason", "CacheManager is null").build();
        }
        try {
            Collection<String> cacheNames = cacheManager.getCacheNames();

            Map<String, Object> details = new HashMap<>();
            details.put("cacheCount", cacheNames.size());
            details.put("cacheManager", cacheManager.getClass().getSimpleName());

            Map<String, String> cacheStatus = new HashMap<>();
            int degradedCount = 0;
            for (String cacheName : cacheNames) {
                String status = probe(cacheName);
                cacheStatus.put(cacheName, status);
                if (!"UP".equals(status)) {
                    degradedCount++;
                }
            }
            details.put("cacheStatus", cacheStatus);
            if (degradedCount > 0) {
                details.put("degradedCaches", degradedCount);
            }

            // 缓存为辅助组件：即便部分缓存降级/探活失败也保持 UP（不拖垮整个应用），明细见cacheStatus
            return Health.up().withDetails(details).build();

        } catch (Exception e) {
            log.error("Cache health check failed", e);
            return Health.down().withException(e).build();
        }
    }

    /**
     * 探测单个缓存，返回"UP" / "ABSENT" / "DEGRADED(...)"——异常被收敛为该缓存的明细，不向上抛。
     */
    private String probe(String cacheName) {
        try {
            Cache cache = cacheManager.getCache(cacheName);
            if (cache == null) {
                return "ABSENT";
            }
            // 轻量探活（只读isExists，不触发回源DB）；降级开启时会被熔断吞掉
            cache.isExists(HEALTH_CHECK_KEY);
            // 即便探活"成功"，也真实探测一次L2并对齐熔断器状态，避免降级掩盖Redis故障
            if (cache instanceof CompositeCache) {
                L2Cache l2 = ((CompositeCache) cache).getL2Cache();
                if (l2 instanceof RedissonRBucketCache) {
                    return probeL2((RedissonRBucketCache) l2);
                }
            } else if (cache instanceof RedissonRBucketCache) {
                // L2-only部署：缓存本身即L2，同样需要真实探活（否则Redis不可达时仍报UP）
                return probeL2((RedissonRBucketCache) cache);
            }
            return "UP";
        } catch (Exception e) {
            log.warn("Health check failed for cache: {}", cacheName, e);
            return "DEGRADED(" + e.getClass().getSimpleName() + ")";
        }
    }

    /**
     * 探测Redis层：先真实ping（绕过降级/熔断包装），再对齐熔断器状态。
     *
     * @param redisL2 Redis二级缓存
     * @return "UP" / "DEGRADED(L2:...)" 明细
     */
    private String probeL2(RedissonRBucketCache redisL2) {
        // 真实探活：绕过降级/熔断包装，覆盖"Redis已不可达但失败次数未达阈值"的窗口
        if (!redisL2.ping()) {
            return "DEGRADED(L2:unreachable)";
        }
        L2CircuitBreaker.State state = redisL2.getL2DegradeState();
        if (state != null && state != L2CircuitBreaker.State.CLOSED) {
            return "DEGRADED(L2:" + state.name() + ")";
        }
        return "UP";
    }
}
