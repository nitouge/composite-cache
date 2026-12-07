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
 * L1 空值（NullValue防穿透占位）路径基准。
 *
 * <p>对比普通命中：空值命中需要多一层"簿记缓存"（nullValueCache）与解包，
 * 用 {@code -prof gc} 可同时观察是否产生额外分配。
 */
@State(Scope.Benchmark)
@BenchmarkMode(Mode.Throughput)
@OutputTimeUnit(TimeUnit.SECONDS)
@Warmup(iterations = 5, time = 1)
@Measurement(iterations = 5, time = 2)
@Threads(8)
@Fork(1)
public class NullValueBenchmark {

    @Param({"20000"})
    public int keyCount;

    private CaffeineCache cache;
    private Object[] keys;

    @Setup(Level.Trial)
    public void setUp() {
        CacheConfig config = BenchData.config(true, keyCount);
        com.github.benmanes.caffeine.cache.Cache<Object, Object> nativeCache =
                Caffeine.newBuilder().maximumSize((long) keyCount * 4L).build();
        cache = new CaffeineCache("bench-null", config, null, null, nativeCache);
        keys = BenchData.keys(keyCount);
        for (int i = 0; i < keyCount; i++) {
            cache.put(keys[i], null);
        }
    }

    @TearDown(Level.Trial)
    public void tearDown() {
        cache.close();
    }

    @Benchmark
    public void nullGet(Blackhole bh) {
        bh.consume(cache.get(keys[BenchData.randomIndex(keyCount)]));
    }

    @Benchmark
    public void nullGetIfPresent(Blackhole bh) {
        bh.consume(cache.getIfPresent(keys[BenchData.randomIndex(keyCount)]));
    }

    @Benchmark
    public void nullIsExists(Blackhole bh) {
        bh.consume(cache.isExists(keys[BenchData.randomIndex(keyCount)]));
    }
}
