package io.github.nitouge.cache.core.sync.listener;

import io.github.nitouge.cache.core.consts.CacheConsts;
import io.github.nitouge.cache.core.consts.enums.CacheSyncTypeEnum;
import lombok.Getter;
import lombok.Setter;
import lombok.experimental.Accessors;
import org.slf4j.MDC;

import java.io.Serializable;
import java.util.HashMap;
import java.util.Map;

/**
 * 缓存同步消息
 *
 */
@Getter
@Setter
@Accessors(chain = true)
public class CacheSyncMessage implements Serializable {

    /** 序列化版本号。 */
    private static final long serialVersionUID = -1L;

    /**
     * 消息来源（历史字段）。
     *
     * <p>与 {@link #instanceId} 同源：二者只表示"发送方实例"，由 {@link #setMsgSrc(String)} /
     * {@link #setInstanceId(String)} 同步维护，避免发送方只设其中一个、接收方按另一个过滤导致自过滤失效。
     */
    private String msgSrc;

    /** 缓存类型。 */
    private String cacheType;

    /** 缓存名称。 */
    private String cacheName;

    /** 操作类型 refresh/clear。 */
    private CacheSyncTypeEnum cacheSyncType;

    /** 缓存key。 */
    private Object key;

    /** 发送方MDC上下文快照（消费端用于恢复日志链路）。 */
    private Map<String, String> mdcContextMap;

    /**
     * 描述：标记发起本条消息的触发动作与上下文，便于排查问题。
     *
     * <p>由 {@link #describe(String, String, Object)} 统一生成，形如
     * {@code evict(cacheName=user, key=1)}、{@code clear(cacheName=user)}。
     * 虽然 {@link #cacheName}/{@link #key} 已是独立字段，但desc会出现在单行日志与 {@link #toString()} 中，
     * 自带缓存名才能一眼看出"是哪个缓存的哪次操作"，不必再回头对照其它字段。
     */
    private String msgDesc;
    
    // ==================== 增强字段（版本号+重试机制） ====================
    
    /**
     * 版本号（时间戳）
     * <p>用于防止消息乱序，接收端会检查版本号，忽略旧消息
     */
    private long version;
    
    /**
     * 实例ID（增强字段，与 {@link #msgSrc} 同源同步）。
     * <p>用于识别消息来源，避免处理自己发送的消息
     */
    private String instanceId;
    
    /**
     * 消息ID（唯一标识）
     * <p>用于ACK确认和去重
     */
    private String messageId;
    
    /**
     * 重试次数
     * <p>记录消息已重试的次数
     */
    private int retryCount;
    
    /**
     * 创建时间
     * <p>用于判断消息是否过期
     */
    private long createTime;

    public CacheSyncMessage() {
        this.mdcContextMap = MDC.getCopyOfContextMap();
    }

    public CacheSyncMessage(String msgSrc, String cacheType, String cacheName, CacheSyncTypeEnum cacheSyncType, Object key, String msgDesc) {
        // msgSrc与instanceId同源（见字段注释）
        setMsgSrc(msgSrc);
        this.cacheType = cacheType;
        this.cacheName = cacheName;
        this.cacheSyncType = cacheSyncType;
        this.key = key;
        this.mdcContextMap = MDC.getCopyOfContextMap();
        this.msgDesc = msgDesc;
    }

    /**
     * 构造带上下文的desc：{@code action(cacheName=..., key=...)}，key为空时省略key段。
     *
     * @param action    触发动作，如put / evict / clear / AfterPutL2Cache
     * @param cacheName 缓存名
     * @param key       缓存key；全局操作（clear）可为 {@code null}
     * @return 便于排查的单行描述
     */
    public static String describe(String action, String cacheName, Object key) {
        StringBuilder desc = new StringBuilder();
        desc.append(action).append("(cacheName=").append(cacheName);
        if (key != null) {
            desc.append(", key=").append(key);
        }
        return desc.append(')').toString();
    }

    /**
     * 设置消息来源（同时同步 {@link #instanceId}，保持"来源标识"只有一个事实来源）。
     *
     * @param msgSrc 发送方实例标识
     * @return this（链式）
     */
    public CacheSyncMessage setMsgSrc(String msgSrc) {
        this.msgSrc = msgSrc;
        this.instanceId = msgSrc;
        return this;
    }

    /**
     * 设置实例ID（同时同步 {@link #msgSrc}）。
     *
     * @param instanceId 发送方实例标识
     * @return this（链式）
     */
    public CacheSyncMessage setInstanceId(String instanceId) {
        this.instanceId = instanceId;
        this.msgSrc = instanceId;
        return this;
    }

    /** 返回改写trace前缀后的MDC副本（不修改原map）。 */
    public Map<String, String> getMdcContextMap() {
        if (mdcContextMap == null || mdcContextMap.isEmpty()) {
            return mdcContextMap;
        }
        // 返回副本并改写trace前缀（便于区分操作本身日志与消息通知触发的日志）；
        // 不原地改写原map——否则多次调用getMdcContextMap()会反复叠加前缀（如cache_msg:cache_msg:trace）。
        Map<String, String> result = new HashMap<>(mdcContextMap);
        String sid = result.get(CacheConsts.SID);
        if (sid != null && !sid.isEmpty()) {
            result.put(CacheConsts.SID, this.buildNewTraceId(sid));
        }
        String trace_id = result.get(CacheConsts.TRACE_ID);
        if (trace_id != null && !trace_id.isEmpty()) {
            result.put(CacheConsts.TRACE_ID, this.buildNewTraceId(trace_id));
        }
        return result;
    }

    /** 给traceId加cache_msg前缀，区分消息处理产生的日志。 */
    private String buildNewTraceId(String trace_id) {
        return CacheConsts.PREFIX_CACHE_MSG + CacheConsts.SPLIT_SINGLE + trace_id;
    }

    /** 调试用：打印消息关键字段。 */
    @Override
    public String toString() {
        return getClass().getSimpleName() +
                " [" +
                "Hash = " + hashCode() +
                ", msgSrc=" + msgSrc +
                ", cacheType=" + cacheType +
                ", cacheName=" + cacheName +
                ", cacheSyncType=" + cacheSyncType +
                ", key=" + key +
                ", msgDesc=" + msgDesc +
                ", mdcContextMap=" + mdcContextMap +
                "]";
    }

}
