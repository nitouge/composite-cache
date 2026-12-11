# 🚀 Composite Cache 快速开始（含 Spring Boot Starter 指南）

> `composite-cache-spring-boot-starter` 是开箱即用的 Spring Boot 自动配置模块：L1（本地，Caffeine/Guava）+ L2（分布式，Redis）+ 回源 DB 的多级缓存，提供注解与编程式两种入口，并内置穿透/击穿/雪崩/一致性等问题的解决方案。
> 本文合并了快速上手与 Starter 使用说明：前 5 分钟接入，后面是配置项、注解、编程式 API 与常见问题。
> 完整配置项与默认值以 [`docs/application-example.yml`](docs/application-example.yml) 为准。

## 📋 目录

- [5 分钟上手](#5-分钟上手)
- [Redis 接入（L2）](#redis-接入l2)
- [核心特性](#核心特性)
- [配置详解](#配置详解)
- [注解说明](#注解说明)
- [编程式 API](#编程式-api)
- [批量与级联加载](#批量与级联加载)
- [缓存难题 → 对应配置](#缓存难题--对应配置)
- [最佳实践](#最佳实践)
- [常见问题](#常见问题)
- [更多文档](#更多文档)

---

## 5 分钟上手

### 1️⃣ 添加依赖

```xml
<dependency>
    <groupId>io.github.nitouge</groupId>
    <artifactId>composite-cache-spring-boot-starter</artifactId>
    <version>1.0.0-SNAPSHOT</version>
</dependency>

<!-- L2 必需：Redisson（提供 RedissonClient；版本与你的 Spring Boot 兼容即可，本项目基于 3.23.5 验证） -->
<dependency>
    <groupId>org.redisson</groupId>
    <artifactId>redisson-spring-boot-starter</artifactId>
    <version>3.23.5</version>
</dependency>
```

> 仅引入 `spring-boot-starter-data-redis`/`RedisTemplate` **不足以**启用 L2——L2 基于 Redisson。无 `RedissonClient` 时框架自动降级为仅 L1。

### 2️⃣ 最小配置

```yaml
spring:
  redis:                 # 供 redisson-spring-boot-starter 创建 RedissonClient
    host: localhost
    port: 6379

composite-cache:
  enabled: true          # 总开关
  config:
    cache-mode: L1_L2    # L1 / L2 / L1_L2
```

### 3️⃣ 启用缓存（无需 `@Enable`）

配置 `composite-cache.enabled=true` 即自动装配（基于 `META-INF/spring/org.springframework.boot.autoconfigure.AutoConfiguration.imports`），**不需要任何 `@Enable` 注解**：

```java
@SpringBootApplication
public class Application {
    public static void main(String[] args) {
        SpringApplication.run(Application.class, args);
    }
}
```

启动日志可确认装配结果：`Creating CacheManager with RedissonClient`（有 Redisson）或 `Creating CacheManager with L1 cache only`（无 Redisson，降级仅 L1）。

### 4️⃣ 使用注解

```java
@Service
public class UserService {

    @CacheAble(cacheName = "user", keyExpr = "#id", cacheMode = CacheModeEnum.L1_L2)
    public User getUserById(Long id) {
        // 只在缓存未命中时执行
        return userMapper.selectById(id);
    }
}
```

### 5️⃣ 使用编程式 API（复杂/批量/自调用场景）

`CacheTemplate`/`CacheService` 与注解同源，处理注解表达不了的场景（自调用不过 AOP、动态 cacheName/TTL、批量部分命中回源等）：

```java
@Service
public class ProductService {

    @Autowired
    private CacheTemplate cacheTemplate;

    // 单键：未命中则回源并写回
    public Product getProduct(Long id) {
        return cacheTemplate.getOrLoad("product", id, () -> productMapper.selectById(id));
    }

    // 批量：仅对未命中子集回源（按入参顺序返回）
    public List<Product> getProducts(List<Long> ids) {
        return cacheTemplate.batchGetOrLoadList(
                "product", ids, Product::getId,
                missIds -> productMapper.selectBatchIds(missIds));
    }
}
```

> 需要直接操作缓存（任意复杂类型 List/Map/自定义对象）时，注入底层 `CacheManager`：`cacheManager.getCache("name").put(key, value)` / `.get(key)` / `.batchGet(keys)`。

### 6️⃣ 启动并验证

用仓库自带的演示工程跑一遍：

```bash
# 1. 启动 Redis（示例用 Docker）
docker run -d -p 6379:6379 redis

# 2. 启动演示应用
cd composite-cache-test
mvn spring-boot:run

# 3. 同一接口调用两次：第一次回源 DB，第二次命中缓存
curl http://localhost:8080/api/users/1
curl http://localhost:8080/api/users/1

# 4. 批量接口（未命中部分才回源）
curl -X POST http://localhost:8080/api/users/cache/batch-test \
  -H "Content-Type: application/json" \
  -d '[1,2,3,4,5]'
```

命中缓存的耗时取决于数据所在层（L1/L2/DB）与网络，实测数据见 [端到端压测](docs/performance/03-端到端压测.md)。

---

## Redis 接入（L2）

L2 二级缓存基于 **Redisson**，提供 `RedissonClient` 有两种常见方式：

### 方式一：`redisson-spring-boot-starter` + `spring.redis.*`（推荐，最简）

```yaml
spring:
  redis:
    host: localhost
    port: 6379
    password:
    database: 0
    timeout: 3000ms
```

### 方式二：Redisson 独立 YAML

```yaml
spring:
  redis:
    redisson:
      file: classpath:redisson-single.yml
```

```yaml
# redisson-single.yml
singleServerConfig:
  address: "redis://127.0.0.1:6379"
  password: null
  database: 0
  connectionPoolSize: 64
```

### 无 Redis：仅 L1

不引入 Redisson（或没有 `RedissonClient`）时，框架自动降级为仅本地缓存；也可以显式 `cache-mode: L1`。适合开发环境 / 单机 / 不需要分布式缓存的场景。

---

## 核心特性

| 能力 | 说明 |
|------|------|
| 多级缓存 | L1（Caffeine 默认 / Guava 可选）+ L2（Redis）+ 回源 DB |
| 双入口 | 注解（`@CacheAble`/`@CachePut`/`@CacheEvict`/`@Caches`/`@BatchCacheAble`）+ 编程式（`CacheTemplate`/`CacheService`） |
| 防穿透 | 空值缓存（NullValue）+ 可选布隆过滤器 |
| 防击穿 | `LOCK`（本地+分布式两级锁）/ `LOGICAL_EXPIRE`（逻辑过期+异步刷新） |
| 防雪崩 | TTL 随机抖动 |
| 一致性 | 先删 L2 再删 L1 + 跨节点 L1 失效广播 + 延迟双删 + 删除补偿 |
| 高可用 | L2 运行期熔断降级（Redis 抖动时降级 L1+回源，自动恢复） |
| 可观测 | 统一指标（命中率/耗时/回源/降级），对接 Micrometer/Prometheus |

### 设计理念

1. **零配置启动**：引入依赖 + `composite-cache.enabled=true` 即可使用。
2. **L2 基于 Redisson**：分布式锁、广播、管道、布隆等能力均依赖 Redisson；无 `RedissonClient` 时自动降级为仅 L1。
3. **渐进式增强**：增强一致性、运行期降级、布隆过滤器等均为 opt-in（默认关闭），不影响默认行为。
4. **生产就绪**：内置统一指标、健康检查、批量、降级等。

---

## 配置详解

> 完整、带默认值的配置见 [`docs/application-example.yml`](docs/application-example.yml)；下面是关键项说明。

```yaml
composite-cache:
  enabled: true
  key-generator-strategy: CUSTOM   # DEFAULT / CUSTOM / SMART（仅注解未配 keyExpr 时作为回退）
  metrics:
    enabled: true                  # 需 classpath 存在 MeterRegistry 才真正生效

  config:
    cache-mode: L1_L2              # L1 / L2 / L1_L2
    dynamic: true                  # 按 cacheName 动态创建

    # 防穿透：空值缓存
    allow-null-values: true
    null-value-expire-time-seconds: 60
    null-value-max-size: 3000
    null-value-clear-period-seconds: 10

    composite:
      l1-cache-type: CAFFEINE      # CAFFEINE（默认）/ GUAVA
      l2-cache-type: REDIS

    caffeine:                      # L1（Guava 同结构，见 application-example.yml）
      manual-cache: false          # false=LoadingCache（默认，单机单飞）
      auto-refresh-expire-cache: false
      refresh-thread-pool-size: 4
      refresh-period: 30

    redis:                         # L2（Redisson）
      load-strategy: LOCK          # NONE / LOCK / LOGICAL_EXPIRE（防击穿）
      try-lock: true               # LOCK 下：true=快速失败，false=阻塞等待
      logical-expire-physical-ttl-factor: 2
      ttl-jitter-ratio: 0.1        # 防雪崩：TTL 随机抖动，0 关闭
      use-prefix: true            # L2 key 是否以 cacheName 为前缀（true 才支持 clear()）
      support-batch: true
      batch-size: 50
      # 【opt-in】运行期 L2 降级（熔断）：会吞掉 L2 连接异常、降级回源
      degrade-enabled: false
      degrade-failure-threshold: 5
      degrade-open-millis: 10000
      degrade-max-concurrent-loads: 0

    # 跨节点 L1 同步（多实例必备）
    cache-sync-policy:
      msg-type: REDIS              # REDIS / KAFKA（不配则不开启同步）
      topic: cache-sync-topic
      async: true
      enhanced: true               # REDIS 默认可靠版（版本门控+去重+补偿）；false 回退基础版
      enable-ack: false
      max-retries: 3

    # 【opt-in】一致性增强
    consistency:
      delayed-double-delete: false
      delayed-double-delete-millis: 500
      delete-compensation: false
      delete-compensation-max-retry: 10
      delete-compensation-interval-seconds: 60
      master-slave: false          # 注册 MasterSlaveConsistencyHandler（编程式：写后强制读主）

    # 【opt-in】防穿透布隆过滤器（需对每个 cacheName warmUp 全量合法 key 才生效）
    penetration:
      bloom-enabled: false
      bloom-expected-insertions: 1000000
      bloom-fpp: 0.01
```

### Key 生成策略

| 策略 | 说明 | 示例 |
|------|------|------|
| `DEFAULT` | 单参数直接返回，多参数封装 | — |
| `CUSTOM` | 含类名+方法名（默认） | `UserService:getUserById:123` |
| `SMART` | 大对象用 MD5 摘要 | `OrderService:createOrder:MD5:9f2c...` |

> 推荐始终在注解里写 `keyExpr="#id"`（与编程式业务 key 对齐、命中同一缓存项）；`key-generator-strategy` 仅在未配 `keyExpr` 时作为回退。各策略的完整规则见 [缓存设计参考](docs/design/缓存设计参考.md)。

---

## 注解说明

### `@CacheAble`（查询）

```java
@CacheAble(
    cacheName = "user",                  // 必填
    keyExpr = "#id",                     // SpEL；推荐
    cacheMode = CacheModeEnum.L1_L2,     // 默认 L1_L2
    ignoreException = true,              // 默认 true：缓存异常降级为直接执行方法
    cacheL1 = @Cache_L1(initialCapacity = 100, maximumSize = 1000, TTL = 3600, timeUnit = TimeUnit.SECONDS, expireMode = CacheExpireModeEnum.WRITE),
    cacheL2 = @Cache_L2(TTL = 86400, timeUnit = TimeUnit.SECONDS, dataType = CacheDataTypeEnum.DATA_TYPE_STRING)
)
public User getUserById(Long id) {
    return userMapper.selectById(id);
}
```

> 注意：`@Cache_L1` 的过期时间属性是 `TTL`（配合 `timeUnit`/`expireMode`），不是 `expireTime`。

### `@CachePut`（写缓存）

```java
@CachePut(cacheName = "user", keyExpr = "#user.id")   // 执行方法后写缓存；keyExpr 可用 #result
public User updateUser(User user) {
    userMapper.updateById(user);
    return user;
}
```

### `@CacheEvict`（删除）

```java
@CacheEvict(cacheName = "user", keyExpr = "#id")      // 删除单个 key
public void deleteUser(Long id) {
    userMapper.deleteById(id);
}

@CacheEvict(cacheName = "user", removeAll = true)     // 清空整个缓存空间（属性是 removeAll，不是 allEntries）
public void clearUserCache() { }
```

### `@Caches`（组合，执行顺序 Evict → Put → Able）

```java
@Caches(
    cachePut = {                                      // 属性是 cacheAble / cachePut / cacheEvict（数组）
        @CachePut(cacheName = "user", keyExpr = "#user.id"),
        @CachePut(cacheName = "userByName", keyExpr = "#user.username")
    }
)
public User updateUser(User user) {
    userMapper.updateById(user);
    return user;
}
```

### `@BatchCacheAble`（批量查询自动回填）

```java
@BatchCacheAble(
    cacheName = "user",
    keyExtractor = "#user.id"        // SpEL：从返回对象提取 key
)
public List<User> getUsersByIds(List<Long> ids) {
    return userMapper.selectBatchIds(ids);
}
```

### SpEL 表达式示例

```java
@CacheAble(cacheName = "user", keyExpr = "#id")                 // 使用参数
@CacheAble(cacheName = "user", keyExpr = "#user.id")            // 使用对象属性
@CacheAble(cacheName = "user", keyExpr = "'user:' + #id")       // 字符串拼接
@CacheAble(cacheName = "user", keyExpr = "#type + ':' + #id")   // 组合表达式
```

> `@CacheAble` 不支持 `condition`/`unless`（需要条件缓存请用编程式，在调用前自行判断）。

---

## 编程式 API

> 适合注解表达不了的场景：自调用（同类内部调用不过 AOP）、动态 cacheName/TTL、批量部分命中回源、复杂一致性编排。与注解同源、命中同一缓存项。

### `CacheTemplate`（单键 + 批量门面）

```java
@Autowired
CacheTemplate cacheTemplate;

Product p = cacheTemplate.getOrLoad("product", id, () -> productMapper.selectById(id));

List<Product> list = cacheTemplate.batchGetOrLoadList(
        "product", ids, Product::getId,
        missIds -> productMapper.selectBatchIds(missIds));

cacheTemplate.put("product", id, product);
cacheTemplate.evict("product", id);
```

### `CacheService<K, R>`（业务维度类型化门面）

```java
@Service
public class ProductCacheService implements CacheService<Long, Product> {

    @Autowired private CacheTemplate cacheTemplate;
    @Autowired private ProductMapper productMapper;

    @Override public CacheTemplate getCacheTemplate() { return cacheTemplate; }
    @Override public String getCacheName() { return "product"; }
    @Override public Product queryData(Long id) { return productMapper.selectById(id); }
    @Override public Map<Long, Product> queryDataList(List<Long> ids) {
        return productMapper.selectBatchIds(ids).stream().collect(Collectors.toMap(Product::getId, p -> p));
    }
    @Override public void updateData(Long id, Product p) { productMapper.updateById(p); }
    // getOrLoad / batchGetOrLoad / put / evict / update（先更 DB 再删缓存）开箱即用
}
```

### `CacheManager`（底层，直接操作 `Cache`）

```java
@Autowired
CacheManager cacheManager;

Cache cache = cacheManager.getCache("product");
cache.put(key, value);                        // 支持任意复杂类型（List/Map/自定义对象）
Object v = cache.get(key);
Map<K, V> r = cache.batchGet(keyList);
```

---

## 批量与级联加载

### 批量加载

- **只回源未命中子集**：`batchGetOrLoad*` 按 L1→L2→DB 逐层算差集，loader 只收到未命中的 key。
- **DB 分片**：框架已切分 Redis pipeline（`redis.batch-size`）；**回源 DB 的 `IN(...)` 分片需自行保证**，用 `CacheTemplate.chunkedLoad(...)` 包装：

```java
cacheTemplate.batchGetOrLoad("user", ids,
    missIds -> CacheTemplate.chunkedLoad(missIds, 500, chunk -> userMapper.selectMapByIds(chunk)));
```

- **防穿透**：缺失 key 自动写 NullValue；海量非法 key 可叠布隆（`penetration.bloom-enabled` + 对 cacheName `warmUp`）。
- **⚠️ 无单飞**：批量回源吞吐优先，不走 LOCK 单飞；热点且回源昂贵的 key 请单独用 `getOrLoad`（LOCK 策略），或在 loader 内自保护。

### 级联加载（主数据 + 关联，消灭 N+1）

- **逐层批量 + 外键去重 + 分组拼装**，不要在循环里逐个查关联。
- **⚠️ 不要"原地改"被缓存的对象来挂关联**：L1 返回的是缓存内同一引用，对其 setter 会污染缓存，且并发下非线程安全。
- **优先用返回 DTO 的安全版 `batchGetOrLoadCombined`**（assembler 组合新对象，不改主对象）：

```java
List<UserVO> vos = cacheTemplate.batchGetOrLoadCombined(
    "user", userIds, User::getId,
    ids   -> userMapper.selectByIds(ids),                       // 主数据（走缓存）
    users -> orderService.loadOrdersGroupedByUserId(users),     // 主 key -> 关联（仅返回，不改主对象）
    (user, orders) -> new UserVO(user, orders));                // 组合出新 DTO
```

- **粒度选择**：优先「各实体分开缓存 + 读时拼装」（失效简单、数据新鲜）；仅在读极多且关联极少变时才考虑「聚合化缓存」（失效复杂、跨实体一致性难）。
- 关联加载失败不影响主数据返回。

---

## 缓存难题 → 对应配置

| 难题 | 方案 | 关键配置（`composite-cache.config.*`） |
|---|---|---|
| 穿透 | 空值缓存 +（可选）布隆 | `allow-null-values=true`（默认）；`penetration.bloom-enabled=true`（需对 cacheName `warmUp` 全量合法 key） |
| 击穿 | 回源加锁 / 逻辑过期 | `redis.load-strategy=LOCK`（配 `try-lock`）或 `LOGICAL_EXPIRE` |
| 雪崩 | TTL 随机抖动 | `redis.ttl-jitter-ratio=0.1`（默认） |
| 一致性 | 先删 L2 再删 L1 + 跨节点广播 + 延迟双删 + 删除补偿 | `cache-sync-policy.msg-type=REDIS`（`enhanced=true` 默认可靠版）；`consistency.delayed-double-delete`、`consistency.delete-compensation` |
| Redis 抖动 | 运行期熔断降级 | `redis.degrade-enabled=true`（opt-in） |
| 多实例 L1 同步 | 失效广播 | `cache-sync-policy.msg-type=REDIS / KAFKA` |

---

## 最佳实践

1. **缓存模式**：单机/开发用 `L1`；多实例共享用 `L1_L2`（推荐）或 `L2`。
2. **过期时间**：L1 TTL ≤ L2 TTL；热点数据短 TTL + 大容量。
3. **防击穿**：写少读多、强一致优先用 `LOCK`；不能让请求失败、可短暂读旧值的热点用 `LOGICAL_EXPIRE`。
4. **多实例**：务必配 `cache-sync-policy.msg-type`（否则各节点 L1 不同步），并保持 `enhanced=true`（可靠版版本门控依赖各节点时钟，需 NTP 同步）。
5. **降级**：对可用性要求高、可接受 Redis 抖动时降级 DB 的场景，开启 `redis.degrade-enabled`（注意它会吞掉 L2 连接异常）。
6. **布隆**：仅在"海量离散非法 key"场景开启，且**必须**对每个 cacheName `warmUp` 全量合法 key，否则会误拦合法 key。
7. **容错**：注解默认 `ignoreException=true`，缓存故障降级为直接执行方法。
8. **批量**：批量命中的收益在减少 RTT，不要在循环里逐 key 查询；批量回源的无单飞特性见上文。
9. **复杂类型**：`List`/`Map`/自定义对象可直接放入缓存，但自定义 DTO 作为 Key 时必须正确实现 `hashCode()`/`equals()`。

---

## 常见问题

**Q1：用的是哪个 Redis 客户端？**
L2 仅支持 Redisson。启动日志：有 `RedissonClient` 则 `Creating CacheManager with RedissonClient`，否则 `... with L1 cache only`（降级仅 L1）。仅有 `RedisTemplate` 而无 `RedissonClient` 时，L2 不会启用。

**Q2：配置不生效？**
检查 `composite-cache.enabled=true`、YAML 缩进层级、启动日志，以及 `RedissonClient` 是否就绪。

**Q3：如何禁用或自定义？**
配置 `composite-cache.enabled=false` 即不装配；自定义 `CacheManager`/`CacheTemplate` 等 Bean 时，自动配置会因 `@ConditionalOnMissingBean` 自动退出。

**Q4：多实例 L1 不同步？**
需配置 `cache-sync-policy.msg-type=REDIS`（或 KAFKA）。`msg-type` 仅支持 `REDIS` / `KAFKA`，配置 `ROCKETMQ` / `RABBITMQ` 会在创建同步策略时抛 `UnsupportedOperationException`。

**Q5：`@CacheAble` 支持 `condition`/`unless` 吗？**
不支持。需要条件缓存请改用编程式（在调用前自行判断是否走缓存）。

**Q6：L2 用什么数据结构？**
String（Redisson `RBucket`）：每 Key 独立 TTL、无热点、均匀分片。`CacheDataTypeEnum` 的 `HASH` 为规划中（当前回退 String），详见 [缓存设计参考](docs/design/缓存设计参考.md)。

**Q7：如何清空某个缓存？**
`@CacheEvict(cacheName = "user", removeAll = true)`，或编程式 `cache.clear()`；L2 侧要求 `redis.use-prefix=true`（默认）才能按 cacheName 前缀清除。

**Q8：如何缓存 null？**
默认 `allow-null-values=true`，回源为 `null` 时写入空值占位（独立 TTL），避免同一不存在的 key 反复打 DB；关闭则直接返回 `null` 且不写缓存。

**Q9：如何查看缓存统计？**
`GET /api/users/cache/stats`（演示工程）、`/actuator/compositecache`，或注入 `CacheManager` 调用 `getCacheNames()` 并读取指标。

---

## 更多文档

- [README.md](README.md) — 项目总览、特性与架构
- [docs/USER_GUIDE.md](docs/USER_GUIDE.md) — 注解与编程式 API 详解
- [docs/CONFIGURATION_GUIDE.md](docs/CONFIGURATION_GUIDE.md) — 完整配置项说明
- [docs/application-example.yml](docs/application-example.yml) — 全注释配置示例（含默认值）
- [docs/design/缓存设计参考.md](docs/design/缓存设计参考.md) — Key 生成、L2 数据结构与后续优化
- [docs/design/回源策略分层决策记录.md](docs/design/回源策略分层决策记录.md) — 策略粒度、切换与迁移的取舍
- [docs/architecture/01-架构总览.md](docs/architecture/01-架构总览.md) — 分层结构、三种缓存模式
- [docs/consistency/01-延迟双删.md](docs/consistency/01-延迟双删.md) — 一致性方案
- [docs/performance/03-端到端压测.md](docs/performance/03-端到端压测.md) — 实测性能数据
- [composite-cache-test](composite-cache-test/) — 可运行示例工程
