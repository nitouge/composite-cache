package io.github.nitouge.cache.annotation;

import io.github.nitouge.cache.core.consts.enums.CacheModeEnum;

import java.lang.annotation.*;

/**
 * 批量缓存注解
 * 
 * <p>用于批量查询场景，自动处理批量缓存查询和回填
 *
 * <p>使用示例：
 * <pre>{@code
 * @BatchCacheAble(
 *     cacheName = "user",
 *     keyExtractor = "#user.id"
 * )
 * public List<User> getUsersByIds(List<Long> ids) {
 *     return userRepository.findByIds(ids);
 * }
 * }</pre>
 *
 * <p>执行流程：
 * <ol>
 *   <li>根据输入的ID列表批量查询缓存</li>
 *   <li>找出未命中的ID</li>
 *   <li>只用未命中的ID调用方法查询数据库</li>
 *   <li>将查询结果批量写入缓存</li>
 *   <li>合并缓存和数据库结果，按原始顺序返回</li>
 * </ol>
 * 
 */
@Target({ElementType.METHOD})
@Retention(RetentionPolicy.RUNTIME)
@Inherited
@Documented
public @interface BatchCacheAble {
    
    /**
     * 缓存名称
     * 
     * @return 缓存名称
     */
    String cacheName();
    
    /**
     * Key提取器表达式（必填，SpEL）
     * <p>从返回的对象中提取Key
     * 
     * <p>示例：
     * <ul>
     *   <li>#user.id - 从User对象提取 id</li>
     *   <li>#product.productId - 从Product对象提取productId</li>
     *   <li>#order.orderId - 从Order对象提取orderId</li>
     * </ul>
     *
     * @return SpEL 表达式
     */
    String keyExtractor();
    
    /**
     * 输入参数名称（用于获取查询的ID列表）
     * <p>默认为空，表示使用第一个参数
     * 
     * @return 参数名称
     */
    String inputParam() default "";
    
    /**
     * 是否返回null值的Key
     * <p>true：返回所有Key（包括值为null的）
     * <p>false：只返回有值的Key
     * 
     * @return 默认 false
     */
    boolean returnNullValueKey() default false;
    
    /**
     * 缓存模式
     * 
     * @return 缓存模式
     */
    CacheModeEnum cacheMode() default CacheModeEnum.L1_L2;

    /**
     * 是否忽略缓存操作异常
     * 
     * <p>true（默认）：缓存操作失败时降级为直接执行方法
     * <p>false：缓存操作失败时抛出异常
     * 
     * @return 默认 true
     */
    boolean ignoreException() default true;
    
    /**
     * 一级缓存配置
     * 
     * @return L1缓存配置
     */
    Cache_L1 cacheL1() default @Cache_L1;

    /**
     * 二级缓存配置
     *
     * @return L2缓存配置
     */
    Cache_L2 cacheL2() default @Cache_L2;
}
