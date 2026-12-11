package io.github.nitouge.cache.annotation.validation;

import io.github.nitouge.cache.annotation.*;
import io.github.nitouge.cache.annotation.exception.AnnotationExceptionFactory;
import io.github.nitouge.cache.annotation.exception.CacheAnnotationException;
import org.springframework.util.StringUtils;

/**
 * 注解配置验证器
 * 
 * <p>验证缓存注解的配置是否合法，在切面执行前进行验证，提前发现配置错误。
 * 
 */
public class AnnotationConfigValidator {
    
    private AnnotationConfigValidator() {
        throw new UnsupportedOperationException("Utility class cannot be instantiated");
    }
    
    /**
     * 验证@CacheAble注解
     *
     * <p>{@code keyExpr} 是<b>可选</b>的：留空时由 {@code AbstractCacheAspect#resolveKey} 回退到
     * {@code CacheKeyGenerator}（{@code 类名:方法名:参数}）。历史实现把它当必填并抛异常，
     * 而校验发生在切面的try块之外，导致 {@code @CacheAble(cacheName="x")} 这种合法写法
     * 每次调用都抛异常、业务方法根本不执行。
     */
    public static void validate(CacheAble annotation, String methodSignature) {
        // 验证缓存名称
        if (!StringUtils.hasText(annotation.cacheName())) {
            throw AnnotationExceptionFactory.cacheNameEmpty("@CacheAble", methodSignature);
        }

        // 验证L1配置
        Cache_L1 l1Config = annotation.cacheL1();
        if (l1Config != null) {
            validateL1Config(l1Config, "@CacheAble", methodSignature);
        }

        // 验证L2配置
        Cache_L2 l2Config = annotation.cacheL2();
        if (l2Config != null) {
            validateL2Config(l2Config, "@CacheAble", methodSignature);
        }
    }
    
    /**
     * 验证@CachePut注解
     *
     * <p>{@code keyExpr} 可选（留空回退到 {@code CacheKeyGenerator}），见 {@link #validate(CacheAble, String)}。
     */
    public static void validate(CachePut annotation, String methodSignature) {
        if (!StringUtils.hasText(annotation.cacheName())) {
            throw AnnotationExceptionFactory.cacheNameEmpty("@CachePut", methodSignature);
        }
    }
    
    /**
     * 验证@CacheEvict注解
     *
     * <p>{@code keyExpr} 可选（留空回退到 {@code CacheKeyGenerator}），见 {@link #validate(CacheAble, String)}；
     * {@code removeAll=true} 时忽略key。
     */
    public static void validate(CacheEvict annotation, String methodSignature) {
        if (!StringUtils.hasText(annotation.cacheName())) {
            throw AnnotationExceptionFactory.cacheNameEmpty("@CacheEvict", methodSignature);
        }
    }
    
    /**
     * 验证@BatchCacheAble注解
     */
    public static void validate(BatchCacheAble annotation, String methodSignature) {
        if (!StringUtils.hasText(annotation.cacheName())) {
            throw AnnotationExceptionFactory.cacheNameEmpty("@BatchCacheAble", methodSignature);
        }
        
        if (!StringUtils.hasText(annotation.keyExtractor())) {
            throw new CacheAnnotationException(
                "@BatchCacheAble", 
                methodSignature, 
                "keyExtractor cannot be empty"
            );
        }
        
        // 验证L1配置
        Cache_L1 l1Config = annotation.cacheL1();
        if (l1Config != null) {
            validateL1Config(l1Config, "@BatchCacheAble", methodSignature);
        }

        // 验证L2配置
        Cache_L2 l2Config = annotation.cacheL2();
        if (l2Config != null) {
            validateL2Config(l2Config, "@BatchCacheAble", methodSignature);
        }
    }

    /**
     * 验证L1配置
     */
    private static void validateL1Config(Cache_L1 config, String annotationType, String methodSignature) {
        if (config.TTL() < 0) {
            throw AnnotationExceptionFactory.invalidConfig(
                annotationType, 
                methodSignature, 
                "L1.TTL", 
                config.TTL(), 
                "TTL cannot be negative"
            );
        }
        
        if (config.maximumSize() <= 0) {
            throw AnnotationExceptionFactory.invalidConfig(
                annotationType, 
                methodSignature, 
                "L1.maximumSize", 
                config.maximumSize(), 
                "maximumSize must be greater than 0"
            );
        }
        
        if (config.initialCapacity() < 0) {
            throw AnnotationExceptionFactory.invalidConfig(
                annotationType, 
                methodSignature, 
                "L1.initialCapacity", 
                config.initialCapacity(), 
                "initialCapacity cannot be negative"
            );
        }
    }
    
    /**
     * 验证L2配置
     */
    private static void validateL2Config(Cache_L2 config, String annotationType, String methodSignature) {
        // TTL 验证：
        // > 0: 正常过期时间
        // -1: 永不过期（所有策略都支持）
        // <= -2: 非法值
        if (config.TTL() < -1) {
            throw AnnotationExceptionFactory.invalidConfig(
                annotationType,
                methodSignature,
                "L2.TTL",
                config.TTL(),
                "TTL must be > 0 or -1 (where -1 means never expire)"
            );
        }

        // 验证逻辑过期物理TTL倍数
        // -1: 使用全局配置（默认）
        // 0: 不设置物理TTL
        // >= 1: 设置物理TTL = 逻辑TTL × factor
        if (config.logicalExpirePhysicalTtlFactor() < -1) {
            throw AnnotationExceptionFactory.invalidConfig(
                annotationType,
                methodSignature,
                "L2.logicalExpirePhysicalTtlFactor",
                config.logicalExpirePhysicalTtlFactor(),
                "logicalExpirePhysicalTtlFactor must be >= -1 (-1=use global config, 0=no physical TTL, >=1=factor)"
            );
        }
    }
}
