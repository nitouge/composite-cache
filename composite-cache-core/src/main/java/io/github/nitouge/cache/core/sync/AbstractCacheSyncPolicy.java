package io.github.nitouge.cache.core.sync;

import io.github.nitouge.cache.core.api.CacheSyncPolicy;
import io.github.nitouge.cache.core.api.MessageListener;
import io.github.nitouge.cache.core.config.CacheConfig;
import io.github.nitouge.cache.core.support.mdc.RunnableMdcWrapper;
import io.github.nitouge.cache.core.sync.listener.CacheSyncMessage;
import lombok.Getter;
import lombok.experimental.Accessors;
import lombok.extern.slf4j.Slf4j;

import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.ThreadPoolExecutor;

/**
 * 缓存同步策略抽象基类
 *
 * <p>提供缓存同步策略的通用实现，子类只需实现具体的消息发布和订阅逻辑
 *
 * @param <C> 实际客户端类型
 */
@Slf4j
@Getter
@Accessors(chain = true)
public abstract class AbstractCacheSyncPolicy<C> implements CacheSyncPolicy<C> {

    /**
     * 缓存配置
     */
    private CacheConfig cacheConfig;

    /**
     * 缓存消息监听器
     */
    private MessageListener<CacheSyncMessage> cacheMessageListener;

    /**
     * 实际的客户端对象（如RedissonClient、Properties等）
     */
    private C actualClient;

    /** 注入全局配置（topic、async等）。 */
    @Override
    public CacheSyncPolicy<C> setCacheConfig(CacheConfig cacheConfig) {
        this.cacheConfig = cacheConfig;
        return this;
    }

    /** 注入消息监听器（收到广播后回调）。 */
    @Override
    public CacheSyncPolicy<C> setCacheMessageListener(MessageListener<CacheSyncMessage> cacheMessageListener) {
        this.cacheMessageListener = cacheMessageListener;
        return this;
    }

    /** 注入实际客户端（Redis为RedissonClient）。 */
    @Override
    public CacheSyncPolicy<C> setActualClient(C actualClient) {
        this.actualClient = actualClient;
        return this;
    }

    /**
     * 提交一次<b>异步</b>发布任务。
     *
     * <p>缓存同步是"尽力而为"的旁路能力：异步模式下任务提交发生在业务写路径（L1 put/evict/clear）上，
     * 而线程池拒绝策略是抛 {@link RejectedExecutionException}。若不在此吞掉拒绝异常，
     * 本地缓存已经写入成功、业务方法却因"同步消息排不上队"而失败（Redis 抖动时队列最容易被填满），
     * 属于把可选能力升级成写路径的故障点。
     *
     * <p>被拒绝时只告警并丢弃本轮广播（对端L1依赖其自身TTL兜底过期）。
     *
     * @param pool      发布线程池
     * @param poolName  线程池名称（告警定位用）
     * @param task      待执行任务
     * @param message   对应的同步消息（告警上下文用）
     */
    protected void submitPublish(ThreadPoolExecutor pool, String poolName, Runnable task, CacheSyncMessage message) {
        try {
            pool.execute(new RunnableMdcWrapper(task, message));
        } catch (RejectedExecutionException e) {
            log.warn("[CacheSync] async publish rejected (pool full or shutdown), drop this broadcast, "
                            + "poolName={}, cacheName={}, key={}, type={}",
                    poolName,
                    message == null ? null : message.getCacheName(),
                    message == null ? null : message.getKey(),
                    message == null || message.getCacheSyncType() == null ? null : message.getCacheSyncType().name());
        }
    }
}
