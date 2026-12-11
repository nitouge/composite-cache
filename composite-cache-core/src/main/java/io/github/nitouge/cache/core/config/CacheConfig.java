package io.github.nitouge.cache.core.config;

import io.github.nitouge.cache.core.consts.CacheConsts;
import io.github.nitouge.cache.core.consts.enums.CacheModeEnum;
import io.github.nitouge.cache.core.consts.enums.CacheMsgTypeEnum;
import io.github.nitouge.cache.core.consts.enums.CacheTypeEnum;
import io.github.nitouge.cache.core.consts.enums.RedisLoadStrategyEnum;
import io.github.nitouge.cache.core.util.RedissonConfigLoader;
import lombok.Getter;
import lombok.Setter;
import lombok.ToString;
import lombok.experimental.Accessors;

import java.util.Properties;
import java.util.UUID;


/**
 * 全局缓存配置根对象（对应 {@code composite-cache.config.*}）。
 *
 * <p>包含缓存模式、L1/L2参数、跨节点同步、一致性与防穿透等子配置，
 * 由starter完成YAML绑定后注入 {@code CacheManager} 等组件。
 *
 */
@Getter
@Setter
@Accessors(chain = true)
@ToString
public class CacheConfig {

    /**
     * 缓存实例id，默认值为前缀 + 随机UUID（去掉连字符）
     */
    private String instanceId = CacheConsts.CACHE_INSTANCE_PREFIX +
            UUID.randomUUID().toString().replace("-", "");

    /**
     * 是否存储空值，设置为true时，可防止缓存穿透
     */
    private boolean allowNullValues = true;

    /**
     * NullValue的过期时间，单位秒，默认60秒
     * 用于淘汰NullValue的值
     * 注：当缓存项的过期时间小于该值时，则NullValue不会淘汰
     */
    private long nullValueExpireTimeSeconds = 60L;

    /**
     * NullValue的最大数量，防止出现内存溢出
     * 注：当超出该值时，会在下一次刷新缓存时，淘汰掉NullValue的元素
     */
    private long nullValueMaxSize = 3000L;

    /**
     * NullValue的清理频率(秒)
     */
    private long nullValueClearPeriodSeconds = 10L;

    /**
     * 是否动态根据cacheName创建Cache的实现，默认true
     */
    private boolean dynamic = true;

    /**
     * 缓存模式，默认L1_L2组合缓存
     */
    private CacheModeEnum cacheMode = CacheModeEnum.L1_L2;

    /** L1/L2缓存类型组合配置。 */
    private final CompositeConfig composite = new CompositeConfig();

    /** Caffeine（L1）配置。 */
    private final CaffeineConfig caffeine = new CaffeineConfig();

    /** Guava（L1）配置。 */
    private final GuavaConfig guava = new GuavaConfig();

    /** Redis（L2）配置。 */
    private final RedisConfig redis = new RedisConfig();

    /** 跨节点缓存同步配置。 */
    private final CacheSyncPolicyConfig cacheSyncPolicy = new CacheSyncPolicyConfig();

    /** 一致性增强配置（延迟双删、删除补偿等）。 */
    private final ConsistencyConfig consistency = new ConsistencyConfig();

    /** 防穿透配置（布隆过滤器等）。 */
    private final PenetrationConfig penetration = new PenetrationConfig();


    public interface Config {
    }

    /**
     * 组合缓存配置
     */
    @Getter
    @Setter
    @Accessors(chain = true)
    @ToString
    public static class CompositeConfig implements Config {
        /**
         * 一级缓存类型
         */
        private CacheTypeEnum l1CacheType = CacheTypeEnum.CAFFEINE;

        /**
         * 二级缓存类型
         */
        private CacheTypeEnum l2CacheType = CacheTypeEnum.REDIS;

    }

    /**
     * L1缓存公共配置基类
     */
    @Getter
    @Setter
    @Accessors(chain = true)
    @ToString
    public abstract static class AbstractL1Config implements Config {

        /**
         * 是否手动缓存
         */
        private boolean manualCache = false;

        /**
         * 是否自动刷新过期缓存（true表示是，false表示否）
         */
        private boolean autoRefreshExpireCache = false;

        /**
         * 缓存刷新调度线程池的大小
         * 默认为CPU数 * 2
         */
        private Integer refreshThreadPoolSize = Runtime.getRuntime().availableProcessors();

        /**
         * 缓存刷新的频率(秒)
         */
        private Long refreshPeriod = 30L;

        /**
         * 同一个key的发布消息频率(毫秒)
         */
        private Long publishMsgPeriodMilliSeconds = 500L;

