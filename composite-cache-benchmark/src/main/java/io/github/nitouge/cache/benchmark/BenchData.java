package io.github.nitouge.cache.benchmark;

import io.github.nitouge.cache.core.config.CacheConfig;

import java.io.Serializable;
import java.util.Arrays;
import java.util.concurrent.Callable;
import java.util.concurrent.ThreadLocalRandom;

/**
 * 基准测试的合成数据与配置工厂。
 *
 * <p><b>为什么用合成数据</b>：进程内基准要回答的是"缓存本身的开销与收益"，
 * 若把MySQL查询、HTTP序列化、Redis网络都算进来，缓存差异会被噪声淹没。
 * 因此这里用可控大小/可控回源延迟的 {@link Payload} 模拟业务对象与DB加载。
 */
public final class BenchData {

    private BenchData() {
    }

    /**
     * 可序列化的业务对象（L2真实部署会走Redisson codec；本基准用进程内L2替身，不触发序列化）。
     */
    public static final class Payload implements Serializable {

        private static final long serialVersionUID = 1L;

        private final long id;
        private final String name;
        private final String filler;
        private final long fieldA;
        private final long fieldB;
        private final long fieldC;

        Payload(long id, int sizeBytes) {
            this.id = id;
            this.name = "user-" + id;
            this.filler = filler(sizeBytes);
            this.fieldA = id * 31L;
            this.fieldB = id * 131L;
            this.fieldC = id * 8191L;
        }

        public long getId() {
            return id;
        }

        public String getName() {
            return name;
        }

        public String getFiller() {
            return filler;
        }

        public long getFieldA() {
            return fieldA;
        }

        public long getFieldB() {
            return fieldB;
        }

        public long getFieldC() {
            return fieldC;
        }
    }

    /**
     * 生成指定字符数的filler（注意：Java 8中char为2字节，实际堆占用约为sizeBytes × 2）。
     */
    public static String filler(int sizeBytes) {
        if (sizeBytes <= 0) {
            return "";
        }
        char[] chars = new char[sizeBytes];
        Arrays.fill(chars, 'x');
        return new String(chars);
    }

    public static Payload payload(long id, int sizeBytes) {
        return new Payload(id, sizeBytes);
    }

    /**
     * 合成"DB回源"加载器：可选固定延迟（微秒），并分配一个新对象（模拟反序列化/映射开销）。
     *
     * <p>延迟用<b>忙等</b>而不是 {@code LockSupport.parkNanos}/{@code Thread.sleep}：
     * Windows上后者的定时器粒度约15.6ms，无法表达0.1~1ms的合成延迟（实测100µs与1ms延迟吞吐相同）。
     * 忙等会占用CPU，但能给出准确的"每线程1/latency"上限。
     */
    public static Callable<Payload> loader(final long id, final int sizeBytes, final int loadMicros) {
        return new Callable<Payload>() {
            @Override
            public Payload call() {
                spinWaitMicros(loadMicros);
                return payload(id, sizeBytes);
            }
        };
    }

    /**
     * 忙等指定微秒数（避免OS定时器粒度影响）。
     */
    public static void spinWaitMicros(int micros) {
        if (micros <= 0) {
            return;
        }
        long deadline = System.nanoTime() + micros * 1000L;
        while (System.nanoTime() - deadline < 0L) {
            // busy spin
        }
    }

    /**
     * 预生成Integer形式的key（1..n），避免每次压测时装箱。
     */
    public static Object[] keys(int n) {
        Object[] keys = new Object[n];
        for (int i = 0; i < n; i++) {
            keys[i] = i;
        }
        return keys;
    }

    public static int randomIndex(int n) {
        return ThreadLocalRandom.current().nextInt(n);
    }

    /**
     * 基准用CacheConfig：manual L1、关闭自动刷新，避免后台调度线程干扰测量。
     */
    public static CacheConfig config(boolean allowNullValues) {
        return config(allowNullValues, 3000);
    }

    /**
     * 基准用CacheConfig，并按工作集放大NullValue簿记容量、拉长清理周期，
     * 避免基准期间触发淘汰/后台清理任务造成抖动。
     */
    public static CacheConfig config(boolean allowNullValues, int keyCount) {
        CacheConfig config = new CacheConfig();
        config.setInstanceId("bench");
        config.setAllowNullValues(allowNullValues);
        config.getCaffeine().setManualCache(true);
        config.getCaffeine().setAutoRefreshExpireCache(false);
        if (allowNullValues) {
            config.setNullValueMaxSize(Math.max(3000L, (long) keyCount * 2L));
            config.setNullValueClearPeriodSeconds(3600L);
        }
        return config;
    }
}
