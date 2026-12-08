package io.github.nitouge.cache.core.wrapper;

import lombok.AccessLevel;
import lombok.NoArgsConstructor;

import java.io.Serializable;

/**
 * 防穿透用的"空值占位"无状态单例：用于缓存"查无结果"这一事实，
 * 使后续相同key的查询命中该占位值而直接返回空，拦截对底层数据源的重复回源。
 *
 * <p>{@link Serializable} 以便随缓存值在L2等场景下序列化；其 {@link #equals(Object) equals} 按类型相等，
 * 故反序列化产生的新实例与单例语义等价。
 *
 */
@NoArgsConstructor(access = AccessLevel.PRIVATE)
public class NullValueWrapper implements Serializable {

    /** 全局共享的空值占位单例。 */
    public static final NullValueWrapper NULL_VALUE_WRAPPER = new NullValueWrapper();


    /** 固定标记值的hash，所有空值占位彼此等价。 */
    @Override
    public int hashCode() {
        return NullValueWrapper.class.hashCode();
    }

    /** 同类占位即相等（不比较内容）。 */
    @Override
    public boolean equals(Object obj) {
        // NullValue为无状态单例语义：任意NullValueWrapper实例彼此相等（含反序列化产生的新实例），
        // 但与null不相等（遵守Object.equals契约：x.equals(null)必须为false）。
        return obj instanceof NullValueWrapper;
    }

    /** 调试输出：标记为空值占位。 */
    @Override
    public String toString() {
        return "_NULL_";
    }
}
