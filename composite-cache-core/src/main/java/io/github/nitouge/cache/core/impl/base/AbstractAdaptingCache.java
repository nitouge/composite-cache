package io.github.nitouge.cache.core.impl.base;

import io.github.nitouge.cache.core.api.Cache;
import io.github.nitouge.cache.core.config.CacheConfig;
import io.github.nitouge.cache.core.exception.CacheException;
import io.github.nitouge.cache.core.util.NullValueConverter;
import lombok.extern.slf4j.Slf4j;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.function.Function;

/**
 * 缓存适配器抽象基类
 * 
 * <p>提供缓存的通用实现，包括批量操作、空值处理等。
 * 
 */
@Slf4j
public abstract class AbstractAdaptingCache implements Cache {

    /**
     * 默认NullValue过期时间（秒）
     */
    private static final long DEFAULT_NULL_VALUE_EXPIRE_TIME = 60L;

    /** 全局缓存配置（null值、TTL、同步等参数的来源）。 */
    protected final CacheConfig cacheConfig;

    /** 本实例标识（用于同步消息自过滤）。 */
    private final String instanceId;

    /** 缓存名，同一实例内唯一。 */
    private final String cacheName;

    /** 是否允许缓存空值（防穿透开关）。 */
    private final boolean allowNullValues;

    /** 空值占位的过期时间（秒），通常比正常值更短。 */
    private final long nullValueExpireTimeSeconds;


    public AbstractAdaptingCache(String cacheName, CacheConfig cacheConfig) {
        if (cacheName == null || cacheName.isEmpty()) {
            throw new IllegalArgumentException("cacheName cannot be null or empty");
        }
        if (cacheConfig == null) {
            throw new IllegalArgumentException("cacheConfig cannot be null");
        }
        
        this.cacheConfig = cacheConfig;
        this.instanceId = cacheConfig.getInstanceId();
        this.cacheName = cacheName;
        this.allowNullValues = cacheConfig.isAllowNullValues();
        
        long configuredExpireTime = cacheConfig.getNullValueExpireTimeSeconds();
        this.nullValueExpireTimeSeconds = configuredExpireTime > 0 ?
                configuredExpireTime : DEFAULT_NULL_VALUE_EXPIRE_TIME;
    }

    /** 是否允许缓存空值。 */
    @Override
    public boolean isAllowNullValues() {
        return this.allowNullValues;
    }

    /** 空值占位过期时间（秒）。 */
    @Override
    public long getNullValueExpireTimeSeconds() {
        return this.nullValueExpireTimeSeconds;
    }

    /** 本实例标识。 */
    @Override
    public String getInstanceId() {
        return this.instanceId;
    }

    /** 缓存名。 */
    @Override
    public String getCacheName() {
        return this.cacheName;
    }

    /** 批量"取不到就回源"：先批量读，未命中的key交给valueLoader加载并回填。 */
    @Override
    public <K, V> Map<K, V> batchGetOrLoad(Map<K, Object> keyMap,
                                           Function<List<K>, Map<K, V>> valueLoader,
                                           boolean returnNullValueKey) {
        // 1.从缓存批量获取（returnNullValueKey=true防止缓存穿透）
        Map<K, V> hitCacheMap = batchGet(keyMap, true);

        // 防不可变Map：部分实现（尤其是L2降级路径）可能返回不可变空Map，后续putAll会抛
        // UnsupportedOperationException，恰好在Redis不可用、最需要回源时把批量读打挂。
        hitCacheMap = (hitCacheMap == null || hitCacheMap.isEmpty())
                ? new HashMap<>()
                : new HashMap<>(hitCacheMap);

        // 2.计算未命中的key
        Map<K, Object> missedKeys = calculateMissedKeys(keyMap, hitCacheMap);

        // 3.无valueLoader或全部命中，直接返回
        if (valueLoader == null) {
            log.debug("[{}] No valueLoader provided, return cached data only, cacheName={}, hitCount={}/{}",
                    getSimpleName(), cacheName, hitCacheMap.size(), keyMap.size());
            return filterNullValue(hitCacheMap, returnNullValueKey);
        }

        if (missedKeys == null || missedKeys.isEmpty()) {
            log.debug("[{}] All keys hit cache, cacheName={}, count={}", getSimpleName(), cacheName, keyMap.size());
            return filterNullValue(hitCacheMap, returnNullValueKey);
        }

        // 4.加载未命中的数据
        Map<K, V> loadedData = loadAndPut(valueLoader, missedKeys);
        if (loadedData != null && !loadedData.isEmpty()) {
            hitCacheMap.putAll(loadedData);
        }
        
        return filterNullValue(hitCacheMap, returnNullValueKey);
    }
    
    /**
     * 计算未命中的key
     */
    private <K> Map<K, Object> calculateMissedKeys(Map<K, Object> keyMap, Map<K, ?> hitCacheMap) {
        return keyMap.entrySet().stream()
                .filter(entry -> !hitCacheMap.containsKey(entry.getKey()))
                .collect(HashMap::new,
                        (map, entry) -> map.put(entry.getKey(), entry.getValue()),
                        HashMap::putAll);
    }

