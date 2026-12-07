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
 * L1+L2组合缓存（CompositeCache）的进程内基准。
 *
 * <p>L2使用 {@link FakeL2Cache}（进程内Map）替身，因此本基准测的是：
 * L1命中、L2命中后的回填、双未命中 + 合成loader、组合层编排开销；
 * <b>不包含Redis网络与序列化</b>（那部分请用真Redis基准或端到端压测）。
 */
@State(Scope.Benchmark)
@BenchmarkMode(Mode.Throughput)
@OutputTimeUnit(TimeUnit.SECONDS)
@Warmup(iterations = 5, time = 1)
@Measurement(iterations = 5, time = 2)
@Threads(8)
@Fork(1)
public class CompositeBenchmark {

    @Param({"10000"})
    public int keyCount;

    @Param({"256"})
    public int valueBytes;

    private CaffeineCache l1;
    private FakeL2Cache l2;
    private CompositeCache composite;
    private Object[] keys;
    private BenchData.Payload sampleValue;

    @Setup(Level.Trial)
    public void setUp() {
        CacheConfig config = BenchData.config(false);
        com.github.benmanes.caffeine.cache.Cache<Object, Object> nativeCache =
                Caffeine.newBuilder().maximumSize((long) keyCount * 4L).build();
        l1 = new CaffeineCache("bench-composite", config, null, null, nativeCache);
        l2 = new FakeL2Cache("bench-composite", config);
        composite = new CompositeCache("bench-composite", config, l1, l2);

        keys = BenchData.keys(keyCount);
        sampleValue = BenchData.payload(0, valueBytes);
        for (int i = 0; i < keyCount; i++) {
            BenchData.Payload value = BenchData.payload(i, valueBytes);
            l1.put(keys[i], value);
            l2.put(keys[i], value);
        }
    }

    @TearDown(Level.Trial)
    public void tearDown() {
        l1.close();
    }

    @Benchmark
    public void getL1Hit(Blackhole bh) {
        bh.consume(composite.get(keys[BenchData.randomIndex(keyCount)]));
    }

    @Benchmark
    public void getL2Hit(Blackhole bh) {
        int i = BenchData.randomIndex(keyCount);
        Object key = keys[i];
        // 先清掉L1才能命中L2；测量包含evict + L2命中 + L1回填
        l1.evict(key);
        bh.consume(composite.get(key));
    }

    @Benchmark
    public void getMissWithLoader(Blackhole bh) {
        int i = BenchData.randomIndex(keyCount);
        Object key = keys[i];
        l1.evict(key);
        l2.evict(key);
        bh.consume(composite.get(key, BenchData.loader(i, valueBytes, 0)));
    }

    @Benchmark
    public void isExistsHit(Blackhole bh) {
        bh.consume(composite.isExists(keys[BenchData.randomIndex(keyCount)]));
    }

    @Benchmark
    public void put(Blackhole bh) {
        composite.put(keys[BenchData.randomIndex(keyCount)], sampleValue);
        bh.consume(sampleValue);
    }
}
