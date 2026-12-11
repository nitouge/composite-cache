package io.github.nitouge.cache.core.metrics;

import io.github.nitouge.cache.core.pool.DaemonThreadFactory;
import lombok.Data;
import lombok.extern.slf4j.Slf4j;

import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicLong;

/**
 * 缓存统计聚合器
 *
 * <p>聚合所有缓存的统计信息，提供全局视图和定时上报功能。只做内存聚合，
 * <b>不依赖Micrometer</b>；是否启用由 {@code composite-cache.metrics.enabled} 控制。
 *
 * <h3>核心功能</h3>
 * <ul>
 *   <li>全局命中率统计</li>
 *   <li>分缓存命中率统计（含 L1/L2 分层）</li>
 *   <li>定时通过 {@link StatisticsReporter} 上报（默认输出日志）</li>
 * </ul>
 *
 * <h3>线程安全</h3>
 * <p>统计容器为 {@link ConcurrentHashMap}，各项计数为 {@link AtomicLong}，
 * 记录路径不加全局锁；定时上报使用单线程调度器，避免并发重复上报。
 *
 * <h3>生命周期</h3>
 * <p>构造时即启动定时任务；容器销毁（{@code destroyMethod="shutdown"}）或手动调用
 * {@link #shutdown()} 后停止上报。关闭后仍可读取已累计的统计。
 *
 */
@Slf4j
public class CacheStatisticsAggregator implements CacheMetricsRecorder {

    /**
     * cacheName -> 该缓存的累计统计。
     * <p>并发写入；value 内部的计数使用原子类型，读取时无需额外同步。
     */
    private final Map<String, CacheStats> cacheStatsMap = new ConcurrentHashMap<>();

    /**
     * 定时上报调度器。
     * <p>单线程即可：上报是低频操作，且避免多个线程重复输出同一份统计。
     * <p>使用<b>守护线程</b>（与库内其它线程池一致）：未调用 {@link #shutdown()}（例如非Spring宿主、
     * 单测、用户自建Bean忘记destroyMethod）时也不会阻止JVM退出。
     */
    private final ScheduledExecutorService scheduler = Executors.newScheduledThreadPool(
            1,
            new DaemonThreadFactory("cache-stats-report-"));

    /**
     * 上报间隔（秒，必须大于 0）。
     */
    private final int reportIntervalSeconds;

    /**
     * 上报回调；可为 {@code null}，表示只做内存聚合、不输出报告。
     */
    private final StatisticsReporter reporter;

    /**
     * 创建聚合器并启动定时上报。
     *
     * @param reportIntervalSeconds 上报间隔（秒，必须大于 0）
     * @param reporter              上报回调；为 {@code null} 时只聚合不输出
     * @throws IllegalArgumentException 当 {@code reportIntervalSeconds <= 0} 时抛出
     */
    public CacheStatisticsAggregator(int reportIntervalSeconds, StatisticsReporter reporter) {
        if (reportIntervalSeconds <= 0) {
            throw new IllegalArgumentException("reportIntervalSeconds must be > 0, but was " + reportIntervalSeconds);
        }
        this.reportIntervalSeconds = reportIntervalSeconds;
        this.reporter = reporter;
        startScheduledReporting();
    }

    /**
     * 记录一次缓存命中（不区分 L1/L2）。
     *
     * <p>兼容旧调用；新代码优先使用 {@link #recordHit(String, String)} 以保留分层信息。
     *
     * @param cacheName 缓存名称
     */
    public void recordHit(String cacheName) {
        CacheStats stats = cacheStatsMap.computeIfAbsent(cacheName, k -> new CacheStats(cacheName));
        stats.incrementHit();
    }

    /**
     * 记录一次缓存命中，并累加对应层级的计数。
     *
     * @param cacheName 缓存名称
     * @param level     命中层级（{@code L1} / {@code L2}；其它值只累加总命中）
     */
    @Override
    public void recordHit(String cacheName, String level) {
        CacheStats stats = cacheStatsMap.computeIfAbsent(cacheName, k -> new CacheStats(cacheName));
        stats.incrementHit(level);
    }

    /**
     * 记录一次缓存驱逐。
     *
     * @param cacheName 缓存名称
     */
    @Override
    public void recordEviction(String cacheName) {
        CacheStats stats = cacheStatsMap.computeIfAbsent(cacheName, k -> new CacheStats(cacheName));
        stats.incrementEviction();
    }

    /**
     * 延迟统计由 Micrometer 记录器负责。
     *
     * <p>本聚合器只关注命中率/驱逐等计数，因此该方法为空实现。
     *
     * @param cacheName 缓存名称
     * @param operation 操作名
     * @param duration  耗时
     * @param unit      时间单位
     */
    @Override
    public void recordLatency(String cacheName, String operation, long duration, TimeUnit unit) {
        // 聚合器聚焦命中率统计，耗时交由 Micrometer recorder 记录，这里不处理
    }

