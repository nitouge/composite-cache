package io.github.nitouge.cache.annotation.aspect;

import io.github.nitouge.cache.annotation.BatchCacheAble;
import io.github.nitouge.cache.annotation.Cache_L1;
import io.github.nitouge.cache.annotation.Cache_L2;
import io.github.nitouge.cache.annotation.exception.AnnotationExceptionFactory;
import io.github.nitouge.cache.annotation.exception.CacheAnnotationException;
import io.github.nitouge.cache.annotation.validation.AnnotationConfigValidator;
import io.github.nitouge.cache.core.api.Cache;
import io.github.nitouge.cache.core.config.setting.CacheSetting;
import io.github.nitouge.cache.core.config.setting.L1CacheSetting;
import io.github.nitouge.cache.core.config.setting.L2CacheSetting;
import lombok.extern.slf4j.Slf4j;
import org.aspectj.lang.ProceedingJoinPoint;
import org.aspectj.lang.annotation.Around;
import org.aspectj.lang.annotation.Aspect;
import org.aspectj.lang.annotation.Pointcut;
import org.springframework.core.DefaultParameterNameDiscoverer;
import org.springframework.core.ParameterNameDiscoverer;
import org.springframework.util.StringUtils;

import java.lang.reflect.Array;
import java.lang.reflect.Method;
import java.util.*;
import java.util.stream.Collectors;

/**
 * 重构后的批量缓存切面处理器
 *
 * <p>拦截@BatchCacheAble注解，实现批量缓存查询和回填。
 *
 * <h3>核心功能</h3>
 * <ul>
 *   <li>批量查询缓存 - 一次性查询多个Key</li>
 *   <li>智能回源 - 只查询未命中的数据</li>
 *   <li>批量回填 - 一次性写入多个缓存</li>
 *   <li>顺序保持 - 使用LinkedHashMap保持顺序</li>
 * </ul>
 *
 * <h3>执行流程</h3>
 * <pre>
 * 输入：[1, 2, 3, 4, 5]
 *
 * 1. 批量查询缓存
 *    命中：{1: user1, 3: user3}
 *    未命中：[2, 4, 5]
 *
 * 2. 只查询未命中的ID
 *    调用方法：getUserByIds([2, 4, 5])
 *    返回：[user2, user4, user5]
 *
 * 3. 批量写入缓存
 *    写入：{2: user2, 4: user4, 5: user5}
 *
 * 4. 合并结果并按原始顺序返回
 *    返回：[user1, user2, user3, user4, user5]
 * </pre>
 *
 * <h3>性能优化</h3>
 * <ul>
 *   <li>批量操作 - 减少网络往返次数</li>
 *   <li>智能回源 - 只查询必要的数据</li>
 *   <li>顺序保持 - 使用LinkedHashMap保持顺序</li>
 * </ul>
 *
 */
@Slf4j
@Aspect
public class BatchCacheAspect extends AbstractCacheAspect {

    /** 参数名发现器：用于 {@code inputParam} 按参数名取值（SpEL由父类 {@code spelParser} 处理）。 */
    private static final ParameterNameDiscoverer PARAMETER_NAME_DISCOVERER = new DefaultParameterNameDiscoverer();

    /** 切入点：拦截标注 {@code @BatchCacheAble} 的方法。 */
    @Pointcut("@annotation(io.github.nitouge.cache.annotation.BatchCacheAble)")
    public void batchCacheAblePointcut() {
    }

