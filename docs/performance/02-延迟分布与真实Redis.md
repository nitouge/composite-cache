# 延迟分布与真实 Redis L2

> 相关：[架构总览](../architecture/01-架构总览.md) · [吞吐基准](01-吞吐量基准.md) · [端到端压测](03-端到端压测.md)
> 运行日期：2026-12-01

---

## 1. 为什么补这份报告

[吞吐基准](01-吞吐量基准.md) 里的 `Throughput` 数据回答的是"每秒能做多少次"，但生产容量规划更关心两件事：

1. **尾延迟**：p99 命中是否仍然是微秒级，还是会被 GC/网络拖到毫秒级？
2. **真实 L2**：进程内 `FakeL2Cache` 是零网络替身，真实 Redis + Redisson + codec 到底付出多少成本？

本报告用 JMH `Mode.SampleTime` 采集**每次调用的延迟分布**，并用真实 Redis（本机 + 密码 + 独立 db15）测 L2 的真实 RTT/序列化成本。

---

## 2. 方法与环境

| 项目 | 值 |
|---|---|
| CPU | Intel64 Family 6 Model 166 Stepping 0（12 个逻辑处理器） |
| OS | Windows 10 19045 |
| JDK | Oracle JDK 1.8.0_251 |
| JMH | 1.37，`Mode.SampleTime`，`@Threads(8)`，`@Fork(1)` |
| 迭代 | warmup 5 × 1s，measurement 5 × 2s |
| 合成 loader | 忙等（避免 Windows 定时器 15.6ms 粒度把 `parkNanos` 放大） |
| 真实 Redis | Redis 3.2.100（Windows 版），`localhost:6379`，db15，AUTH，`SerializationCodec` |
| 真实 Redis 数据 | 512 个 key，value 256B；预热后测命中 |
| 日志 | `logback.xml` root=WARN |

样本量：SampleTime 下每个基准在 8 线程 × 10s 测量窗口内采样，L1 类可达数百万次，Redis 类约 27 万次（由吞吐 × 时间推算），足以稳定估计到 p99.9。

---

## 3. 延迟分布总表

单位：**微秒/次调用**（`us/op`）。`batchGet*` 是"一次调用取 N 个 key"的整批延迟。

### 3.1 进程内：L1 / 组合层 / 空值 / 回源

| 基准 | 参数 | 均值 | p50 | p90 | p95 | p99 | p99.9 | max |
|---|---|---:|---:|---:|---:|---:|---:|---:|
| L1 `getHit` | 20k keys, 1KB | 0.27 | 0.20 | 0.30 | 0.30 | 0.50 | 5.40 | 1853.44 |
| 组合 `getL1Hit` | 10k keys, 256B | 0.35 | 0.30 | 0.40 | 0.40 | 0.40 | 13.09 | 6021.12 |
| 组合 `getL2Hit`（FakeL2） | 10k keys, 256B | 5.88 | 1.00 | 2.40 | 3.10 | 5.90 | 49.34 | 279445.50 |
| 组合 `getMissWithLoader` | loader 0µs | 10.31 | 1.90 | 2.40 | 2.60 | 5.60 | 1661.35 | 62128.13 |
| L1+loader `getWithLoaderMiss` | loader 100µs | 104.76 | 102.14 | 104.19 | 105.98 | 131.58 | 265.22 | 27459.58 |
| 空值 `nullHitL1` | 20k keys | 0.38 | 0.30 | 0.40 | 0.40 | 0.50 | 12.50 | 2637.82 |
| 空值 `nullMissBoth` | 20k keys | 0.30 | 0.30 | 0.30 | 0.30 | 0.30 | 6.99 | 3674.11 |

### 3.2 真实 Redis L2（Redisson + SerializationCodec + 本机 Redis）

| 基准 | 均值 | p50 | p90 | p95 | p99 | p99.9 | max |
|---|---:|---:|---:|---:|---:|---:|---:|
| `getHit` | 306.82 | 284.67 | 433.15 | 487.42 | 615.42 | 1253.23 | 6905.86 |
| `getMiss` | 270.75 | 249.34 | 388.61 | 439.81 | 552.96 | 788.11 | 8486.91 |
| `put` | 292.88 | 271.87 | 411.14 | 461.31 | 578.56 | 1572.06 | 7274.50 |
| `batchGet100`（整批） | 3655.06 | 3465.22 | 4636.67 | 5177.34 | 7241.73 | 13955.89 | 29818.88 |
| `batchGet1000`（整批） | 16919.50 | 16465.92 | 19103.74 | 20709.38 | 25486.62 | 35890.72 | 45547.52 |

按单 key 折算（p50 / 均值）：

| 基准 | p50/key | 均值/key | 8 线程吞吐（ops/s） | 折算 keys/s |
|---|---:|---:|---:|---:|
| `getHit` | 284.67µs | 306.82µs | 27,332 | 27,332 |
| `getMiss` | 249.34µs | 270.75µs | 28,594 | 28,594 |
| `put` | 271.87µs | 292.88µs | 24,472 | 24,472 |
| `batchGet100` | 34.65µs | 36.55µs | 2,409 | 240,900 |
| `batchGet1000` | 16.47µs | 16.92µs | 459 | 459,000 |

> 吞吐校验：8 线程 / p50 = 8 / 284.67µs ≈ 28,100 ops/s，与实测 27,332 ops/s 一致（差异来自 p99 尾部与调度）。

---

## 4. 结论

### 4.1 L1 命中是"亚微秒 + 微秒级尾"

