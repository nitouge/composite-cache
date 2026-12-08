package io.github.nitouge.cache.annotation;

import io.github.nitouge.cache.core.consts.enums.CacheExpireModeEnum;

import java.lang.annotation.Documented;
import java.lang.annotation.ElementType;
import java.lang.annotation.Inherited;
import java.lang.annotation.Retention;
import java.lang.annotation.RetentionPolicy;
import java.lang.annotation.Target;
import java.util.concurrent.TimeUnit;

/**
 * 一级缓存（本地缓存）配置注解
 * 
 * <p>基于Caffeine实现的高性能本地缓存配置。
 *
 * <h3>特性</h3>
 * <ul>
 *   <li>高性能 - 基于Caffeine，提供极高的读写性能</li>
 *   <li>容量控制 - 支持最大容量限制，自动淘汰</li>
 *   <li>过期策略 - 支持写入后过期和访问后过期</li>
 *   <li>线程安全 - 内置并发控制</li>
 * </ul>
 *
 * <h3>使用示例</h3>
 * <pre>{@code
 * @CacheAble(
 *     cacheName = "user",
 *     keyExpr = "#id",
 *     cacheL1 = @Cache_L1(
 *         initialCapacity = 100,
 *         maximumSize = 1000,
 *         TTL = 300,
 *         timeUnit = TimeUnit.SECONDS,
 *         expireMode = CacheExpireModeEnum.WRITE
 *     )
 * )
 * public User getUserById(Long id) {
 *     return userMapper.selectById(id);
 * }
 * }</pre>
 *
 */
@Target({ElementType.METHOD})
@Retention(RetentionPolicy.RUNTIME)
@Inherited
@Documented
public @interface Cache_L1 {

    /**
     * 缓存初始容量
     *
     * <p>设置缓存的初始大小，合理设置可减少扩容次数；具体取值取决于实际数据量。
     *
     * @return 初始容量，默认100
     */
    int initialCapacity() default 100;

    /**
     * 缓存最大容量
     *
     * <p>设置缓存的最大条目数，超过后按实现自身的淘汰策略淘汰条目
     * （Caffeine为W-TinyLFU，Guava为近似LRU）。
     *
     * <p>过大会占用较多内存，过小会降低命中率；具体取值需按业务数据量与内存预算评估。
     *
     * @return 最大容量，默认1000
     */
    int maximumSize() default 1000;

    /**
     * 缓存有效时间（Time To Live）
     *
     * <p>结合timeUnit和expireMode使用：
     * <ul>
     *   <li>expireMode=WRITE - 写入后经过TTL时间过期</li>
     *   <li>expireMode=ACCESS - 最后访问后经过TTL时间过期</li>
     * </ul>
     *
     * @return 有效时间，默认60秒
     */
    int TTL() default 60;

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
     * 缓存过期模式
     *
     * <p>支持两种模式：
     * <ul>
     *   <li>{@link CacheExpireModeEnum#WRITE} - 写入后过期：从写入时间开始计算TTL（默认）</li>
     *   <li>{@link CacheExpireModeEnum#ACCESS} - 访问后过期：从最后访问时间开始计算TTL</li>
     * </ul>
     *
     * <h3>使用场景</h3>
     * <ul>
     *   <li>WRITE - 适用于数据更新频繁的场景，保证数据新鲜度</li>
     *   <li>ACCESS - 适用于热点数据，经常访问的数据不会过期</li>
     * </ul>
     *
     * @return 过期模式，默认WRITE
     * @see CacheExpireModeEnum
     */
    CacheExpireModeEnum expireMode() default CacheExpireModeEnum.WRITE;
}