        /**
         * 过期刷新单次sweep的时间预算（毫秒，默认10s）。
         *
         * <p>{@code refreshAllExpiredCache} 在刷新调度线程上逐key同步回源（仅过期项会真正重载），
         * 当大量key同时过期且回源较慢时，单次sweep可能长期占用调度线程、造成后续刷新积压。
         * 超过该预算后本轮停止处理剩余key（由下一次周期任务继续），给调度线程一个上界。
         *
         * <p>{@code <= 0} 表示不限时（不推荐）。
         */
        private long refreshSweepTimeoutMillis = 10_000L;

    }

    /**
     * Caffeine缓存特定配置
     */
    @Getter
    @Setter
    @Accessors(chain = true)
    @ToString(callSuper = true)
    public static class CaffeineConfig extends AbstractL1Config {
    }

    /**
     * Guava缓存特定配置
     */
    @Getter
    @Setter
    @Accessors(chain = true)
    @ToString(callSuper = true)
    public static class GuavaConfig extends AbstractL1Config {
    }

    /**
     * Redis缓存特定配置
     */
    @Getter
    @Setter
    @Accessors(chain = true)
    @ToString
    public static class RedisConfig implements Config {

        /**
         * 加载数据时，是否加锁
         * @deprecated 请使用 {@link #loadStrategy} 选择回源策略；保留该字段仅为向后兼容
         */
        @Deprecated
        private boolean lock = false;

        /**
         * 加载数据时是调用tryLock()，还是lock()
         * 注：
         * tryLock()只有一个请求执行加载动作，其他并发请求直接返回失败
         * lock()只有一个请求执行加载动作，其他并发请求会阻塞直到获得锁
         */
        private boolean tryLock = true;

        /**
         * L2失效后的回源策略：NONE（不加保护）/ LOCK（分布式锁）/ LOGICAL_EXPIRE（逻辑过期）。
         * <p>未显式配置时为null，运行时通过 {@link #getEffectiveLoadStrategy()} 依据 {@link #lock} 推导，
         * 以保持与旧配置的向后兼容。
         */
        private RedisLoadStrategyEnum loadStrategy;

        /**
         * 逻辑过期模式下，物理TTL相对逻辑TTL的放大倍数。
         * <ul>
         *   <li>如果= 0：不设置物理TTL（Redis key永不过期），完全依赖逻辑过期机制</li>
         *   <li>如果>= 1：设置物理TTL = 逻辑TTL × 该倍数，作为兜底保护，防止异步刷新失败导致脏数据永久存在</li>
         * </ul>
         * <p>默认值为2，即物理TTL 是逻辑TTL的2倍，提供兜底保护。
         * <p><b>注意</b>：使用逻辑过期策略时，必须配置正数的过期时间，否则会抛出异常。
         */
        private int logicalExpirePhysicalTtlFactor = 2;

        /**
         * TTL随机抖动比例（{@code >=0}），用于缓解<b>缓存雪崩</b>（大量key同一时刻集体过期）。
         * <p>实际写入TTL = {@code base + random[0, base*ratio]}，即在基础TTL上最多上浮 {@code ratio}。
         * <p>默认 {@code 0.1}（上浮10%）。设为 {@code 0} 关闭抖动。
         * 仅对设置了正数TTL的缓存项生效；永久缓存项（TTL<=0）不受影响。NullValue的TTL同样参与抖动。
         */
        private double ttlJitterRatio = 0.1;

        /**
         * 是否启用 <b>L2运行期降级</b>（熔断）：Redis抖动/不可用时，读自动降级为"仅L1 + 回源DB"、
         * 写安全跳过，避免每个请求卡在Redis超时上；Redis恢复后自动闭合。
         * <p><b>默认关闭</b>：开启后会吞掉L2的连接类异常（不再向上抛出），属于语义变化，请按需显式开启。
         * 仅对Redisson连接类异常（{@code RedisException}，含超时/连接失败）生效；序列化等其它异常照常抛出。
         */
        private boolean degradeEnabled = false;

        /**
         * 降级熔断：连续失败达到该阈值则打开熔断（短路降级）。默认5。
         */
        private int degradeFailureThreshold = 5;

        /**
         * 降级熔断：打开后的短路持续时间（毫秒），到期进入半开试探。默认10000。
         */
        private long degradeOpenMillis = 10_000L;

        /**
         * 降级期间回源DB的最大并发数（保护DB），{@code <=0} 表示不限制。
         * <p>注：L1（LoadingCache）已对同一key提供单飞保护，本项是对总并发的额外上限。默认0（不限制）。
         */
        private int degradeMaxConcurrentLoads = 0;

        /**
         * 获取实际生效的回源策略：显式配置优先，否则按 {@code lock} 布尔向后兼容推导。
         */
        public RedisLoadStrategyEnum getEffectiveLoadStrategy() {
            if (loadStrategy != null) {
                return loadStrategy;
            }
            return lock ? RedisLoadStrategyEnum.LOCK : RedisLoadStrategyEnum.NONE;
        }

