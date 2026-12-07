package io.github.nitouge.cache.benchmark;

import com.github.benmanes.caffeine.cache.Caffeine;
import io.github.nitouge.cache.core.config.CacheConfig;
import io.github.nitouge.cache.core.impl.level1.CaffeineCache;
import org.openjdk.jmh.annotations.Benchmark;
import org.openjdk.jmh.annotations.BenchmarkMode;
import org.openjdk.jmh.annotations.Fork;
import org.openjdk.jmh.annotations.Level;
import org.openjdk.jmh.annotations.Measurement;
import org.openjdk.jmh.annotations.Mode;
import org.openjdk.jmh.annotations.OutputTimeUnit;
import org.openjdk.jmh.annotations.Param;
import org.openjdk.jmh.annotations.Scope;
import org.openjdk.jmh.annotations.Setup;
import org.openjdk.jmh.annotations.State;
import org.openjdk.jmh.annotations.TearDown;
import org.openjdk.jmh.annotations.Threads;
import org.openjdk.jmh.annotations.Warmup;
import org.openjdk.jmh.infra.Blackhole;

import java.util.concurrent.TimeUnit;

/**
 * L1（Caffeine）命中/未命中/写入路径的进程内基准。
 *
 * <p>所有key预热到缓存中（maximumSize远大于工作集），测量纯本地缓存读写开销；
 * 不含Redis、DB、HTTP。可通过 {@code -p keyCount=...} 调整工作集，用
 * {@code -p valueBytes=...} 观察大value对L1的影响。
 */
@State(Scope.Benchmark)
@BenchmarkMode(Mode.Throughput)
@OutputTimeUnit(TimeUnit.SECONDS)
@Warmup(iterations = 5, time = 1)
@Measurement(iterations = 5, time = 2)
@Threads(8)
@Fork(1)
public class L1Benchmark {

    @Param({"20000"})
    public int keyCount;

    @Param({"64", "1024"})
    public int valueBytes;

    private CaffeineCache cache;
    private Object[] keys;
    private BenchData.Payload value;

    @Setup(Level.Trial)
    public void setUp() {
        CacheConfig config = BenchData.config(false);
        com.github.benmanes.caffeine.cache.Cache<Object, Object> nativeCache =
                Caffeine.newBuilder().maximumSize((long) keyCount * 4L).build();
        cache = new CaffeineCache("bench-l1", config, null, null, nativeCache);
        keys = BenchData.keys(keyCount);
        value = BenchData.payload(0, valueBytes);
        for (int i = 0; i < keyCount; i++) {
            cache.put(keys[i], BenchData.payload(i, valueBytes));
        }
    }

    @TearDown(Level.Trial)
    public void tearDown() {
        cache.close();
    }

    @Benchmark
    public void getHit(Blackhole bh) {
        bh.consume(cache.get(keys[BenchData.randomIndex(keyCount)]));
    }

    @Benchmark
    public void getIfPresentHit(Blackhole bh) {
        bh.consume(cache.getIfPresent(keys[BenchData.randomIndex(keyCount)]));
    }

    @Benchmark
    public void isExistsHit(Blackhole bh) {
        bh.consume(cache.isExists(keys[BenchData.randomIndex(keyCount)]));
    }

    @Benchmark
    public void put(Blackhole bh) {
        cache.put(keys[BenchData.randomIndex(keyCount)], value);
        bh.consume(value);
    }

    @Benchmark
    public void getMiss(Blackhole bh) {
        // 固定不存在key：测量空查询（Caffeine未命中）开销
        bh.consume(cache.get("__missing__"));
    }
}