    /**
     * 处理@BatchCacheAble注解
     */
    @Around("batchCacheAblePointcut()")
    public Object handleBatchCacheAble(ProceedingJoinPoint joinPoint) throws Throwable {
        long startTime = System.nanoTime();
        Method method = getMethod(joinPoint);
        String methodSignature = getShortMethodSignature(joinPoint);
        BatchCacheAble annotation = method.getAnnotation(BatchCacheAble.class);

        if (annotation == null) {
            return joinPoint.proceed();
        }

        // 验证注解配置
        AnnotationConfigValidator.validate(annotation, methodSignature);

        // 记录"业务方法是否在回源回调里自己抛了异常"，用于区分两类失败：
        //  - 业务方法自身抛错 → 原样抛出，不重试、不当作缓存故障（否则ignoreException兜底会再执行一次方法，
        //    写出类方法会重复落库/重复发消息）；
        //  - 缓存基础设施失败（key解析 / L1/L2访问等）→ 才走ignoreException降级到直接执行方法。
        final Throwable[] methodError = new Throwable[1];
        try {
            // 1.获取输入的ID列表（支持inputParam指定SpEL表达式或参数名，缺省取第一个参数）
            List<?> inputIds = extractInputIds(joinPoint.getArgs(), annotation.inputParam(),
                    method, joinPoint.getTarget());
            if (inputIds == null || inputIds.isEmpty()) {
                log.debug("[@BatchCacheAble] Input ids is empty, return empty result: method={}", methodSignature);
                // 按方法声明的返回类型返回空结果（List/Set/数组），避免固定返回emptyList与签名不符
                return adaptReturnType(Collections.emptyList(), method.getReturnType());
            }

            log.debug("[@BatchCacheAble] Start batch cache: method={}, inputSize={}",
                    methodSignature, inputIds.size()
            );

            // 2.获取或创建缓存
            Cache cache = getOrCreateCache(annotation.cacheName(), annotation);

            // 3.委托核心batchGetOrLoad：内部统一完成L1→L2→仅对未命中回源→回填L1/L2→空值缓存(防穿透)，
            //   命中/未命中指标也由核心层统一记录，避免切面重复实现且能力更弱（旧实现不缓存空值，无法防穿透）。
            Map<Object, Object> keyMap = buildKeyMap(inputIds);
            Map<Object, Object> resultMap = cache.batchGetOrLoad(
                    keyMap,
                    missedKeys -> loadTracked(joinPoint, missedKeys,
                            annotation.keyExtractor(), method, methodError),
                    annotation.returnNullValueKey());

            // 4.按原始顺序返回结果（过滤掉NullValue对应的null），并适配方法声明的返回类型
            List<Object> finalResults = convertToList(resultMap, inputIds);
            log.debug("[@BatchCacheAble] Complete: method={}, resultSize={}", methodSignature, finalResults.size());

            return adaptReturnType(finalResults, method.getReturnType());

        } catch (Exception e) {
            // 业务方法自身抛错：原样抛出（不重试、不计为缓存异常、不重复执行方法）
            if (methodError[0] != null) {
                if (methodError[0] instanceof RuntimeException) {
                    throw methodError[0];
                }
                if (methodError[0] instanceof Error) {
                    throw methodError[0];
                }
                throw new RuntimeException(methodError[0]);
            }

            // 仅缓存基础设施异常才降级
            recordException(annotation.cacheName());

            if (annotation.ignoreException()) {
                log.warn("[@BatchCacheAble] Batch cache operation failed, fallback to method execution: method={}",
                        methodSignature, e);
                return joinPoint.proceed();
            }

            throw AnnotationExceptionFactory.cacheOperationFailed(
                    "@BatchCacheAble", methodSignature, "batchGet", e);
        } finally {
            recordLatency(annotation.cacheName(), System.nanoTime() - startTime);
        }
    }

    /**
     * 提取输入的ID列表。
     *
     * <p>支持三种写法（{@code @BatchCacheAble.inputParam}，此前该属性只打warn后忽略，属于"死配置"）：
     * <ol>
     *   <li>空（默认）：使用方法第一个参数；</li>
     *   <li>以 {@code #} 开头：按SpEL求值（如 {@code #ids}、{@code #order.items}）；</li>
     *   <li>其它：按方法参数名匹配（需编译保留参数名/调试信息）。</li>
     * </ol>
     * 取到的值必须是List/Collection/Array，否则抛错（由ignoreException决定是否降级）。
     */
    private List<?> extractInputIds(Object[] args, String inputParam, Method method, Object target) {
        if (args == null || args.length == 0) {
            return null;
        }

        Object selected = null;
        if (StringUtils.hasText(inputParam)) {
            if (inputParam.startsWith("#")) {
                selected = spelParser.parseExpression(inputParam, method, args, target,
                        null, "@BatchCacheAble");
            } else {
                selected = resolveByParameterName(inputParam, method, args);
                if (selected == null) {
                    log.warn("[@BatchCacheAble] inputParam '{}' not found in method parameters, " +
                            "fallback to first parameter", inputParam);
                }
            }
        }

        if (selected == null) {
            // 默认使用第一个参数
            selected = args[0];
        }
        return toInputList(selected);
    }

