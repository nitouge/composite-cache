package io.github.nitouge.cache.core.util;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;

/**
 * 内部JSON工具：仅用于缓存同步消息（{@code CacheSyncMessage}）的序列化/反序列化，当前由Kafka同步策略使用。
 *
 * <p><b>不参与L2缓存值的序列化</b>（L2由Redisson自身的codec负责）。
 * <p>约定：{@link #toJson(Object)} 对 {@code null} 返回空串；{@link #toObject(String, Class)} 对空串/空白返回 {@code null}。
 *
 */
public class SyncMessageSerializer {

    /** 共享的Jackson实例（序列化/反序列化同步消息）。 */
    private static final ObjectMapper objectMapper = new ObjectMapper();

    static {
        // 自动装载classpath上的Jackson模块（如jackson-datatype-jsr310，Spring Boot的jackson starter通常已带）。
        // 使含LocalDateTime等JSR310类型的同步消息key也能正确序列化，避免序列化异常导致失效消息被静默丢弃、
        // 进而其它节点L1不被清理而读到陈旧值。classpath上无相应模块时本调用为无副作用的空操作。
        objectMapper.findAndRegisterModules();
    }

    /**
     * 将对象转换为JSON
     */
    public static String toJson(Object value) {
        if (null == value) {
            return "";
        }
        try {
            return objectMapper.writeValueAsString(value);
        } catch (JsonProcessingException e) {
            throw new IllegalStateException("convert to json error", e);
        }
    }

    /**
     * 将JSON转换为对象
     */
    public static <T> T toObject(String json, Class<T> clazz) {
        if (null == json || json.trim().isEmpty()) {
            return null;
        }
        try {
            return objectMapper.readValue(json, clazz);
        } catch (JsonProcessingException e) {
            throw new IllegalStateException("convert to " + clazz.getName() + " error", e);
        }
    }
}
