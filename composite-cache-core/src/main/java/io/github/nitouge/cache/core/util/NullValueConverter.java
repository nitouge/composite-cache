package io.github.nitouge.cache.core.util;

import io.github.nitouge.cache.core.wrapper.NullValueWrapper;

/**
 * NullValue工具类
 */
public class NullValueConverter {

    /**
     * 转换为存储值
     */
    public static Object toStoreValue(Object useValue, boolean allowNullValues, String cacheName) {
        if (useValue == null) {
            if (allowNullValues) {
                return NullValueWrapper.NULL_VALUE_WRAPPER;
            }
            throw new IllegalArgumentException("Cache '" + cacheName + "' is configured to not allow null values but null was provided");
        }
        return useValue;
    }

    /**
     * 从存储值解析为具体值。
     *
     * <p>{@link NullValueWrapper} 是框架内部的"空值占位"实现细节，<b>任何配置下都不应外泄给业务</b>：
     * 只要读到的是占位物就还原为 {@code null}。若按 {@code allowNullValues} 判断，
     * 当写入方开启空值缓存、读取方关闭（滚动发布/多实例配置不一致/历史数据残留）时，
     * 业务会直接拿到 {@code _NULL_} 占位对象，强转业务类型时 {@code ClassCastException}。
     */
    public static Object fromStoreValue(Object storeValue, boolean allowNullValues) {
        if (storeValue instanceof NullValueWrapper) {
            return null;
        }
        return storeValue;
    }
}
