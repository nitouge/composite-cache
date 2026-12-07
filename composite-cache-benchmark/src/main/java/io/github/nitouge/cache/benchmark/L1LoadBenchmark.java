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
 * L1 "miss + 合成loader"路径基准（击穿/回源成本）。
 *
 * <p>{@code loadMicros} 模拟DB回源耗时：0表示只测框架开销，100/1000表示0.1ms/1ms的回源。
 * <p>{@code getWithLoaderHit} 测"有 loader但已命中"（loader不应被调用）；
 * {@code getWithLoaderMiss} 每轮先evict再回源，包含"淘汰 + 加载 + 回填"。
 */
@State(Scope.Benchmark)
@BenchmarkMode(Mode.Throughput)
@OutputTimeUnit(TimeUnit.SECONDS)
@Warmup(iterations = 5, time = 1)
@Measurement(iterations = 5, time = 2)
@Threads(8)
@Fork(1)
public class L1LoadBenchmark {

    @Param({"10000"})
    public int keyCount;

    @Param({"256"})
    public int valueBytes;

    @Param({"0", "100", "1000"})
    public int loadMicros;

    private CaffeineCache cache;
    private Object[] keys;

    @Setup(Level.Trial)
    public void setUp() {
        CacheConfig config = BenchData.config(false);
        com.github.benmanes.caffeine.cache.Cache<Object, Object> nativeCache =
                Caffeine.newBuilder().maximumSize((long) keyCount * 4L).build();
        cache = new CaffeineCache("bench-l1-load", config, null, null, nativeCache);
        keys = BenchData.keys(keyCount);
        for (int i = 0; i < keyCount; i++) {
            cache.put(keys[i], BenchData.payload(i, valueBytes));
        }
    }

    @TearDown(Level.Trial)
    public void tearDown() {
        cache.close();
    }

    @Benchmark
    public void getWithLoaderHit(Blackhole bh) {
        int i = BenchData.randomIndex(keyCount);
        bh.consume(cache.get(keys[i], BenchData.loader(i, valueBytes, loadMicros)));
    }

    @Benchmark
    public void getWithLoaderMiss(Blackhole bh) {
        int i = BenchData.randomIndex(keyCount);
        Object key = keys[i];
        cache.evict(key);
        bh.consume(cache.get(key, BenchData.loader(i, valueBytes, loadMicros)));
    }
}