    /**
     * 记录一次缓存未命中。
     *
     * @param cacheName 缓存名称
     */
    public void recordMiss(String cacheName) {
        CacheStats stats = cacheStatsMap.computeIfAbsent(cacheName, k -> new CacheStats(cacheName));
        stats.incrementMiss();
    }

    /**
     * 批量记录缓存命中。
     *
     * @param cacheName 缓存名称
     * @param level     命中层级（{@code L1} / {@code L2}）
     * @param count     次数；{@code <= 0} 时忽略
     */
    @Override
    public void recordHit(String cacheName, String level, int count) {
        if (count <= 0) {
            return;
        }
        cacheStatsMap.computeIfAbsent(cacheName, k -> new CacheStats(cacheName)).addHit(level, count);
    }

    /**
     * 批量记录缓存未命中。
     *
     * @param cacheName 缓存名称
     * @param count     次数；{@code <= 0} 时忽略
     */
    @Override
    public void recordMiss(String cacheName, int count) {
        if (count <= 0) {
            return;
        }
        cacheStatsMap.computeIfAbsent(cacheName, k -> new CacheStats(cacheName)).addMiss(count);
    }

    /**
     * 批量记录缓存驱逐。
     *
     * @param cacheName 缓存名称
     * @param count     次数；{@code <= 0} 时忽略
     */
    @Override
    public void recordEviction(String cacheName, int count) {
        if (count <= 0) {
            return;
        }
        cacheStatsMap.computeIfAbsent(cacheName, k -> new CacheStats(cacheName)).addEviction(count);
    }

    /**
     * 获取指定缓存的统计信息。
     *
     * <p>返回的是聚合器内部的实时实例，调用方应只读；缓存不存在时返回 {@code null}。
     *
     * @param cacheName 缓存名称
     * @return 该缓存的统计，或 {@code null}
     */
    public CacheStats getStats(String cacheName) {
        return cacheStatsMap.get(cacheName);
    }

    /**
     * 获取所有缓存的统计信息。
     *
     * <p>返回一个浅拷贝的 Map，新增/删除 key 不影响聚合器；
     * 但 value 仍是内部实时实例，调用方应只读。
     *
     * @return cacheName -> 统计
     */
    public Map<String, CacheStats> getAllStats() {
        return new ConcurrentHashMap<>(cacheStatsMap);
    }

    /**
     * 计算全局统计（所有缓存命中/未命中的汇总）。
     *
     * @return 全局统计快照
     */
    public GlobalCacheStats getGlobalStats() {
        long totalHits = 0;
        long totalMisses = 0;

        for (CacheStats stats : cacheStatsMap.values()) {
            totalHits += stats.getHitCount();
            totalMisses += stats.getMissCount();
        }

        return new GlobalCacheStats(totalHits, totalMisses);
    }

    /**
     * 启动定时上报（仅在构造器调用一次）。
     */
    private void startScheduledReporting() {
        scheduler.scheduleAtFixedRate(() -> {
            try {
                reportStatistics();
            } catch (Exception e) {
                log.error("Failed to report cache statistics", e);
            }
        }, reportIntervalSeconds, reportIntervalSeconds, TimeUnit.SECONDS);

        log.info("Cache statistics reporting started, interval: {}s", reportIntervalSeconds);
    }

    /**
     * 执行一次上报：先全局、再逐个缓存。
     */
    private void reportStatistics() {
        if (reporter == null) {
            return;
        }

        GlobalCacheStats globalStats = getGlobalStats();
        reporter.reportGlobal(globalStats);

        for (Map.Entry<String, CacheStats> entry : cacheStatsMap.entrySet()) {
            reporter.reportCache(entry.getKey(), entry.getValue());
        }

        if (log.isDebugEnabled()) {
            log.debug("Cache statistics reported: global hit rate = {}%",
                String.format("%.2f", globalStats.getHitRate() * 100));
        }
    }

    /**
     * 关闭聚合器并等待定时任务退出。
     *
     * <p>幂等；关闭后统计仍可读，但不再定时上报。
     */
    public void shutdown() {
        scheduler.shutdown();
        try {
            if (!scheduler.awaitTermination(5, TimeUnit.SECONDS)) {
                scheduler.shutdownNow();
            }
        } catch (InterruptedException e) {
            scheduler.shutdownNow();
            Thread.currentThread().interrupt();
        }
    }

    /**
     * 单个缓存的累计统计。
     *
     * <p>计数均为原子类型，可在记录线程与上报线程间安全共享。
     */
    @Data
    public static class CacheStats {

        /**
         * 缓存名称。
         */
        private final String cacheName;

        /**
         * 总命中次数（L1 + L2 + 未分层命中）。
         */
        private final AtomicLong hitCount = new AtomicLong(0);

