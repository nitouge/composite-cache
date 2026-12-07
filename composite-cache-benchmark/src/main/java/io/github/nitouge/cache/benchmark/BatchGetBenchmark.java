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

import java.util.HashMap;
import java.util.Map;
import java.util.concurrent.TimeUnit;

/**
 * 批量读（全部命中）基准：batchGet的L1路径 vs 组合层路径。
 *
 * <p>批量大小通过 {@code -p batchSize=100,1000,5000} 控制，用于观察：
 * 单次批量调用的吞吐（ops/s）与每key成本（越大越省固定开销，但单次延迟更高）。
 */
@State(Scope.Benchmark)
@BenchmarkMode(Mode.Throughput)
@OutputTimeUnit(TimeUnit.SECONDS)
@Warmup(iterations = 5, time = 1)
@Measurement(iterations = 5, time = 2)
@Threads(8)
@Fork(1)
public class BatchGetBenchmark {

    @Param({"100", "1000", "5000"})
    public int batchSize;

    @Param({"256"})
    public int valueBytes;

    private CaffeineCache l1;
    private FakeL2Cache l2;
    private CompositeCache composite;
    private Map<Object, Object> keyMap;

    @Setup(Level.Trial)
    public void setUp() {
        int keyCount = Math.max(batchSize * 10, 10000);
        CacheConfig config = BenchData.config(false);
        com.github.benmanes.caffeine.cache.Cache<Object, Object> nativeCache =
                Caffeine.newBuilder().maximumSize((long) keyCount * 2L).build();
        l1 = new CaffeineCache("bench-batch", config, null, null, nativeCache);
        l2 = new FakeL2Cache("bench-batch", config);
        composite = new CompositeCache("bench-batch", config, l1, l2);

        keyMap = new HashMap<>(batchSize * 2);
        for (int i = 0; i < keyCount; i++) {
            Object key = i;
            BenchData.Payload value = BenchData.payload(i, valueBytes);
            l1.put(key, value);
            l2.put(key, value);
            if (i < batchSize) {
                keyMap.put(key, key);
            }
        }
    }

    @TearDown(Level.Trial)
    public void tearDown() {
        l1.close();
    }

    @Benchmark
    public void l1BatchGet(Blackhole bh) {
        bh.consume(l1.batchGet(keyMap, true));
    }

    @Benchmark
    public void compositeBatchGet(Blackhole bh) {
        bh.consume(composite.batchGet(keyMap, true));
    }
}
