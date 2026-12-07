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
import java.util.List;
import java.util.Map;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;

/**
 * 批量"未命中 + 合成loader"基准：每轮使用全新key（必然未命中），
 * 测量batchGetOrLoad的批处理、回填与loader成本。
 *
 * <p>注意：为了制造稳定的未命中，key空间持续增长、L1有界（batchSize × 4），
 * 因此包含淘汰与GC开销；这是"持续变化的批量key"场景的近似，不是"固定热点批量"。
 */
@State(Scope.Benchmark)
@BenchmarkMode(Mode.Throughput)
@OutputTimeUnit(TimeUnit.SECONDS)
@Warmup(iterations = 5, time = 1)
@Measurement(iterations = 5, time = 2)
@Threads(8)
@Fork(1)
public class BatchLoadBenchmark {

    @Param({"100", "1000"})
    public int batchSize;

    @Param({"256"})
    public int valueBytes;

    @Param({"0", "100"})
    public int loadMicros;

    private CaffeineCache l1;
    private FakeL2Cache l2;
    private CompositeCache composite;
    private AtomicInteger sequence;

    @Setup(Level.Trial)
    public void setUp() {
        CacheConfig config = BenchData.config(false);
        com.github.benmanes.caffeine.cache.Cache<Object, Object> nativeCache =
                Caffeine.newBuilder().maximumSize((long) batchSize * 8L).build();
        l1 = new CaffeineCache("bench-batch-load", config, null, null, nativeCache);
        // 不保留写入：持续新key的批量回源场景下，L2无界增长会引入GC噪声
        l2 = new FakeL2Cache("bench-batch-load", config, false);
        composite = new CompositeCache("bench-batch-load", config, l1, l2);
        sequence = new AtomicInteger(0);
    }

    @TearDown(Level.Trial)
    public void tearDown() {
        l1.close();
    }

    @Benchmark
    public void compositeBatchGetOrLoadMiss(Blackhole bh) {
        final int base = sequence.getAndAdd(batchSize);
        Map<Object, Object> keyMap = new HashMap<>(batchSize * 2);
        for (int i = 0; i < batchSize; i++) {
            keyMap.put(base + i, base + i);
        }

        Map<Object, Object> loaded = composite.batchGetOrLoad(keyMap, keys -> {
            BenchData.spinWaitMicros(loadMicros);
            Map<Object, Object> result = new HashMap<>(keys.size() * 2);
            for (Object key : keys) {
                result.put(key, BenchData.payload(((Number) key).longValue(), valueBytes));
            }
            return result;
        }, true);

        bh.consume(loaded);
    }
}