        /**
         * 未命中次数。
         */
        private final AtomicLong missCount = new AtomicLong(0);

        /**
         * L1 命中次数。
         */
        private final AtomicLong l1HitCount = new AtomicLong(0);

        /**
         * L2 命中次数。
         */
        private final AtomicLong l2HitCount = new AtomicLong(0);

        /**
         * 驱逐次数。
         */
        private final AtomicLong evictionCount = new AtomicLong(0);

        /**
         * 预留：最近一次上报时间。
         *
         * <p>当前实现未更新/读取该字段；保留 getter/setter 以兼容外部使用。
         */
        private long lastReportTime = System.currentTimeMillis();

        /**
         * 创建某个缓存的统计容器。
         *
         * @param cacheName 缓存名称
         */
        public CacheStats(String cacheName) {
            this.cacheName = cacheName;
        }

        /**
         * 驱逐次数 +1。
         */
        public void incrementEviction() {
            evictionCount.incrementAndGet();
        }

        /**
         * 获取驱逐次数。
         *
         * @return 驱逐次数
         */
        public long getEvictionCount() {
            return evictionCount.get();
        }

        /**
         * 总命中次数 +1（不区分层级）。
         */
        public void incrementHit() {
            hitCount.incrementAndGet();
        }

        /**
         * 总命中次数 +1，并按层级累加 L1/L2。
         *
         * @param level 命中层级（{@code L1} / {@code L2}；其它值只累加总命中）
         */
        public void incrementHit(String level) {
            hitCount.incrementAndGet();
            if ("L1".equals(level)) {
                l1HitCount.incrementAndGet();
            } else if ("L2".equals(level)) {
                l2HitCount.incrementAndGet();
            }
        }

        /**
         * 未命中次数 +1。
         */
        public void incrementMiss() {
            missCount.incrementAndGet();
        }

        /**
         * 批量累加命中次数。
         *
         * @param level 命中层级（{@code L1} / {@code L2}）
         * @param count 次数
         */
        public void addHit(String level, long count) {
            hitCount.addAndGet(count);
            if ("L1".equals(level)) {
                l1HitCount.addAndGet(count);
            } else if ("L2".equals(level)) {
                l2HitCount.addAndGet(count);
            }
        }

        /**
         * 批量累加未命中次数。
         *
         * @param count 次数
         */
        public void addMiss(long count) {
            missCount.addAndGet(count);
        }

        /**
         * 批量累加驱逐次数。
         *
         * @param count 次数
         */
        public void addEviction(long count) {
            evictionCount.addAndGet(count);
        }

        /**
         * 获取总命中次数。
         *
         * @return 总命中次数
         */
        public long getHitCount() {
            return hitCount.get();
        }

        /**
         * 获取未命中次数。
         *
         * @return 未命中次数
         */
        public long getMissCount() {
            return missCount.get();
        }

        /**
         * 获取 L1 命中次数。
         *
         * @return L1 命中次数
         */
        public long getL1HitCount() {
            return l1HitCount.get();
        }

        /**
         * 获取 L2 命中次数。
         *
         * @return L2 命中次数
         */
        public long getL2HitCount() {
            return l2HitCount.get();
        }

        /**
         * 计算命中率。
         *
         * @return 命中 /（命中 + 未命中）；无请求时返回0
         */
        public double getHitRate() {
            // 两个原子量只读一次：分别读两次会在并发累加时算出>100%的命中率
            long hits = hitCount.get();
            long total = hits + missCount.get();
            return total > 0 ? (double) hits / total : 0.0;
        }

        /**
         * 获取总请求数（命中 + 未命中）。
         *
         * @return 总请求数
         */
        public long getTotalRequests() {
            return hitCount.get() + missCount.get();
        }
    }

    /**
     * 全局统计快照。
     */
    @Data
    public static class GlobalCacheStats {

        /**
         * 所有缓存的总命中次数。
         */
        private final long totalHits;

        /**
         * 所有缓存的总未命中次数。
         */
        private final long totalMisses;

        /**
         * 计算全局命中率。
         *
         * @return 命中 /（命中 + 未命中）；无请求时返回 0
         */
        public double getHitRate() {
            long total = totalHits + totalMisses;
            return total > 0 ? (double) totalHits / total : 0.0;
        }

        /**
         * 获取全局总请求数。
         *
         * @return 总请求数
         */
        public long getTotalRequests() {
            return totalHits + totalMisses;
        }
    }

    /**
     * 统计上报接口。
     */
    public interface StatisticsReporter {

        /**
         * 上报全局统计。
         *
         * @param stats 全局统计快照
         */
        void reportGlobal(GlobalCacheStats stats);

        /**
         * 上报单个缓存的统计。
         *
         * @param cacheName 缓存名称
         * @param stats     该缓存的实时统计
         */
        void reportCache(String cacheName, CacheStats stats);
    }
}