    /**
     * 过滤null值
     *
     * @param hitCacheMap 缓存数据
     * @param returnNullValueKey true-保留null值的key，false-过滤掉null值的key
     * @return 过滤后的数据
     */
    protected <K, V> Map<K, V> filterNullValue(Map<K, V> hitCacheMap, boolean returnNullValueKey) {
        if (returnNullValueKey) {
            return hitCacheMap;
        }
        
        return hitCacheMap.entrySet().stream()
                .filter(entry -> entry.getValue() != null)
                .collect(HashMap::new, 
                        (map, entry) -> map.put(entry.getKey(), entry.getValue()), 
                        HashMap::putAll);
    }

    /**
     * 从数据源加载数据并缓存
     * 
     * @param valueLoader 数据加载器
     * @param missedKeys 未命中的key集合
     * @return 加载到的数据
     */
    protected <K, V> Map<K, V> loadAndPut(Function<List<K>, Map<K, V>> valueLoader, Map<K, Object> missedKeys) {
        try {
            // 1.从数据源加载
            Map<K, V> loadedData = loadDataFromSource(valueLoader, missedKeys);
            
            // 2.缓存加载到的数据
            if (loadedData != null && !loadedData.isEmpty()) {
                cacheLoadedData(missedKeys, loadedData);
            }
            
            // 3.缓存空值（防止缓存穿透）
            cacheNullValues(missedKeys, loadedData);
            
            return loadedData;
        } catch (Exception e) {
            log.error("[{}] Failed to load and cache data, cacheName={}, missedKeyCount={}",
                    getSimpleName(), cacheName, missedKeys.size(), e);
            throw new CacheException(
                    cacheName, 
                    missedKeys.values().toString(), 
                    "Batch get or load failed", 
                    e);
        }
    }
    
    /**
     * 从数据源加载数据
     */
    private <K, V> Map<K, V> loadDataFromSource(Function<List<K>, Map<K, V>> valueLoader, Map<K, Object> missedKeys) {
        List<K> keyList = new ArrayList<>(missedKeys.keySet());
        Map<K, V> loadedData = valueLoader.apply(keyList);
        
        if (loadedData == null || loadedData.isEmpty()) {
            log.debug("[{}] No data loaded from source, cacheName={}, missedKeyCount={}",
                    getSimpleName(), cacheName, missedKeys.size());
        } else {
            log.debug("[{}] Data loaded from source, cacheName={}, loadedCount={}/{}",
                    getSimpleName(), cacheName, loadedData.size(), missedKeys.size());
        }
        
        return loadedData;
    }
    
    /**
     * 缓存已加载的数据
     */
    private <K, V> void cacheLoadedData(Map<K, Object> missedKeys, Map<K, V> loadedData) {
        Map<Object, V> cacheDataMap = missedKeys.entrySet().stream()
                .filter(entry -> loadedData.containsKey(entry.getKey()))
                .collect(HashMap::new, 
                        (map, entry) -> map.put(entry.getValue(),
                                loadedData.get(entry.getKey())),
                        HashMap::putAll);
        
        if (!cacheDataMap.isEmpty()) {
            batchPut(cacheDataMap);
            log.debug("[{}] Cached loaded data, cacheName={}, count={}",
                    getSimpleName(), cacheName, cacheDataMap.size());
        }
    }
    
    /**
     * 缓存空值（防止缓存穿透）。
     *
     * <p>仅在 {@code allowNullValues=true} 时写入空值占位：关闭空值缓存时必须<b>跳过</b>，
     * 否则会以 {@code null} 调 {@code batchPut}，而 {@link NullValueConverter#toStoreValue} 在
     * {@code allowNullValues=false} 时对null直接抛 {@code IllegalArgumentException}，
     * 使整个 {@code batchGetOrLoad} 失败（CacheException），"关掉空值缓存"的配置完全不可用。
     */
    private <K, V> void cacheNullValues(Map<K, Object> missedKeys, Map<K, V> loadedData) {
        if (!isAllowNullValues()) {
            log.debug("[{}] Null values not allowed, skip caching null placeholders, cacheName={}, missedKeyCount={}",
                    getSimpleName(), cacheName, missedKeys.size());
            return;
        }

        Map<Object, V> nullValueMap = new HashMap<>();
        
        missedKeys.forEach((k, cacheKey) -> {
            if (loadedData == null || !loadedData.containsKey(k)) {
                nullValueMap.put(cacheKey, null);
            }
        });
        
        if (!nullValueMap.isEmpty()) {
            batchPut(nullValueMap);
            log.debug("[{}] Cached null values to prevent penetration, cacheName={}, count={}",
                    getSimpleName(), cacheName, nullValueMap.size());
        }
    }
    
    /** 批量写入：默认逐条put（子类可覆盖为pipeline）。 */
    @Override
    public <V> void batchPut(Map<Object, V> dataMap) {
        if (dataMap == null || dataMap.isEmpty()) {
            return;
        }
        dataMap.forEach(this::put);
    }

    /** 批量删除：默认逐条evict。 */
    @Override
    public <K> void batchEvict(Map<K, Object> keyMap) {
        if (keyMap == null || keyMap.isEmpty()) {
            return;
        }
        keyMap.forEach((key, value) -> this.evict(value));
    }

    /**
     * 获取简化类名
     */
    private String getSimpleName() {
        return getClass().getSimpleName();
    }
}
