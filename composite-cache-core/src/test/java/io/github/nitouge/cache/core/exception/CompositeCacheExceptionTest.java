package io.github.nitouge.cache.core.exception;

import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * {@link CompositeCacheException} 消息拼装回归测试（C15-6）。
 *
 * <p>异常消息是线上排障的主要线索：带 cacheName/cacheKey 的构造器必须把两者拼进消息，
 * 单 message 构造器不应凭空加前缀；任一字段为 null 时对应前缀应省略。
 */
public class CompositeCacheExceptionTest {

    @Test
    public void message_shouldIncludeCacheNameAndKey() {
        CompositeCacheException ex = new CompositeCacheException("user", "u:1", "load failed");

        assertThat(ex.getMessage()).isEqualTo("[cacheName=user] [key=u:1] load failed");
        assertThat(ex.getCacheName()).isEqualTo("user");
        assertThat(ex.getCacheKey()).isEqualTo("u:1");
    }

    @Test
    public void message_nullCacheNameOrKey_shouldOmitPlaceholder() {
        assertThat(new CompositeCacheException(null, "u:1", "boom").getMessage())
                .isEqualTo("[key=u:1] boom");
        assertThat(new CompositeCacheException("user", null, "boom").getMessage())
                .isEqualTo("[cacheName=user] boom");
    }

    @Test
    public void singleMessageConstructor_shouldNotAddPrefix() {
        CompositeCacheException ex = new CompositeCacheException("plain");

        assertThat(ex.getMessage()).isEqualTo("plain");
        assertThat(ex.getCode()).isZero();
        assertThat(ex.getCacheName()).isNull();
        assertThat(ex.getCacheKey()).isNull();
    }
}