    /**
     * 按参数名取值（依赖参数名可发现性，如 {@code -parameters} 或调试信息）。
     */
    private Object resolveByParameterName(String name, Method method, Object[] args) {
        String[] parameterNames = PARAMETER_NAME_DISCOVERER.getParameterNames(method);
        if (parameterNames == null) {
            return null;
        }
        for (int i = 0; i < parameterNames.length && i < args.length; i++) {
            if (name.equals(parameterNames[i])) {
                return args[i];
            }
        }
        return null;
    }

    /**
     * 归一化输入为List：List直接返回，其它Collection/数组转为List。
     */
    private List<?> toInputList(Object value) {
        if (value instanceof List) {
            return (List<?>) value;
        } else if (value instanceof Collection) {
            return new ArrayList<>((Collection<?>) value);
        } else if (value instanceof Object[]) {
            return Arrays.asList((Object[]) value);
        }
        throw new CacheAnnotationException(
                "@BatchCacheAble",
                "unknown",
                String.format("Input parameter must be List/Collection/Array, but got: %s",
                        value == null ? "null" : value.getClass().getName())
        );
    }

    /**
     * 构建Key映射（ID -> ID）
     */
    private Map<Object, Object> buildKeyMap(List<?> inputIds) {
        return inputIds.stream()
                .collect(Collectors.toMap(
                        id -> id,
                        id -> id,
                        (v1, v2) -> v1,
                        LinkedHashMap::new
                ));
    }

    /**
     * 作为核心batchGetOrLoad的值加载器：对未命中的key调用原方法回源，并按keyExtractor组装为Map。
     * <p>原方法声明的受检异常在此转为运行时异常，交由核心层与外层统一处理。
     *
     * <p>同时把"业务方法自己抛的异常"记录到 {@code methodError}：核心层的 {@code loadAndPut}
     * 会用 {@code CacheException} 包一层，若不在此留痕，外层无法区分"业务方法失败"与"缓存基础设施失败"，
     * 从而把业务异常误判为缓存故障、再执行一次方法。
     */
    private Map<Object, Object> loadTracked(ProceedingJoinPoint joinPoint, List<Object> missedKeys,
                                            String keyExtractor, Method method, Throwable[] methodError) {
        try {
            return loadFromMethod(joinPoint, missedKeys, keyExtractor, method);
        } catch (RuntimeException e) {
            methodError[0] = e;
            throw e;
        }
    }

    /**
     * 作为核心batchGetOrLoad的值加载器：对未命中的key调用原方法回源，并按keyExtractor组装为Map。
     * <p>原方法声明的受检异常在此转为运行时异常，交由核心层与外层统一处理。
     */
    private Map<Object, Object> loadFromMethod(ProceedingJoinPoint joinPoint, List<Object> missedKeys,
                                               String keyExtractor, Method method) {
        try {
            List<?> dbResults = queryDatabase(joinPoint, missedKeys);
            return extractResultMap(dbResults, keyExtractor, method, joinPoint.getArgs(), joinPoint.getTarget());
        } catch (Throwable t) {
            if (t instanceof RuntimeException) {
                throw (RuntimeException) t;
            }
            if (t instanceof Error) {
                throw (Error) t;
            }
            throw new RuntimeException(t);
        }
    }

    /**
     * 查询数据库（只查询未命中的ID）
     */
    private List<?> queryDatabase(ProceedingJoinPoint joinPoint, List<Object> missedIds) throws Throwable {
        if (missedIds.isEmpty()) {
            return Collections.emptyList();
        }

        // 修改参数为未命中的ID列表
        Object[] newArgs = joinPoint.getArgs().clone();
        newArgs[0] = missedIds;

        // 执行原方法
        Object result = joinPoint.proceed(newArgs);

        if (result instanceof List) {
            return (List<?>) result;
        } else if (result instanceof Collection) {
            return new ArrayList<>((Collection<?>) result);
        } else if (result == null) {
            return Collections.emptyList();
        } else {
            throw new CacheAnnotationException(
                    "@BatchCacheAble",
                    "unknown",
                    String.format("Method return type must be List/Collection, but got: %s", result.getClass().getName())
            );
        }
    }

