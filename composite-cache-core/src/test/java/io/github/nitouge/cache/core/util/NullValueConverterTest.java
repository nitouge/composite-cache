package io.github.nitouge.cache.core.util;

import io.github.nitouge.cache.core.wrapper.NullValueWrapper;
import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/**
 * {@link NullValueConverter} 回归测试。
 *
 * <p>历史bug：{@code fromStoreValue} 只在 {@code allowNullValues=true} 时才把 {@link NullValueWrapper}
 * 还原为 {@code null}。当写入方开启空值缓存、读取方关闭时（滚动发布、多实例配置不一致、历史残留数据），
 * 业务会直接拿到框架内部的 {@code _NULL_} 占位对象，强转业务类型时 {@code ClassCastException}。
 */
public class NullValueConverterTest {

    @Test
    public void fromStoreValue_nullPlaceholder_alwaysUnwrappedToNull() {
        // 无论 allowNullValues 配置如何，占位物都不得外泄
        assertThat(NullValueConverter.fromStoreValue(NullValueWrapper.NULL_VALUE_WRAPPER, true)).isNull();
        assertThat(NullValueConverter.fromStoreValue(NullValueWrapper.NULL_VALUE_WRAPPER, false)).isNull();
    }

    @Test
    public void fromStoreValue_realValue_unchanged() {
        assertThat(NullValueConverter.fromStoreValue("v", true)).isEqualTo("v");
        assertThat(NullValueConverter.fromStoreValue(null, true)).isNull();
        assertThat(NullValueConverter.fromStoreValue(null, false)).isNull();
    }

    @Test
    public void toStoreValue_nullAllowed_returnsPlaceholder() {
        assertThat(NullValueConverter.toStoreValue(null, true, "c"))
                .isInstanceOf(NullValueWrapper.class);
    }

    @Test
    public void toStoreValue_nullDisallowed_throws() {
        assertThatThrownBy(() -> NullValueConverter.toStoreValue(null, false, "c"))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("not allow null values");
    }
}
