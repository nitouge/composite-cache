package io.github.nitouge.cache.annotation.aspect;

import io.github.nitouge.cache.annotation.expression.SpELExpressionParser;
import io.github.nitouge.cache.core.api.Cache;
import io.github.nitouge.cache.core.api.CacheManager;
import io.github.nitouge.cache.core.api.L2Cache;
import io.github.nitouge.cache.core.consts.enums.RedisLoadStrategyEnum;
import io.github.nitouge.cache.core.impl.CompositeCache;
import io.github.nitouge.cache.core.impl.level2.RedissonRBucketCache;
import io.github.nitouge.cache.annotation.key.CacheKeyGenerator;
import io.github.nitouge.cache.annotation.key.CustomCacheKeyGenerator;
import io.github.nitouge.cache.core.metrics.CacheMetricsRecorder;
import lombok.extern.slf4j.Slf4j;
import org.aspectj.lang.ProceedingJoinPoint;
import org.aspectj.lang.reflect.MethodSignature;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.util.StringUtils;

import java.lang.reflect.Method;
import java.util.Arrays;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.TimeUnit;

/**
 * 缓存切面基类
 * 
 * <p>提取公共逻辑，为所有缓存切面提供基础功能支持。
 * 
 * <h3>核心功能</h3>
 * <ul>
 *   <li>SpEL表达式解析 - 统一的表达式解析逻辑</li>
 *   <li>Key 生成 - 支持多种Key生成策略</li>
 *   <li>缓存获取 - 统一的缓存实例获取</li>
 *   <li>监控统计 - 可选的性能监控支持</li>
 * </ul>
 * 
 * <h3>子类实现</h3>
 * <ul>
 *   <li>{@link CompositeAspect} - 处理@CacheAble、@CachePut、@CacheEvict</li>
 *   <li>{@link BatchCacheAspect} - 处理@BatchCacheAble</li>
 * </ul>
 * 
 */
@Slf4j
public abstract class AbstractCacheAspect {
    
    /**
     * SpEL表达式解析器
     *
     * <p>用于解析注解中的SpEL表达式，支持：
     * <ul>
     *   <li>#参数名 - 方法参数</li>
     *   <li>#参数名.属性 - 对象属性</li>
     *   <li>#result - 方法返回值</li>
     *   <li>字符串拼接等复杂表达式</li>
     * </ul>
     */
    protected final SpELExpressionParser spelParser = new SpELExpressionParser();

    /**
     * 缓存管理器
     *
     * <p>负责管理所有缓存实例，提供缓存的创建、获取、销毁等功能。
     */
    @Autowired
    protected CacheManager cacheManager;

    /**
     * Key生成器
     *
     * <p>用于生成缓存Key，默认使用CustomCacheKeyGenerator。
     * <p>可通过Spring配置自定义Key生成器。
     */
    @Autowired(required = false)
    protected CacheKeyGenerator keyGenerator = new CustomCacheKeyGenerator();
    
    /**
     * 统一指标记录器（可选）
     *
     * <p>与核心层共用同一套 {@link CacheMetricsRecorder} 口径。命中/未命中由CompositeCache统一记录，
     * 切面仅记录批量命中/未命中（核心层批量路径未记录）、注解耗时与异常，避免跨层重复计数。
     */
    @Autowired(required = false)
    protected CacheMetricsRecorder metricsRecorder;
    
    /**
     * 获取方法签名（完整路径）
     * 
     * <p>格式：包名.类名.方法名
     * <p>示例：com.example.service.UserService.getUserById
     * 
     * @param joinPoint 切点
     * @return 完整方法签名
     */
    protected String getMethodSignature(ProceedingJoinPoint joinPoint) {
        MethodSignature signature = (MethodSignature) joinPoint.getSignature();
        return signature.getDeclaringTypeName() + "." + signature.getName();
    }
    
    /**
     * 获取简短方法签名（不含包名）
     * 
     * <p>格式：类名.方法名
     * <p>示例：UserService.getUserById
     * 
     * @param joinPoint 切点
     * @return 简短方法签名
     */
    protected String getShortMethodSignature(ProceedingJoinPoint joinPoint) {
        MethodSignature signature = (MethodSignature) joinPoint.getSignature();
        return signature.getDeclaringType().getSimpleName() + "." + signature.getName();
    }
    
    /**
     * 获取Method对象
     *
     * @param joinPoint 切点
     * @return Method 对象
     */
    protected Method getMethod(ProceedingJoinPoint joinPoint) {
        MethodSignature signature = (MethodSignature) joinPoint.getSignature();
        return signature.getMethod();
    }

    /**
     * 解析SpEL表达式
     *
     * <p>支持的表达式：
     * <ul>
     *   <li>#id - 参数名</li>
     *   <li>#user.id - 对象属性</li>
     *   <li>#result - 方法返回值</li>
     *   <li>'prefix:' + #id - 字符串拼接</li>
     * </ul>
     *
     * @param expression SpEL表达式字符串
     * @param method 方法对象
     * @param args 方法参数数组
     * @param target 目标对象（this）
     * @param result 方法返回值（可选，仅@CachePut可用）
     * @param annotationType 注解类型（用于异常提示）
     * @return 表达式解析结果
     */
    protected Object parseSpEL(String expression, Method method, Object[] args,
                              Object target, Object result, String annotationType) {
        return spelParser.parseExpression(expression, method, args, target, result, annotationType);
    }

