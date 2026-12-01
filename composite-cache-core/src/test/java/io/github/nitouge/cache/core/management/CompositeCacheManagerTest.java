package io.github.nitouge.cache.core.management;

import io.github.nitouge.cache.core.api.Cache;
import io.github.nitouge.cache.core.config.CacheConfig;
import io.github.nitouge.cache.core.config.setting.CacheSetting;
import io.github.nitouge.cache.core.config.setting.L1CacheSetting;
import io.github.nitouge.cache.core.consts.enums.CacheModeEnum;
import io.github.nitouge.cache.core.consts.enums.CacheTypeEnum;
import io.github.nitouge.cache.core.impl.base.AbstractL1Cache;
import io.github.nitouge.cache.core.impl.level1.CaffeineCache;
import org.junit.jupiter.api.Test;

import java.lang.reflect.Field;
import java.util.concurrent.TimeUnit;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * {@link CompositeCacheManager} 的装配/销毁回归测试（C6-3）。
 *
 * <p>覆盖此前完全无测试的两条核心路径：
 * <ul>
 *   <li>同名缓存只创建一次（computeIfAbsent 去重）；dynamic=false / setting=null 时不创建</li>
 *   <li>destroy() 会逐缓存释放周期任务（C14-1：动态缓存的任务/对象泄漏）</li>
 * </ul>
 */
public class CompositeCacheManagerTest {

    private CacheConfig l1Config() {
        CacheConfig config = new CacheConfig();
        config.setInstanceId("test-instance");
        config.setCacheMode(CacheModeEnum.L1);
        config.setDynamic(true);
        config.getComposite().setL1CacheType(CacheTypeEnum.CAFFEINE);
        config.getCaffeine().setManualCache(true);
        return config;
    }

    private CacheSetting l1Setting() {
        L1CacheSetting l1 = new L1CacheSetting();
        l1.setMaximumSize(100L);
        l1.setExpireTime(60L);
        l1.setExpireTimeUnit(TimeUnit.SECONDS);

        CacheSetting setting = new CacheSetting();
        setting.setCacheModeEnum(CacheModeEnum.L1);
        setting.setL1CacheSetting(l1);
        return setting;
    }

    @Test
    public void getMissingCache_shouldCreateOnlyOncePerName() {
        CompositeCacheManager manager = new CompositeCacheManager(l1Config(), null);
        manager.afterPropertiesSet();
        try {
            Cache first = manager.getMissingCache("c1", l1Setting());
            Cache second = manager.getMissingCache("c1", l1Setting());

            assertThat(first).isInstanceOf(CaffeineCache.class);
            assertThat(second).isSameAs(first);
            assertThat(manager.getCacheNames()).contains("c1");
        } finally {
            manager.destroy();
        }
    }

    @Test
    public void getMissingCache_whenSettingNullOrNotDynamic_shouldReturnNull() {
        CacheConfig config = l1Config();
        CompositeCacheManager manager = new CompositeCacheManager(config, null);

        assertThat(manager.getMissingCache("c1", null)).isNull();

        config.setDynamic(false);
        assertThat(manager.getMissingCache("c2", l1Setting())).isNull();
    }

    @Test
    public void destroy_shouldReleasePerCacheBackgroundTasks() throws Exception {
        CompositeCacheManager manager = new CompositeCacheManager(l1Config(), null);
        manager.afterPropertiesSet();

        Cache cache = manager.getMissingCache("c1", l1Setting());
        assertThat(cache).isInstanceOf(CaffeineCache.class);

        Field futureField = AbstractL1Cache.class.getDeclaredField("nullValueClearFuture");
        futureField.setAccessible(true);
        assertThat(futureField.get(cache)).isNotNull();

        manager.destroy();

        // C14-1：destroy 后该缓存注册的周期任务已被取消并置空
        assertThat(futureField.get(cache)).isNull();
    }
}
