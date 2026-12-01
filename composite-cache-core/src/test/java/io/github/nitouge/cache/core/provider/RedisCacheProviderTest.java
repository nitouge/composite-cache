package io.github.nitouge.cache.core.provider;

import io.github.nitouge.cache.core.config.CacheConfig;
import io.github.nitouge.cache.core.config.setting.CacheSetting;
import io.github.nitouge.cache.core.config.setting.L2CacheSetting;
import io.github.nitouge.cache.core.impl.level2.RedissonRBucketCache;
import org.junit.jupiter.api.Test;
import org.redisson.api.RedissonClient;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.mock;

/**
 * Provider 装配的 fail-fast 回归测试（C5-3 / C5-5）。
 *
 * <p>要点：无 RedissonClient 时由 {@link CacheProviderHolder} 不创建 L2 provider 并统一降级；
 * 而"直接 new RedisCacheProvider 但忘记注入 client"属于装配错误，必须 fail-fast，
 * 而不是返回 null 让上层在更晚的位置 NPE。
 */
public class RedisCacheProviderTest {

    private CacheSetting validSetting() {
        CacheSetting setting = new CacheSetting();
        setting.setL2CacheSetting(new L2CacheSetting());
        return setting;
    }

    @Test
    public void build_nullCacheSetting_shouldFailFast() {
        RedisCacheProvider provider = new RedisCacheProvider(new CacheConfig());

        assertThatThrownBy(() -> provider.build("c", null))
                .isInstanceOf(IllegalArgumentException.class);
    }

    @Test
    public void build_missingL2Setting_shouldFailFast() {
        RedisCacheProvider provider = new RedisCacheProvider(new CacheConfig());

        assertThatThrownBy(() -> provider.build("c", new CacheSetting()))
                .isInstanceOf(IllegalArgumentException.class);
    }

    @Test
    public void build_withoutRedissonClient_shouldFailFast() {
        RedisCacheProvider provider = new RedisCacheProvider(new CacheConfig());

        assertThatThrownBy(() -> provider.build("c", validSetting()))
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("RedissonClient");
    }

    @Test
    public void build_withClient_shouldCreateL2Cache() {
        RedisCacheProvider provider = new RedisCacheProvider(new CacheConfig());
        provider.setActualCacheClient(mock(RedissonClient.class));

        assertThat(provider.build("c", validSetting())).isInstanceOf(RedissonRBucketCache.class);
    }
}