    /**
     * 获取缓存实例
     *
     * <p>从缓存管理器中获取指定名称的缓存。
     * <p>如果缓存不存在，返回null并记录警告日志。
     *
     * @param cacheName 缓存名称
     * @return 缓存实例，不存在则返回null
     */
    protected Cache getCache(String cacheName) {
        Cache cache = cacheManager.getCache(cacheName);
        if (cache == null) {
            log.warn("Cache not found: {}", cacheName);
        }
        return cache;
    }

    /**
     * 生成缓存Key（简化版）
     *
     * <p>用于SpEL表达式解析后的Key值处理。
     * <p>如果配置了KeyGenerator，则使用KeyGenerator进行二次处理；
     * <p>否则直接返回keyValue。
     *
     * <p>使用场景：配合keyExpr使用
     *
     * @param keyValue SpEL表达式解析后的值
     * @return 最终的缓存 Key
     */
    protected Object generateKey(Object keyValue) {
        if (keyGenerator != null) {
            return keyGenerator.generate(keyValue);
        }
        return keyValue;
    }
    
    /**
     * 解析缓存Key（注解统一入口）。
     *
     * <p>规则：
     * <ul>
     *   <li>{@code keyExpr} 非空：用SpEL解析（支持 {@code #参数}、{@code #对象.属性}、{@code #result}、字符串拼接），
     *       再经 {@link CacheKeyGenerator#generate(Object)} 做简化处理（集合/数组/Map规整，普通值原样返回）。
     *       这样 {@code keyExpr="#id"} 生成的key与编程式/批量使用的业务key 一致，
     *       从而 {@code @CacheAble}/{@code @CachePut}/{@code @CacheEvict} 能对齐同一条缓存项。</li>
     *   <li>{@code keyExpr} 为空：回退到 {@code 类名:方法名:参数} 的完整key策略。</li>
     * </ul>
     *
     * @param keyExpr        SpEL表达式（可为空）
     * @param method         方法对象
     * @param args           方法参数
     * @param target         目标对象（this）
     * @param result         方法返回值（@CachePut可引用#result，其余传null）
     * @param annotationType 注解类型（异常提示用）
     * @return 缓存 key；SpEL解析结果为null时返回null（由调用方按需报错）
     */
    protected Object resolveKey(String keyExpr, Method method, Object[] args,
                                Object target, Object result, String annotationType) {
        if (StringUtils.hasText(keyExpr)) {
            Object keyValue = parseSpEL(keyExpr, method, args, target, result, annotationType);
            if (keyValue == null) {
                return null;
            }
            return generateKey(keyValue);
        }
        return generateKey(target, method, args);
    }

    /**
     * 生成缓存Key（完整版）
     *
     * <p>使用KeyGenerator生成包含类名、方法名和参数的完整Key。
     * <p>格式（CUSTOM模式）：ClassName:methodName:param1:param2
     *
     * <p>使用场景：未配置keyExpr时使用
     *
     * @param target 目标对象（this）
     * @param method 方法对象
     * @param params 方法参数数组
     * @return 最终的缓存 Key
     */
    protected Object generateKey(Object target, Method method, Object... params) {
        if (keyGenerator != null) {
            return keyGenerator.generate(target, method, params);
        }
        // 降级：如果没有KeyGenerator，使用简单策略
        if (params == null || params.length == 0) {
            return method.getName();
        }
        if (params.length == 1) {
            return params[0];
        }
        return Arrays.toString(params);
    }
    
    /**
     * 记录注解层操作耗时（包含注解切面开销）
     *
     * @param cacheName 缓存名称
     * @param nanos     耗时（纳秒）
     */
    protected void recordLatency(String cacheName, long nanos) {
        if (metricsRecorder != null) {
            metricsRecorder.recordLatency(cacheName, "annotation", nanos, TimeUnit.NANOSECONDS);
        }
    }

    /**
     * 记录注解层操作异常
     */
    protected void recordException(String cacheName) {
        if (metricsRecorder != null) {
            metricsRecorder.recordException(cacheName, "annotation");
        }
    }

    // ---------- L2声明冲突检测（创建期声明只生效一次，后续声明静默失效） ----------

    /**
     * 已告警过的冲突签名，用于去重。
     *
     * <p>冲突检测在"每次注解调用"上执行（{@code getOrCreateCache} 命中分支），若不收敛，一个高频方法
     * 会把日志刷爆。key为 {@code cacheName + '|' + 冲突描述}，同一冲突只告警一次。
     */
    private final Set<String> warnedDeclarationConflicts = ConcurrentHashMap.newKeySet();

    /** 去重集合上限：异常场景（cacheName极多或声明各异）下防止无界增长，超限后清空重来。 */
    private static final int MAX_WARNED_CONFLICTS = 1024;

