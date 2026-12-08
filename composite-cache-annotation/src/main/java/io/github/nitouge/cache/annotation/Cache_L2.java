package io.github.nitouge.cache.annotation;

import io.github.nitouge.cache.core.consts.enums.CacheDataTypeEnum;
import io.github.nitouge.cache.core.consts.enums.RedisLoadStrategyEnum;

import java.lang.annotation.Documented;
import java.lang.annotation.ElementType;
import java.lang.annotation.Inherited;
import java.lang.annotation.Retention;
import java.lang.annotation.RetentionPolicy;
import java.lang.annotation.Target;
import java.util.concurrent.TimeUnit;

/**
 * 二级缓存（远程缓存）配置注解
 *
 * <p>基于Redis实现的分布式缓存配置。
 *
 * <h3>特性</h3>
 * <ul>
 *   <li>分布式 - 支持多实例共享缓存</li>
 *   <li>持久化 - 数据存储在Redis，重启不丢失</li>
 *   <li>数据类型 - String（已实现）/Hash（规划中，暂回退 String）</li>
 *   <li>容量大 - 不受本地内存限制</li>
 *   <li>策略可配 - 方法级别控制回源策略</li>
 * </ul>
 *
 * <h3>使用示例</h3>
 * <pre>{@code
 * // 基础用法
 * @CacheAble(
 *     cacheName = "user",
 *     keyExpr = "#id",
 *     cacheL2 = @Cache_L2(
 *         TTL = 86400,
 *         timeUnit = TimeUnit.SECONDS,
 *         dataType = CacheDataTypeEnum.DATA_TYPE_STRING
 *     )
 * )
 * public User getUserById(Long id) {
 *     return userMapper.selectById(id);
 * }
 *
 * // 热点数据使用逻辑过期
 * @CacheAble(
 *     cacheName = "user",
 *     keyExpr = "#id",
 *     cacheL2 = @Cache_L2(
 *         TTL = 300,
 *         loadStrategy = RedisLoadStrategyEnum.LOGICAL_EXPIRE,
 *         logicalExpirePhysicalTtlFactor = 0  // 不设置物理TTL
 *     )
 * )
 * public User getHotUser(Long id) {
 *     return userMapper.selectById(id);
 * }
 * }</pre>
 *
 */
@Target({ElementType.METHOD})
@Retention(RetentionPolicy.RUNTIME)
@Inherited
@Documented
public @interface Cache_L2 {
    /**
     * Redis数据类型
     *
     * <p>支持的数据类型：
     * <ul>
     *   <li>{@link CacheDataTypeEnum#DATA_TYPE_STRING} - String类型（默认、已实现）</li>
     *   <li>{@link CacheDataTypeEnum#DATA_TYPE_HASH} - Hash类型（规划中，暂未实现，配置后回退String）</li>
     * </ul>
     *
     * <p>类型说明：
     * <ul>
     *   <li>String - 每个key独立存储、独立过期，适合"key→对象"的通用缓存</li>
     *   <li>Hash - 同一key下聚合多个字段、整体过期（待实现）</li>
     * </ul>
     *
     * @return 数据类型，默认String
     */
    CacheDataTypeEnum dataType() default CacheDataTypeEnum.DATA_TYPE_STRING;

    /**
     * 缓存有效时间（Time To Live）
     *
     * <p>Redis缓存的过期时间。
     *
     * <p>取值说明：
     * <ul>
     *   <li>正数 - 缓存过期时间，超过后自动删除</li>
     *   <li>-1 - 永不过期（所有策略都支持）</li>
     * </ul>
     *
     * <p>注意：
     * <ul>
     *   <li>L2的TTL应不小于L1的TTL，保证L1过期后可以从L2回填</li>
     *   <li>使用-1时，需要通过@CacheEvict或其他方式主动清理过期数据</li>
     * </ul>
     *
     * @return 有效时间，默认300秒
     */
    long TTL() default 300L;

    /**
     * 缓存时间单位
     *
     * <p>配合TTL使用，指定TTL的时间单位。
     *
     * @return 时间单位，默认SECONDS（秒）
     * @see TimeUnit
     */
    TimeUnit timeUnit() default TimeUnit.SECONDS;

    /**
     * Redis回源策略
     *
     * <p>用于在二级缓存未命中、需要回源加载数据时，选择不同的并发与一致性保护方式。
     *
     * <p>策略说明：
     * <ul>
     *   <li>{@link RedisLoadStrategyEnum#AUTO} - 自动模式，使用配置文件中的策略（默认）</li>
     *   <li>{@link RedisLoadStrategyEnum#NONE} - 无锁回源，性能最好，但可能缓存击穿</li>
     *   <li>{@link RedisLoadStrategyEnum#LOCK} - 分布式锁保护，强一致，避免击穿</li>
     *   <li>{@link RedisLoadStrategyEnum#LOGICAL_EXPIRE} - 逻辑过期，永不阻塞，适合热点数据</li>
     * </ul>
     *
     * <p>优先级：注解显式指定 > CacheName配置 > 全局配置
     *
     * @return 回源策略，默认AUTO（使用配置文件）
     * @see RedisLoadStrategyEnum
     */
    RedisLoadStrategyEnum loadStrategy() default RedisLoadStrategyEnum.AUTO;

    /**
     * 逻辑过期物理TTL倍数
     *
     * <p>仅在 {@link #loadStrategy()} 为 {@link RedisLoadStrategyEnum#LOGICAL_EXPIRE} 时生效。
     *
     * <p>取值说明：
     * <ul>
     *   <li>-1 - 使用全局配置（默认）</li>
     *   <li>0 - 不设置物理TTL，Redis key永不过期，完全依赖逻辑过期机制</li>
     *   <li>>= 1 - 物理TTL = 逻辑TTL × 该倍数，作为兜底保护</li>
     * </ul>
     *
     * <p>取舍：0 完全依赖逻辑过期与异步刷新；>=1 用物理TTL兜底，
     * 降低异步刷新连续失败时数据长期不更新的风险（物理TTL越长，兜底越弱）。
     *
     * @return 物理TTL倍数，默认-1（使用全局配置）
     */
    int logicalExpirePhysicalTtlFactor() default -1;

}
