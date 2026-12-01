package io.github.nitouge.cache.core.spi;

import com.github.benmanes.caffeine.cache.Cache;
import io.github.nitouge.cache.core.api.CacheSyncPolicy;
import io.github.nitouge.cache.core.api.L2Cache;
import io.github.nitouge.cache.core.loader.task.LoadValueTask;

import java.util.concurrent.Callable;

/**
 * 缓存加载器（<b>内部 SPI</b>）。
 *
 * <p>由框架内部（provider / AbstractL1Cache / 加载链路）实现与调用；<b>业务方请勿实现或直接依赖</b>，
 * 该接口不保证向后兼容。原位于对外 {@code api} 包，已迁至 {@code spi} 以免被误当作扩展点（C15-3）。
 *
 * <p>泛型口径：{@code K}/{@code V} 分别对应 key/value 类型（框架内统一实例化为 {@code Object}），
 * 不再出现 {@code getValueLoaderTask(K)} 与 {@code addValueLoaderTask(Object)} 混用的情况。
 *
 * @param <K> key 类型
 * @param <V> value 类型
 */
public interface CacheLoader<K, V> {

    LoadValueTask getValueLoaderTask(K key);

    /**
     * 设置加载数据的处理器。
     * <p>注：在获取缓存时动态设置 valueLoader，以达到"不同缓存调用不同加载逻辑"的目的。
     */
    void addValueLoaderTask(K key, Callable<?> valueLoader);

    /**
     * 删除 valueLoader
     */
    void removeValueLoaderTask(K key);

    /**
     * 设置二级缓存
     */
    void setL2Cache(L2Cache l2Cache);

    /**
     * 设置缓存过期策略
     */
    void setCacheSyncPolicy(CacheSyncPolicy<?> cacheSyncPolicy);

    /**
     * 设置是否存储空值
     */
    void setAllowNullValues(boolean allowNullValues);

    /**
     * 存放 NullValue 的缓存，用于控制 NullValue 对象的有效时间。
     *
     * <p>强类型：实现方不再需要 {@code instanceof} 静默兜底，接线错误会在编译期暴露（C4-4）。
     */
    void setNullValueCache(Cache<Object, Integer> nullValueCache);

    /**
     * 计算或检索与 {@code key} 对应的值
     */
    V load(K key);
}