    /**
     * 检查"本次注解声明"与"该cacheName已存在实例的实际L2设置"是否冲突，冲突则告警（同一冲突只告警一次）。
     *
     * <p>背景（见 {@code docs/design/回源策略分层决策记录.md} 2.2）：某个 {@code cacheName} 的策略/TTL
     * 由<b>第一个触发创建的方法</b>决定；之后同cacheName的不同声明既不报错也不告警地失效。
     * 这是接入方最容易踩的静默错配，故在命中既有实例时比对并告警。
     *
     * <p>只比对可以精确判定的两项：
     * <ul>
     *   <li>{@code loadStrategy}：注解显式声明（非 {@code AUTO}）才比对；</li>
     *   <li>{@code logicalExpirePhysicalTtlFactor}：注解声明 {@code >= 0} 才比对，且仅在实例实际策略为
     *       {@code LOGICAL_EXPIRE} 时有意义。</li>
     * </ul>
     * <b>不比对TTL</b>：{@code Cache_L2.TTL()} 默认300，代码无法区分"未声明"与"声明了300"，
     * 直接比对会给所有没重复声明 {@code cacheL2} 的方法刷误报；需要注解引入"未声明"哨兵值后再做。
     *
     * @param annotationType   注解名（告警文案用，如 {@code @CacheAble}）
     * @param cacheName        缓存名
     * @param declaredStrategy 注解声明的策略（可为 {@code AUTO}/null）
     * @param declaredFactor   注解声明的物理TTL倍数（{@code -1} 表示未声明）
     * @param existingCache    已存在的缓存实例
     */
    protected void warnOnL2DeclarationConflict(String annotationType, String cacheName,
                                               RedisLoadStrategyEnum declaredStrategy, int declaredFactor,
                                               Cache existingCache) {
        // 快路径：注解没有显式声明任何L2设置（最常见），零开销返回
        boolean strategyDeclared = declaredStrategy != null && !declaredStrategy.needResolve();
        if (!strategyDeclared && declaredFactor < 0) {
            return;
        }
        RedissonRBucketCache actualL2 = resolveRedissonL2(existingCache);
        if (actualL2 == null) {
            return;
        }
        String mismatch = describeL2Mismatch(actualL2, declaredStrategy, declaredFactor);
        if (mismatch == null) {
            return;
        }
        if (warnedDeclarationConflicts.size() >= MAX_WARNED_CONFLICTS) {
            warnedDeclarationConflicts.clear();
        }
        if (!warnedDeclarationConflicts.add(cacheName + '|' + mismatch)) {
            return;
        }
        log.warn("[{}] L2 declaration ignored: cacheName={} was already initialized, " +
                        "later declarations do not take effect; {}. "
                        + "一个cacheName的策略/倍数由首次创建它的方法决定，需要不同设置请拆分cacheName。",
                annotationType, cacheName, mismatch);
    }

    /**
     * 描述声明与实际设置的差异（纯函数，便于单测）。
     *
     * @param actual           实际的L2缓存
     * @param declaredStrategy 注解声明的策略（{@code AUTO}/null视为未声明）
     * @param declaredFactor   注解声明的倍数（{@code <0} 视为未声明）
     * @return 差异描述；无差异/无法判定时返回 {@code null}
     */
    static String describeL2Mismatch(RedissonRBucketCache actual,
                                     RedisLoadStrategyEnum declaredStrategy, int declaredFactor) {
        if (actual == null) {
            return null;
        }
        RedisLoadStrategyEnum actualStrategy = actual.getLoadStrategy();
        StringBuilder sb = new StringBuilder();
        if (declaredStrategy != null && !declaredStrategy.needResolve() && declaredStrategy != actualStrategy) {
            sb.append("declared loadStrategy=").append(declaredStrategy)
                    .append(" but actual=").append(actualStrategy);
        }
        // 倍数只在实际策略为逻辑过期时才有意义，避免无关告警
        if (declaredFactor >= 0 && actualStrategy == RedisLoadStrategyEnum.LOGICAL_EXPIRE) {
            int actualFactor = actual.getLogicalExpirePhysicalTtlFactor();
            if (declaredFactor != actualFactor) {
                if (sb.length() > 0) {
                    sb.append("; ");
                }
                sb.append("declared logicalExpirePhysicalTtlFactor=").append(declaredFactor)
                        .append(" but actual=").append(actualFactor);
            }
        }
        return sb.length() == 0 ? null : sb.toString();
    }

    /** 从缓存实例解析出Redisson L2（组合缓存取其内层L2；L1-only返回null）。 */
    private static RedissonRBucketCache resolveRedissonL2(Cache cache) {
        if (cache instanceof RedissonRBucketCache) {
            return (RedissonRBucketCache) cache;
        }
        if (cache instanceof CompositeCache) {
            L2Cache l2 = ((CompositeCache) cache).getL2Cache();
            return (l2 instanceof RedissonRBucketCache) ? (RedissonRBucketCache) l2 : null;
        }
        return null;
    }
}
