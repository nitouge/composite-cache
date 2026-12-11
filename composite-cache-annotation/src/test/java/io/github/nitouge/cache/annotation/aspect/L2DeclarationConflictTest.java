package io.github.nitouge.cache.annotation.aspect;

import io.github.nitouge.cache.annotation.CacheAble;
import io.github.nitouge.cache.annotation.Cache_L2;
import io.github.nitouge.cache.core.api.CacheManager;
import io.github.nitouge.cache.core.consts.enums.RedisLoadStrategyEnum;
import io.github.nitouge.cache.core.impl.CompositeCache;
import io.github.nitouge.cache.core.impl.level2.RedissonRBucketCache;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.aop.aspectj.annotation.AspectJProxyFactory;

import java.util.concurrent.Callable;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.atLeastOnce;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * 「创建期声明冲突」检测回归测试。
 *
 * <p>背景：某个 {@code cacheName} 的 L2 策略/倍数由<b>第一个触发创建它的方法</b>决定，之后同 cacheName
 * 的其它声明既不报错也不告警地失效（{@code docs/design/回源策略分层决策记录.md} 2.2）。
 * 这里验证：
 * <ul>
 *   <li>只有能精确判定的项才告警（显式策略、显式倍数），{@code AUTO}/{@code -1} 不误报；</li>
 *   <li>倍数仅在实际策略为 {@code LOGICAL_EXPIRE} 时才比对（其它策略下倍数无意义）；</li>
 *   <li>注解切面在"命中既有实例"时确实执行了这项检查。</li>
 * </ul>
 */
public class L2DeclarationConflictTest {

    private RedissonRBucketCache l2;
    private CompositeCache compositeCache;
    private CompositeAspect aspect;

    @BeforeEach
    public void setUp() {
        l2 = mock(RedissonRBucketCache.class);
        compositeCache = mock(CompositeCache.class);
        when(compositeCache.getL2Cache()).thenReturn(l2);

        CacheManager cacheManager = mock(CacheManager.class);
        when(cacheManager.getCache(anyString())).thenReturn(compositeCache);

        aspect = new CompositeAspect();
        aspect.cacheManager = cacheManager;
    }

    @SuppressWarnings("unchecked")
    private <T> T proxy(T target) {
        AspectJProxyFactory factory = new AspectJProxyFactory(target);
        factory.addAspect(aspect);
        return (T) factory.getProxy();
    }

    // ===== 纯函数：声明与实际设置的差异判定 =====

    @Test
    public void mismatch_whenDeclaredStrategyDiffersFromActual() {
        when(l2.getLoadStrategy()).thenReturn(RedisLoadStrategyEnum.NONE);

        String mismatch = AbstractCacheAspect.describeL2Mismatch(l2, RedisLoadStrategyEnum.LOGICAL_EXPIRE, -1);

        assertThat(mismatch).contains("loadStrategy").contains("LOGICAL_EXPIRE").contains("NONE");
    }

    @Test
    public void noMismatch_whenStrategyOnlyDeclaredAsAuto() {
        when(l2.getLoadStrategy()).thenReturn(RedisLoadStrategyEnum.LOGICAL_EXPIRE);

        // AUTO/-1 表示"未声明"：不得因为其它方法没重复声明就告警
        assertThat(AbstractCacheAspect.describeL2Mismatch(l2, RedisLoadStrategyEnum.AUTO, -1)).isNull();
        assertThat(AbstractCacheAspect.describeL2Mismatch(l2, null, -1)).isNull();
    }

    @Test
    public void noMismatch_whenDeclaredStrategyMatchesActual() {
        when(l2.getLoadStrategy()).thenReturn(RedisLoadStrategyEnum.LOCK);

        assertThat(AbstractCacheAspect.describeL2Mismatch(l2, RedisLoadStrategyEnum.LOCK, -1)).isNull();
    }

    @Test
    public void mismatch_whenFactorDiffersUnderLogicalExpire() {
        when(l2.getLoadStrategy()).thenReturn(RedisLoadStrategyEnum.LOGICAL_EXPIRE);
        when(l2.getLogicalExpirePhysicalTtlFactor()).thenReturn(2);

        String mismatch = AbstractCacheAspect.describeL2Mismatch(l2, RedisLoadStrategyEnum.AUTO, 0);

        assertThat(mismatch).contains("logicalExpirePhysicalTtlFactor").contains("0").contains("2");
    }

    @Test
    public void noMismatch_whenFactorMatches() {
        when(l2.getLoadStrategy()).thenReturn(RedisLoadStrategyEnum.LOGICAL_EXPIRE);
        when(l2.getLogicalExpirePhysicalTtlFactor()).thenReturn(2);

        assertThat(AbstractCacheAspect.describeL2Mismatch(l2, null, 2)).isNull();
    }

    @Test
    public void noMismatch_whenFactorDeclaredButActualStrategyIsNotLogicalExpire() {
        when(l2.getLoadStrategy()).thenReturn(RedisLoadStrategyEnum.NONE);

        // 非逻辑过期策略下倍数无意义，不为它告警
        assertThat(AbstractCacheAspect.describeL2Mismatch(l2, RedisLoadStrategyEnum.NONE, 3)).isNull();
    }

    // ===== 切面接线：命中既有实例时确实执行检查 =====

    public static class DeclaredStrategyService {
        @CacheAble(cacheName = "user", keyExpr = "'k'",
                cacheL2 = @Cache_L2(loadStrategy = RedisLoadStrategyEnum.LOGICAL_EXPIRE))
        public String read() {
            return "v";
        }
    }

    @SuppressWarnings("unchecked")
    @Test
    public void cacheAble_whenInstanceExists_checksDeclarationConflict() {
        when(l2.getLoadStrategy()).thenReturn(RedisLoadStrategyEnum.NONE);
        when(compositeCache.get(any(), any(Callable.class))).thenAnswer(inv -> {
            Callable<?> c = inv.getArgument(1);
            return c.call();
        });

        DeclaredStrategyService proxy = proxy(new DeclaredStrategyService());

        // 声明与实例不一致：业务照常返回（只是告警），但检查必须真的执行过
        assertThat(proxy.read()).isEqualTo("v");
        verify(l2, atLeastOnce()).getLoadStrategy();
    }
}