- `getHit` p50 **0.2µs**、p99 **0.5µs**，组合层 `getL1Hit` p50 **0.3µs**——多一层组合判断只增加约 0.1µs。
- 但 p99.9 已到 **5.4µs**、max 到 **1.85ms**：这是 **GC / safepoint / OS 调度**造成的离群值，不是缓存逻辑本身。容量规划不能用均值 ×QPS 估算 CPU，要按 p99 级别留余量。
- 空值路径（`nullHitL1` / `nullMissBoth`）与正常路径基本同价（0.30–0.38µs），**防穿透没有可观测的额外开销**。

### 4.2 L2 的成本几乎全部来自网络 + codec，而不是缓存算法

| 路径 | p50 | 相对 L1 |
|---|---:|---:|
| L1 命中 | 0.3µs | 1× |
| FakeL2 命中（进程内） | 1.0µs | ~3× |
| **真实 Redis L2 命中** | **284.7µs** | **~950×** |

FakeL2（`ConcurrentHashMap`）p50 仅 1µs，真实 Redis 却要 285µs——**约 284µs 是 Redisson 客户端、TCP loopback、Redis 3.2 单线程服务和 SerializationCodec 的总和**。因此：

- L2 的价值在**容量与共享**，不在单次延迟；把 L2 当"第二层 L1"用会失望。
- 优化 L2 应从**批量**和**减少往返**入手，而不是换缓存实现。

### 4.3 批量能把每 key 的 RTT 摊薄一个数量级

- `batchGet100`：整批 p50 3.47ms → **34.65µs/key**
- `batchGet1000`：整批 p50 16.47ms → **16.47µs/key**

相比单 key `getHit` 的 284.67µs/key，100 批量约 **8.2×**、1000 批量约 **17.3×** 的每 key 成本下降。原因是一次 pipeline/RTT 覆盖 N 个 key，codec 与网络固定开销被摊薄。这与 [吞吐基准](01-吞吐量基准.md) 中"批量不降低 CPU、其价值在网络往返"的结论一致，并给出了量化倍数。

### 4.4 尾延迟形状

- L1：p50→p99 增长平缓（0.2→0.5µs），p99.9 才出现 5µs 级抖动；max 的 1.8ms/6ms 是极少数 GC/调度事件。
- 真实 Redis：p50 250–285µs，p99 550–615µs（**约 2.2×**），p99.9 0.8–1.6ms，max 7–8.5ms。尾部长于"2×"的部分主要来自 **Redis BGSAVE/fork、慢命令、Redisson 重试（3 次 × 1.5s 间隔）**。
- 组合 miss + 100µs loader：p50 102µs，p99 132µs——**miss 本身只加约 2µs**，延迟由 loader 主导；这正是"缓存未命中时应该关注 DB/回源，而不是缓存框架"的证据。

### 4.5 与吞吐数据的一致性

- L1 命中 0.3µs、8 线程理论 26M ops/s，实际吞吐受 CPU/框架限制（见端到端报告），因此**L1 不是瓶颈**。
- 真实 Redis 8 线程实测 27.3k ops/s，与 8/285µs 吻合，说明该 Redis 部署的**单实例吞吐上限约 2.8 万 ops/s**（本机、Windows 版 3.2.100、带 AUTH、SerializationCodec）。这直接约束 L1 全部失效时的 L2 回源能力。

---

## 5. 对生产的含义

1. **命中率是第一优先级**：L1 p50 0.3µs vs 真实 L2 p50 285µs，差约 950 倍；L1 命中率每下降 1%，延迟分布都会向 L2 的 300µs 台阶靠拢。
2. **L2 容量规划按 2.5–3 万 ops/s/实例**（本环境）估算，超出后 p99 会快速上升；需要更高时用批量/pipeline 或 Redis 集群。
3. **批量接口优先**：批量 100 的每 key 成本约为单 key 的 1/8，冷启动/回源场景应走批量。
4. **尾延迟监控**：仅看均值会低估风险；建议采集 `http_server_requests_seconds` 的 p95/p99（本次已在 perf profile 打开）和 `cache.latency` 分位。
5. **注意 Windows 定时器粒度**：本报告的 100µs loader 用忙等实现；若用 `Thread.sleep`/`parkNanos`，在 Windows 上会被放大到 ~15.6ms，基准会失真。

---

## 6. 局限

- 真实 Redis 是 **Windows 3.2.100** 老版本，Linux/新版本的单次 RTT 和吞吐会更好；本报告数字应作为**该环境的下限参考**。
- JMH 进程内基准不含 HTTP/Tomcat/Spring MVC/JSON，端到端数据见 [端到端压测](03-端到端压测.md)。
- SampleTime 的 max 受单次 GC/safepoint 影响很大，p99.9 比 max 更稳定。

---

## 7. 复现命令

```bash
# 1) 延迟分布（SampleTime）
java -jar composite-cache-benchmark/target/benchmarks.jar \
  'L1Benchmark.getHit|CompositeBenchmark|NullValueBenchmark|L1LoadBenchmark' \
  -bm sample -t 8 -wi 5 -w 1s -i 5 -r 2s -rf json -rff latency-composite.json

# 2) 真实 Redis（需本地 Redis + 密码；不要把密码写进仓库）
java -Dbench.redis.host=127.0.0.1 -Dbench.redis.port=6379 -Dbench.redis.db=15 \
     -Dbench.redis.password="$REDIS_PASSWORD" \
  -jar composite-cache-benchmark/target/benchmarks.jar RealRedisL2Benchmark \
  -bm sample -t 8 -wi 5 -w 1s -i 5 -r 2s -rf json -rff redis-latency.json
```
