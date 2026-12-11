package io.github.nitouge.cache.annotation.aspect;

import io.github.nitouge.cache.annotation.BatchCacheAble;
import io.github.nitouge.cache.annotation.CacheEvict;
import io.github.nitouge.cache.annotation.CachePut;
import io.github.nitouge.cache.annotation.exception.CacheAnnotationException;
import io.github.nitouge.cache.core.api.Cache;
import io.github.nitouge.cache.core.api.CacheManager;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.aop.aspectj.annotation.AspectJProxyFactory;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.function.Function;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyBoolean;
import static org.mockito.ArgumentMatchers.anyMap;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

/**
 * 注解层异常语义回归测试。
 *
 * <p>历史bug（{@link CompositeAspect} 的 @CachePut / @CacheEvict 与 {@link BatchCacheAspect}）：
 * <ol>
 *   <li>业务方法自身抛出的异常被 {@code joinPoint.proceed()} 包在缓存 try 块里，被错误改写为
 *       {@code CacheAnnotationException("缓存操作失败")}——业务异常类型丢失（事务回滚规则、全局异常映射、
 *       重试策略全部失效），且与 @CacheAble 的语义不一致。</li>
 *   <li>{@code @CachePut}/{@code @CacheEvict} 的 {@code ignoreException} 在单注解路径上根本没被读取，
 *       缓存不可用时把业务带崩。</li>
 *   <li>{@code @BatchCacheAble} 的 {@code ignoreException=true} 兜底会<b>再次执行</b>业务方法，
 *       写出类方法被重复调用、副作用翻倍。</li>
 * </ol>
 */
public class AnnotationExceptionSemanticsTest {

    private Cache cache;
    private CompositeAspect compositeAspect;
    private BatchCacheAspect batchAspect;

    @BeforeEach
    public void setUp() {
        cache = mock(Cache.class);
        CacheManager cacheManager = mock(CacheManager.class);
        when(cacheManager.getCache(anyString())).thenReturn(cache);

        // 模拟真实缓存行为：批量读未命中时把未命中的key交给valueLoader回源
        when(cache.batchGetOrLoad(anyMap(), any(), anyBoolean())).thenAnswer(inv -> {
            Map<Object, Object> keyMap = inv.getArgument(0);
            Function<List<Object>, Map<Object, Object>> loader = inv.getArgument(1);
            return new LinkedHashMap<>(loader.apply(new ArrayList<>(keyMap.keySet())));
        });

        compositeAspect = new CompositeAspect();
        compositeAspect.cacheManager = cacheManager;

        batchAspect = new BatchCacheAspect();
        batchAspect.cacheManager = cacheManager;
    }

    @SuppressWarnings("unchecked")
    private <T> T proxy(AbstractCacheAspect aspect, T target) {
        AspectJProxyFactory factory = new AspectJProxyFactory(target);
        factory.addAspect(aspect);
        return (T) factory.getProxy();
    }

    // ===== 业务方法异常必须原样透出（@CachePut / @CacheEvict）=====

    public static class PutFailingService {
        int calls = 0;

        @CachePut(cacheName = "p", keyExpr = "'k'", ignoreException = true)
        public String failing() {
            calls++;
            throw new IllegalStateException("boom");
        }
    }

    public static class EvictFailingService {
        int calls = 0;

        @CacheEvict(cacheName = "e", keyExpr = "'k'", ignoreException = true)
        public String failing() {
            calls++;
            throw new IllegalStateException("boom");
        }
    }

    @Test
    public void cachePut_whenBusinessMethodThrows_propagatesOriginalException() {
        PutFailingService target = new PutFailingService();

        assertThatThrownBy(() -> proxy(compositeAspect, target).failing())
                .isInstanceOf(IllegalStateException.class)
                .hasMessage("boom");
        assertThat(target.calls).isEqualTo(1);
    }

    @Test
    public void cacheEvict_whenBusinessMethodThrows_propagatesOriginalException() {
        EvictFailingService target = new EvictFailingService();

        assertThatThrownBy(() -> proxy(compositeAspect, target).failing())
                .isInstanceOf(IllegalStateException.class)
                .hasMessage("boom");
        assertThat(target.calls).isEqualTo(1);
    }

    // ===== 缓存基础设施失败必须按 ignoreException 处理 =====

    public static class PutTolerantService {
        @CachePut(cacheName = "p", keyExpr = "'k'", ignoreException = true)
        public String run() {
            return "v";
        }
    }

    public static class PutStrictService {
        int calls = 0;

        @CachePut(cacheName = "p", keyExpr = "'k'", ignoreException = false)
        public String run() {
            calls++;
            return "v";
        }
    }

    public static class EvictTolerantService {
        int calls = 0;

        @CacheEvict(cacheName = "e", keyExpr = "'k'", ignoreException = true)
        public String run() {
            calls++;
            return "v";
        }
    }

    public static class EvictStrictService {
        int calls = 0;

        @CacheEvict(cacheName = "e", keyExpr = "'k'", ignoreException = false)
        public String run() {
            calls++;
            return "v";
        }
    }

    @Test
    public void cachePut_whenCacheFails_respectsIgnoreException() {
        doThrow(new RuntimeException("cache down")).when(cache).put(any(), any());

        // ignoreException=true（默认）：缓存写失败不应影响业务返回值
        assertThat(proxy(compositeAspect, new PutTolerantService()).run()).isEqualTo("v");

        // ignoreException=false：抛缓存异常（业务方法仍只执行一次）
        PutStrictService strict = new PutStrictService();
        assertThatThrownBy(() -> proxy(compositeAspect, strict).run())
                .isInstanceOf(CacheAnnotationException.class);
        assertThat(strict.calls).isEqualTo(1);
    }

    @Test
    public void cacheEvict_whenCacheFails_respectsIgnoreException() {
        doThrow(new RuntimeException("cache down")).when(cache).evict(any());

        // ignoreException=true（默认）：删除失败只告警，业务方法照常执行且只执行一次
        EvictTolerantService tolerant = new EvictTolerantService();
        assertThat(proxy(compositeAspect, tolerant).run()).isEqualTo("v");
        assertThat(tolerant.calls).isEqualTo(1);

        // ignoreException=false：抛缓存异常，业务方法不执行
        EvictStrictService strict = new EvictStrictService();
        assertThatThrownBy(() -> proxy(compositeAspect, strict).run())
                .isInstanceOf(CacheAnnotationException.class);
        assertThat(strict.calls).isZero();
    }

    // ===== @BatchCacheAble：业务方法异常不得触发二次执行 =====

    public static class BatchFailingService {
        int calls = 0;

        @BatchCacheAble(cacheName = "b", keyExtractor = "#result", ignoreException = true)
        public List<String> load(List<String> ids) {
            calls++;
            throw new IllegalStateException("db down");
        }
    }

    @Test
    public void batchCacheAble_whenBusinessMethodThrows_executesOnce_andPropagatesOriginalException() {
        BatchFailingService target = new BatchFailingService();
        BatchFailingService proxy = proxy(batchAspect, target);

        assertThatThrownBy(() -> proxy.load(Arrays.asList("a", "b")))
                .isInstanceOf(IllegalStateException.class)
                .hasMessage("db down");
        // 关键：不能因为 ignoreException 兜底再跑一次（写出类方法会重复落库）
        assertThat(target.calls).isEqualTo(1);
    }
}
