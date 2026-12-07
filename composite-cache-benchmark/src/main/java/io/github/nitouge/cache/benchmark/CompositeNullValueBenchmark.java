package io.github.nitouge.cache.benchmark;

import com.github.benmanes.caffeine.cache.Caffeine;
import io.github.nitouge.cache.core.config.CacheConfig;
import io.github.nitouge.cache.core.impl.CompositeCache;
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
 * 组合层空值命中基准：验证"L1空值占位可短路、不再穿透L2"的收益。
 *
 * <p>{@code nullHitL1}：L1已缓存空值 → 只查L1（get + isExists），不应访问L2；
 * {@code nullMissBoth}：两层都没有 → 走完整miss路径（用于对照）。
 */
@State(Scope.Benchmark)
@BenchmarkMode(Mode.Throughput)
@OutputTimeUnit(TimeUnit.SECONDS)
@Warmup(iterations = 5, time = 1)
@Measurement(iterations = 5, time = 2)
@Threads(8)
@Fork(1)
public class CompositeNullValueBenchmark {

    @Param({"20000"})
    public int keyCount;

    private CaffeineCache l1;
    private FakeL2Cache l2;
    private CompositeCache composite;
    private Object[] keys;

    @Setup(Level.Trial)
    public void setUp() {
        CacheConfig config = BenchData.config(true, keyCount);
        com.github.benmanes.caffeine.cache.Cache<Object, Object> nativeCache =
                Caffeine.newBuilder().maximumSize((long) keyCount * 4L).build();
        l1 = new CaffeineCache("bench-composite-null", config, null, null, nativeCache);
        l2 = new FakeL2Cache("bench-composite-null", config);
        composite = new CompositeCache("bench-composite-null", config, l1, l2);
        keys = BenchData.keys(keyCount);
        for (int i = 0; i < keyCount; i++) {
            l1.put(keys[i], null);
        }
    }

    @TearDown(Level.Trial)
    public void tearDown() {
        l1.close();
    }

    @Benchmark
    public void nullHitL1(Blackhole bh) {
        bh.consume(composite.get(keys[BenchData.randomIndex(keyCount)]));
    }

    @Benchmark
    public void nullMissBoth(Blackhole bh) {
        bh.consume(composite.get("__missing__"));
    }

    @Benchmark
    public void nullIsExistsL1(Blackhole bh) {
        bh.consume(composite.isExists(keys[BenchData.randomIndex(keyCount)]));
    }
}