    /**
     * 从结果列表中提取Key-Value映射
     */
    private Map<Object, Object> extractResultMap(List<?> results, String keyExtractor,
                                                 Method method, Object[] args, Object target) {
        Map<Object, Object> resultMap = new LinkedHashMap<>();
        for (Object result : results) {
            if (result == null) {
                continue;
            }

            try {
                // 使用SpEL表达式提取Key
                Object key = parseSpEL(
                        keyExtractor,
                        method,
                        args,
                        result,  // 使用result作为target
                        result,  // 使用result作为result
                        "@BatchCacheAble"
                );

                if (key != null) {
                    resultMap.put(key, result);
                } else {
                    log.warn("[@BatchCacheAble] Extracted key is null, skip: result={}", result);
                }

            } catch (Exception e) {
                log.error("[@BatchCacheAble] Failed to extract key: result={}, keyExtractor={}", result, keyExtractor, e);
            }
        }

        return resultMap;
    }

    /**
     * 转换为List（按原始顺序）
     */
    private List<Object> convertToList(Map<Object, Object> resultMap, List<?> originalIds) {
        return originalIds.stream()
                .map(resultMap::get)
                .filter(Objects::nonNull)
                .collect(Collectors.toList());
    }

    /**
     * 把按原始顺序组装的结果适配到方法<b>声明的返回类型</b>（List / Set / 数组），
     * 避免固定返回List与方法签名不符导致调用方ClassCastException。
     *
     * <p>规则：数组 → 按元素类型新建数组；Set子类型 → LinkedHashSet（保序）；
     * 其余（List/Collection/Iterable/Object）→ 直接返回有序List。
     */
    private Object adaptReturnType(List<Object> results, Class<?> returnType) {
        if (returnType.isArray()) {
            Class<?> componentType = returnType.getComponentType();
            Object array = Array.newInstance(componentType, results.size());
            for (int i = 0; i < results.size(); i++) {
                Array.set(array, i, results.get(i));
            }
            return array;
        }
        if (Set.class.isAssignableFrom(returnType)) {
            return new LinkedHashSet<>(results);
        }
        return results;
    }

    /**
     * 获取或创建缓存
     *
     * <p>命中既有实例时顺带做"声明冲突检查"（见 {@link #warnOnL2DeclarationConflict}）。
     */
    private Cache getOrCreateCache(String cacheName, BatchCacheAble annotation) {
        Cache cache = getCache(cacheName);

        // 如果缓存不存在，动态创建
        if (cache == null) {
            CacheSetting setting = buildCacheSetting(annotation);
            cache = cacheManager.getMissingCache(cacheName, setting);
            log.info("[@BatchCacheAble] Cache created dynamically: cacheName={}", cacheName);
        } else {
            Cache_L2 l2 = annotation.cacheL2();
            if (l2 != null) {
                warnOnL2DeclarationConflict("@BatchCacheAble", cacheName, l2.loadStrategy(),
                        l2.logicalExpirePhysicalTtlFactor(), cache);
            }
        }

        return cache;
    }

    /**
     * 构建缓存设置
     */
    private CacheSetting buildCacheSetting(BatchCacheAble annotation) {
        CacheSetting setting = new CacheSetting();
        setting.setCacheModeEnum(annotation.cacheMode());

        // L1配置
        Cache_L1 l1 = annotation.cacheL1();
        if (l1 != null) {
            L1CacheSetting l1Setting = new L1CacheSetting();
            l1Setting.setInitialCapacity(l1.initialCapacity());
            l1Setting.setMaximumSize(l1.maximumSize());
            l1Setting.setExpireTime((long) l1.TTL());
            l1Setting.setExpireTimeUnit(l1.timeUnit());
            setting.setL1CacheSetting(l1Setting);
        }

        // L2配置
        Cache_L2 l2 = annotation.cacheL2();
        if (l2 != null) {
            L2CacheSetting l2Setting = new L2CacheSetting();
            l2Setting.setExpireTime(l2.TTL());
            l2Setting.setExpireTimeUnit(l2.timeUnit());
            l2Setting.setDataType(l2.dataType());

            // 从注解读取回源策略配置
            if (l2.loadStrategy() != null && !l2.loadStrategy().needResolve()) {
                l2Setting.setLoadStrategy(l2.loadStrategy());
            }

            // 从注解读取逻辑过期物理TTL倍数
            if (l2.logicalExpirePhysicalTtlFactor() >= 0) {
                l2Setting.setLogicalExpirePhysicalTtlFactor(l2.logicalExpirePhysicalTtlFactor());
            }

            setting.setL2CacheSetting(l2Setting);
        }

        return setting;
    }
}
