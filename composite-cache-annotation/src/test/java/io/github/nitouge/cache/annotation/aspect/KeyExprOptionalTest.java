package io.github.nitouge.cache.annotation.aspect;

import io.github.nitouge.cache.annotation.CacheAble;
import io.github.nitouge.cache.annotation.CacheEvict;
import io.github.nitouge.cache.annotation.CachePut;
import io.github.nitouge.cache.core.api.Cache;
import io.github.nitouge.cache.core.api.CacheManager;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.aop.aspectj.annotation.AspectJProxyFactory;

import java.util.concurrent.Callable;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * {@code keyExpr} 可省略（回退到 {@code CacheKeyGenerator}）的回归测试。
 *
 * <p>历史bug：{@code AnnotationConfigValidator} 把 {@code keyExpr} 当<b>必填</b>，
 * 而三个注解都把它声明为可选（{@code default ""}）并在切面 {@code resolveKey} 里实现了
 * {@code 类名:方法名:参数} 的兜底。校验位于切面try块之外，于是
 * {@code @CacheAble(cacheName="user")} 这种合法写法每次调用都抛 {@code CacheAnnotationException}、
 * 业务方法根本不执行（{@code @Caches} 内还会被 {@code ignoreException} 再执行一次）。
 */
public class KeyExprOptionalTest {

    private Cache cache;
    private CompositeAspect aspect;

    @BeforeEach
    @SuppressWarnings("unchecked")
    public void setUp() {
        cache = mock(Cache.class);
        CacheManager cacheManager = mock(CacheManager.class);
        when(cacheManager.getCache(anyString())).thenReturn(cache);
        when(cache.get(any(), any(Callable.class))).thenAnswer(inv -> {
            Callable<?> c = inv.getArgument(1);
            return c.call();
        });
        aspect = new CompositeAspect();
        aspect.cacheManager = cacheManager;
    }

    @SuppressWarnings("unchecked")
    private <T> T proxy(T target) {
        AspectJProxyFactory factory = new AspectJProxyFactory(target);
        factory.addAspect(aspect);
        return (T) factory.getProxy();
    }

    public static class NoKeyExprService {
        int ableCalls = 0;
        int evictCalls = 0;

        @CacheAble(cacheName = "user")
        public String read(Long id) {
            ableCalls++;
            return "v" + id;
        }

        @CacheEvict(cacheName = "user")
        public void delete(Long id) {
            evictCalls++;
        }
    }

    @Test
    public void cacheAble_withoutKeyExpr_usesKeyGeneratorFallback() {
        NoKeyExprService target = new NoKeyExprService();
        NoKeyExprService proxy = proxy(target);

        assertThat(proxy.read(1L)).isEqualTo("v1");
        assertThat(target.ableCalls).isEqualTo(1);

        // 回退key应为 类名:方法名:参数（CUSTOM策略）
        ArgumentCaptor<Object> keyCaptor = ArgumentCaptor.forClass(Object.class);
        verify(cache).get(keyCaptor.capture(), any(Callable.class));
        assertThat(String.valueOf(keyCaptor.getValue())).contains("NoKeyExprService").contains("read");
    }

    public static class PutWithoutKeyExprService {
        @CachePut(cacheName = "user")
        public String write(Long id) {
            return "v" + id;
        }
    }

    @Test
    public void cachePut_withoutKeyExpr_usesKeyGeneratorFallback() {
        PutWithoutKeyExprService proxy = proxy(new PutWithoutKeyExprService());

        assertThat(proxy.write(2L)).isEqualTo("v2");

        ArgumentCaptor<Object> keyCaptor = ArgumentCaptor.forClass(Object.class);
        verify(cache).put(keyCaptor.capture(), any());
        assertThat(String.valueOf(keyCaptor.getValue())).contains("PutWithoutKeyExprService").contains("write");
    }

    @Test
    public void cacheEvict_withoutKeyExpr_usesKeyGeneratorFallback() {
        NoKeyExprService target = new NoKeyExprService();
        NoKeyExprService proxy = proxy(target);

        proxy.delete(3L);
        assertThat(target.evictCalls).isEqualTo(1);

        ArgumentCaptor<Object> keyCaptor = ArgumentCaptor.forClass(Object.class);
        verify(cache).evict(keyCaptor.capture());
        assertThat(String.valueOf(keyCaptor.getValue())).contains("NoKeyExprService").contains("delete");
    }
}
