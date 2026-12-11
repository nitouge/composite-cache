package io.github.nitouge.cache.core.wrapper;

import lombok.Getter;
import lombok.Setter;

import java.io.Serializable;

/**
 * 逻辑过期包装器。
 *
 * <p>用于 {@link io.github.nitouge.cache.core.consts.enums.RedisLoadStrategyEnum#LOGICAL_EXPIRE} 策略：
 * 真实数据外包一层逻辑过期时间，Redis物理上不（或很晚）过期。读到逻辑过期的值时返回旧值并触发异步刷新，
 * 从而"永不阻塞、永不击穿"。
 *
 * <p>字段说明：
 * <ul>
 *   <li>{@code data} - 业务值（也可能是NullValueWrapper空值占位）</li>
 *   <li>{@code logicalExpireAt} - 逻辑过期时间戳（毫秒），判断是否触发异步刷新</li>
 *   <li>{@code createTime} - 本次写入时间戳（毫秒），既用于计算数据年龄，也作为"本次写入"的变更标识：
 *       异步刷新回写前据此判断回源期间是否已有更新的写入，避免用更旧的数据覆盖新值</li>
 * </ul>
 *
 * <p>说明一：这里<b>没有</b>引入"refreshing刷新中"标记——刷新单飞由
 * {@code RedissonRBucketCache} 的分布式锁保证；把节点本地的刷新状态持久化进共享缓存值，
 * 会让其它节点误判"正在刷新"、且刷新线程异常时可能永久停在true，反而更不可靠。
 *
 * <p>说明二：也<b>没有</b>单独的 {@code version} 字段——本类的写入都是"用新值整体替换旧值"，
 * 替换时 {@code createTime} 必然更新，用它即可判定"值是否已被换过"，额外的版本号只是重复同一信息。
 * 若要严格单调（同一毫秒内多次写入、跨节点时钟不同步也能定序），需引入独立的递增版本源（如Redis INCR），
 * 每次写入多一次往返，收益不抵成本。
 *
 */
@Setter
@Getter
public class LogicalExpireWrapper implements Serializable {

    /** 序列化版本号。 */
    private static final long serialVersionUID = 1L;

    /**
     * 实际存储的值（可能是业务对象，也可能是NullValueWrapper）
     */
    private Object data;

    /**
     * 逻辑过期时间戳（毫秒）
     */
    private long logicalExpireAt;

    /**
     * 写入时间戳（毫秒），同时作为本次写入的变更标识；历史数据反序列化后可能为0
     */
    private long createTime;

    public LogicalExpireWrapper() {
    }

    public LogicalExpireWrapper(Object data, long logicalExpireAt) {
        this(data, logicalExpireAt, System.currentTimeMillis());
    }

    public LogicalExpireWrapper(Object data, long logicalExpireAt, long createTime) {
        this.data = data;
        this.logicalExpireAt = logicalExpireAt;
        this.createTime = createTime;
    }

    /**
     * 是否已逻辑过期。
     *
     * @param nowMillis 当前时间戳（毫秒），便于测试注入
     */
    public boolean isExpired(long nowMillis) {
        return nowMillis > logicalExpireAt;
    }

    /** 逻辑过期时间是否已到。 */
    public boolean isExpired() {
        return isExpired(System.currentTimeMillis());
    }

    /**
     * 是否即将逻辑过期（提前刷新用）。
     *
     * <p>判定条件：剩余时间小于 {@code advanceMillis}（含已过期）。
     *
     * @param advanceMillis 提前量（毫秒），&lt;=0时等价于 {@link #isExpired()}
     */
    public boolean isAboutToExpire(long advanceMillis) {
        return isAboutToExpire(System.currentTimeMillis(), advanceMillis);
    }

    /**
     * 是否即将逻辑过期（指定当前时间，便于测试与批量判断）。
     *
     * <p>用严格大于，保证 {@code advanceMillis<=0} 时与 {@link #isExpired(long)} 语义一致。
     *
     * @param nowMillis     当前时间戳（毫秒）
     * @param advanceMillis 提前量（毫秒），&lt;=0时等价于 {@link #isExpired(long)}
     */
    public boolean isAboutToExpire(long nowMillis, long advanceMillis) {
        long advance = Math.max(0L, advanceMillis);
        return nowMillis > logicalExpireAt - advance;
    }

    /**
     * 距离逻辑过期的剩余毫秒数（可能为负，表示已过期）。
     *
     * @param nowMillis 当前时间戳（毫秒）
     */
    public long remainingMillis(long nowMillis) {
        return logicalExpireAt - nowMillis;
    }

    /**
     * 数据年龄（毫秒）= 当前时间 - 写入时间；写入时间缺失（历史数据为0）时返回-1。
     *
     * @param nowMillis 当前时间戳（毫秒）
     */
    public long ageMillis(long nowMillis) {
        return createTime <= 0 ? -1L : nowMillis - createTime;
    }

    /**
     * 本包装器自身的TTL（毫秒）= 逻辑过期时间 - 写入时间；写入时间缺失时返回-1。
     */
    public long ttlMillis() {
        return createTime <= 0 ? -1L : Math.max(0L, logicalExpireAt - createTime);
    }

    @Override
    public String toString() {
        return "LogicalExpireWrapper{" +
                "dataType=" + (data == null ? "null" : data.getClass().getSimpleName()) +
                ", logicalExpireAt=" + logicalExpireAt +
                ", createTime=" + createTime +
                ", expired=" + isExpired() +
                '}';
    }

}
