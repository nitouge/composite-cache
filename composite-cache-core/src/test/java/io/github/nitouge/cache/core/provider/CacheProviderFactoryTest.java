package io.github.nitouge.cache.core.provider;

import io.github.nitouge.cache.core.config.CacheConfig;
import io.github.nitouge.cache.core.consts.enums.CacheTypeEnum;
import io.github.nitouge.cache.core.provider.factory.CacheProviderFactory;
import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/**
 * {@link CacheProviderFactory} 的 fail-fast 与分派测试（C5-5）。
 */
public class CacheProviderFactoryTest {

    @Test
    public void nullCacheType_shouldFailFast() {
        assertThatThrownBy(() -> CacheProviderFactory.getCacheProvider(null, new CacheConfig()))
                .isInstanceOf(IllegalArgumentException.class);
    }

    @Test
    public void shouldCreateProviderPerType() {
        CacheConfig config = new CacheConfig();

        assertThat(CacheProviderFactory.getCacheProvider(CacheTypeEnum.CAFFEINE, config))
                .isInstanceOf(CaffeineCacheProvider.class);
        assertThat(CacheProviderFactory.getCacheProvider(CacheTypeEnum.GUAVA, config))
                .isInstanceOf(GuavaCacheProvider.class);
        assertThat(CacheProviderFactory.getCacheProvider(CacheTypeEnum.REDIS, config))
                .isInstanceOf(RedisCacheProvider.class);
    }
}
