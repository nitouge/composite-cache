package io.github.nitouge.cache.benchmark;

import io.github.nitouge.cache.core.config.CacheConfig;
import io.github.nitouge.cache.core.config.setting.CacheSetting;
import io.github.nitouge.cache.core.config.setting.L2CacheSetting;
import io.github.nitouge.cache.core.consts.enums.RedisLoadStrategyEnum;
import io.github.nitouge.cache.core.impl.level2.RedissonRBucketCache;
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
import org.redisson.Redisson;
import org.redisson.api.RedissonClient;
import org.redisson.codec.SerializationCodec;
import org.redisson.config.Config;

import java.util.HashMap;
import java.util.Map;
import java.util.concurrent.TimeUnit;

/**
 * 真实Redis（Redisson RBucket）L2基准。
 *
 * <p>默认连接 {@code 127.0.0.1:6379}、db 15，可用系统属性覆盖：
 * <pre>
 * -Dbench.redis.host=127.0.0.1 -Dbench.redis.port=6379 -Dbench.redis.db=15
 * -Dbench.redis.password=xxx   # 或环境变量 REDIS_PASSWORD
 * </pre>
 * 使用 {@link SerializationCodec}（JDK序列化）保证合成对象可稳定往返；真实业务codec不同，
 * 序列化占比会变化，请以同codec的复测为准。
 *
 * <p><b>前置条件</b>：本机Redis可连（有密码时通过上述系统属性/环境变量提供）。
 * 若Redis不可用，本类会失败——只跑其他类的基准即可。
 */
@State(Scope.Benchmark)
@BenchmarkMode(Mode.Throughput)
@OutputTimeUnit(TimeUnit.SECONDS)
@Warmup(iterations = 5, time = 1)
@Measurement(iterations = 5, time = 2)
@Threads(8)
@Fork(1)
public class RealRedisL2Benchmark {

    private static final String CACHE_NAME = "bench-l2";

    @Param({"512"})
    public int keyCount;

    @Param({"256"})
    public int valueBytes;

    private RedissonClient client;
    private RedissonRBucketCache cache;
    private Object[] keys;
    private Object[] missingKeys;
    private Map<Object, Object> batchKeyMap100;
    private Map<Object, Object> batchKeyMap1000;

    @Setup(Level.Trial)
    public void setUp() {
        String host = System.getProperty("bench.redis.host", "127.0.0.1");
        int port = Integer.getInteger("bench.redis.port", 6379);
        int database = Integer.getInteger("bench.redis.db", 15);
        String password = System.getProperty("bench.redis.password");
        if (password == null || password.isEmpty()) {
            password = System.getenv("REDIS_PASSWORD");
        }

        Config redissonConfig = new Config();
        redissonConfig.setCodec(new SerializationCodec());
        redissonConfig.useSingleServer()
                .setAddress("redis://" + host + ":" + port)
                .setDatabase(database)
                .setConnectionMinimumIdleSize(4)
                .setConnectionPoolSize(64);
        if (password != null && !password.isEmpty()) {
            redissonConfig.useSingleServer().setPassword(password);
        }

        client = Redisson.create(redissonConfig);
        // 清理上一次运行残留（userPrefix=true时key形如bench-l2:::1）
        client.getKeys().deleteByPattern(CACHE_NAME + "*");

        CacheConfig cacheConfig = new CacheConfig();
        cacheConfig.setInstanceId("bench-redis");
        cacheConfig.getRedis().setLoadStrategy(RedisLoadStrategyEnum.NONE);
        cacheConfig.getRedis().setSupportBatch(true);
        cacheConfig.getRedis().setUsePrefix(true);
        cacheConfig.getRedis().setDegradeEnabled(false);

        CacheSetting setting = new CacheSetting();
        setting.setL2CacheSetting(new L2CacheSetting());
        cache = new RedissonRBucketCache(CACHE_NAME, cacheConfig, setting, client);

        keys = BenchData.keys(keyCount);
        missingKeys = new Object[keyCount];
        for (int i = 0; i < keyCount; i++) {
            missingKeys[i] = "missing-" + i;
        }
        for (int i = 0; i < keyCount; i++) {
            cache.put(keys[i], BenchData.payload(i, valueBytes));
        }

        batchKeyMap100 = new HashMap<>(200);
        for (int i = 0; i < 100; i++) {
            Object key = keys[i % keyCount];
            batchKeyMap100.put(key, key);
        }
        batchKeyMap1000 = new HashMap<>(2000);
        for (int i = 0; i < 1000; i++) {
            Object key = keys[i % keyCount];
            batchKeyMap1000.put(key, key);
        }
    }

    @TearDown(Level.Trial)
    public void tearDown() {
        try {
            if (client != null) {
                client.getKeys().deleteByPattern(CACHE_NAME + "*");
            }
        } finally {
            if (client != null) {
                client.shutdown();
            }
        }
    }

    @Benchmark
    public void getHit(Blackhole bh) {
        bh.consume(cache.get(keys[BenchData.randomIndex(keyCount)]));
    }

    @Benchmark
    public void getMiss(Blackhole bh) {
        bh.consume(cache.get(missingKeys[BenchData.randomIndex(keyCount)]));
    }

    @Benchmark
    public void put(Blackhole bh) {
        cache.put(keys[BenchData.randomIndex(keyCount)], BenchData.payload(1, valueBytes));
        bh.consume(keys);
    }

    @Benchmark
    public void batchGet100(Blackhole bh) {
        bh.consume(cache.batchGet(batchKeyMap100, true));
    }

    @Benchmark
    public void batchGet1000(Blackhole bh) {
        bh.consume(cache.batchGet(batchKeyMap1000, true));
    }
}