        /**
         * 是否使用缓存名称作为Redis key的前缀（默认true）。
         *
         * <p>配置键：{@code composite-cache.config.redis.use-prefix}。
         * <p>注意：{@code false} 时多个cacheName可能共用同一key空间，且 {@code clear()} 不支持（需前缀才能SCAN）。
         */
        private boolean usePrefix = true;

        /**
         * 是否支持批量操作
         */
        private boolean supportBatch = false;

        /**
         * 批量操作的大小
         */
        private int batchSize = 50;

        /**
         * Redisson的yaml配置文件
         */
        private String redissonYamlConfig;

        /**
         * Redisson配置对象：非null时直接使用；为null时由 {@link #getRedissonConfig()} 按
         * {@link #redissonYamlConfig} 解析生成并回填
         */
        private org.redisson.config.Config redissonConfig;

        /**
         * 解析Redisson yaml文件
         */
        public org.redisson.config.Config getRedissonConfig() {
            if (redissonConfig != null) {
                return redissonConfig;
            }
            redissonConfig = RedissonConfigLoader.loadFromYaml(this.redissonYamlConfig);
            return redissonConfig;
        }

    }

    /**
     * 多级缓存一致性配置
     *
     * <p>这些能力默认全部关闭，开启后才会接入缓存写/删路径，避免对默认行为产生影响。
     */
    @Getter
    @Setter
    @Accessors(chain = true)
    @ToString
    public static class ConsistencyConfig implements Config {

        /**
         * 是否启用延迟双删（evict后延迟一段时间再删一次，缓解主从/同步延迟导致的脏数据）
         */
        private boolean delayedDoubleDelete = false;

        /**
         * 延迟双删的延迟时间（毫秒）
         */
        private long delayedDoubleDeleteMillis = 500L;

        /**
         * 是否启用删除失败补偿（evict时L2删除失败则记录，由后台任务定期重试）
         * <p>需要Redis可用。
         */
        private boolean deleteCompensation = false;

        /**
         * 删除失败补偿的最大重试次数，超过则放弃
         */
        private int deleteCompensationMaxRetry = 10;

        /**
         * 删除失败补偿任务的执行间隔（秒）
         */
        private long deleteCompensationIntervalSeconds = 60L;

        /**
         * 是否注册主从一致性处理器Bean（{@code MasterSlaveConsistencyHandler}，编程式使用）
         */
        private boolean masterSlave = false;
    }

    /**
     * 缓存穿透增强配置（布隆过滤器）。
     */
    @Getter
    @Setter
    @Accessors(chain = true)
    @ToString
    public static class PenetrationConfig implements Config {

        /**
         * 是否注册布隆过滤器Bean（默认本地Guava实现），用于防穿透前置拦截。默认关闭。
         * <p>开启后<b>仍需</b>对每个cacheName显式 {@code register/warmUp}（装入全量合法key）才会生效；
         * 未注册的cacheName不受影响。见 {@code CacheBloomFilter}。
         */
        private boolean bloomEnabled = false;

        /**
         * 布隆过滤器默认预期容量（register/warmUp未显式指定时使用）。
         */
        private long bloomExpectedInsertions = 1_000_000L;

        /**
         * 布隆过滤器默认误判率（False Positive Rate）。
         */
        private double bloomFpp = 0.01;
    }

    /**
     * 缓存同步策略配置
     */
    @Getter
    @Setter
    @Accessors(chain = true)
    @ToString
    public static class CacheSyncPolicyConfig implements Config {

        /**
         * 策略类型
         */
        private CacheMsgTypeEnum msgType;

        /**
         * 缓存更新时通知其他节点的topic名称
         */
        private String topic = "cache-sync-topic";

        /**
         * 是否支持异步发送消息
         */
        private boolean async;

        /**
         * REDIS同步策略是否使用<b>可靠版</b>（{@code EnhancedRedisCacheSyncPolicy}）。
         * <p>默认true：开启消息版本门控（防乱序）+ messageId去重 + 失败补偿。
         * 设为false回退到基础版 {@code RedisCacheSyncPolicy}（仅Pub/Sub，无上述保障）。
         * <p>注意：版本门控基于发布方本地时钟（毫秒时间戳），跨实例需依赖NTP时钟同步；
         * 时钟漂移较大时可关闭本项或改善时钟同步。仅对 {@code msgType=REDIS} 生效。
         */
        private boolean enhanced = true;

        /**
         * 可靠版策略是否启用ACK确认（发布后等待消费方确认，未确认则重试）。默认关闭。
         */
        private boolean enableAck = false;

        /**
         * 可靠版策略发布消息失败时的最大重试次数。默认3。
         */
        private int maxRetries = 3;

        /**
         * 具体的属性配置
         * 定义一个通用的属性字段，不同的MQ可配置各自的属性即可。
         * 如:kafka的属性配置则完全与原生的配置保持一致
         */
        private Properties props = new Properties();
    }

}
