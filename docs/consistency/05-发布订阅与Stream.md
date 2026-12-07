# Redis Pub/Sub vs Stream

> 多实例 L1 失效通知的两种通道：Pub/Sub 轻量但会丢消息；Stream 可持久化、可 ACK，但更重。
> **实现状态**：当前代码的 `cache-sync-policy.msg-type` 仅支持 `REDIS`（默认 Pub/Sub 可靠版）与 `KAFKA`；**Stream 尚未实现**（代码中无 `RedisStreamCacheSyncPolicy`）。本文的 Stream 列是设计对比与选型参考，不是已交付能力。

```mermaid
sequenceDiagram
    participant A as 实例 A
    participant R as Redis Pub/Sub
    participant B as 实例 B（在线）
    participant C as 实例 C（离线）
    A->>R: PUBLISH cache-sync-topic
    R-->>B: 广播，立即收到
    Note over R,C: 无持久化、无 ACK；C 断连期间的消息直接丢失
```

```mermaid
sequenceDiagram
    participant A as 实例 A
    participant R as Redis Stream
    participant G as 消费组
    A->>R: XADD
    G->>R: XREADGROUP
    R-->>G: 投递消息
    G->>R: XACK
```

## 一、核心差异对比

| 维度 | Pub/Sub (RedisCacheSyncPolicy，已实现) | Stream（设计对比，未实现） |
|------|--------------------------------|-------------------------------------|
| **消息模型** | 发布/订阅（广播） | 消息队列（点对点 + 消费者组） |
| **消息持久化** | ❌ 不持久化，内存直接分发 | ✅ 持久化到 AOF/RDB |
| **离线消息** | ❌ 订阅者离线期间消息丢失 | ✅ 支持从指定位置开始消费 |
| **消息确认** | ❌ 无 ACK 机制 | ✅ 支持 ACK，未确认可重试 |
| **消息去重** | 使用分布式锁防止重复发送 | 消费者组天然负载均衡去重 |
| **消费模式** | 所有订阅者都收到（广播） | 消费者组内竞争消费（负载均衡） |
| **消息回溯** | ❌ 不支持 | ✅ 支持按 ID 或时间回溯 |
| **消息堆积** | ⚠️ 缓冲区溢出导致连接断开 | ✅ 支持大量堆积（可配置最大长度）|
| **性能** | ✅ 更快（~10-20% 优势） | ⚠️ 略慢（需写磁盘） |
| **复杂度** | 简单（RTopic） | 中等（消费者组、ACK、Pending） |
| **Redis 版本** | Redis 2.0+ | Redis 5.0+ |

---

## 二、代码实现对比

### 2.1 订阅/消费消息

#### Pub/Sub (推模式)
```java
// 直接注册监听器，Redis 推送消息
rTopic.addListenerAsync(CacheSyncMessage.class, (channel, msg) -> {
    this.getCacheMessageListener().onMessage(msg);
});
```

#### Stream (拉模式)
```java
// 启动消费者线程，主动拉取消息
while (running.get()) {
    Map<StreamMessageId, Map<String, Object>> messages = rStream.readGroup(
        consumerGroup, consumerName,
        StreamReadGroupArgs.greaterThan(StreamMessageId.NEVER_DELIVERED)
            .count(10)
            .timeout(Duration.ofMillis(2000))
    );
    
    for (Map.Entry<StreamMessageId, Map<String, Object>> entry : messages.entrySet()) {
        // 处理消息
        this.getCacheMessageListener().onMessage(syncMessage);
        // 确认消息
        rStream.ack(consumerGroup, entry.getKey());
    }
}
```

**关键差异**：
- Pub/Sub：被动接收（事件驱动）
- Stream：主动拉取（需要专门的消费者线程循环读取）

---

### 2.2 发布消息

#### Pub/Sub（使用分布式锁去重）
```java
private void doPublish(CacheSyncMessage message) {
    String lockName = buildLockName(message);  // cacheName:key:syncType
    RLock lock = redissonClient.getLock(lockName);
    
    boolean locked = lock.tryLock(0, lockTimeout, TimeUnit.MILLISECONDS);
    if (!locked) {
        return;  // 短时间内已有相同消息发布，跳过
    }
    
    try {
        rTopic.publish(message);  // 广播给所有订阅者
    } finally {
        lock.unlock();
    }
}
```

**为什么需要分布式锁？**
- Pub/Sub 是广播模式，所有订阅者都会收到
- 同一个 key 的高频更新会导致广播风暴
- 使用锁将短时间内的重复消息合并为一次发送

#### Stream（无需锁，天然去重）
```java
private void doPublish(CacheSyncMessage message) {
    Map<String, Object> data = serializeMessage(message);
    
    // 直接写入 Stream
    StreamMessageId messageId = rStream.add(
        StreamAddArgs.entry(data).maxLen(10000)  // 自动淘汰旧消息
    );
}
```

**为什么不需要锁？**
- Stream + 消费者组 = 负载均衡模式
- 同一条消息只会被组内一个消费者处理
- 即使发送多条相同消息，也会被不同实例分担处理

---

## 三、适用场景分析

### 3.1 Pub/Sub 适合的场景 ✅

1. **实时性要求高**
   - 延迟极低（微秒级）
   - 缓存失效通知（丢失少量消息影响不大）

2. **消息可以丢失**
   - 最终一致性场景
   - 重启后不需要处理历史消息

3. **简单的广播需求**
   - 所有实例都需要收到通知
   - 不需要负载均衡

4. **低版本 Redis**
   - Redis 2.0+ 即可使用

**实际案例**：
- 多级缓存失效通知（当前项目使用场景）
- 配置更新广播
- 系统事件通知

---

### 3.2 Stream 适合的场景 ✅

1. **消息不能丢失**
   - 重要业务消息（订单、支付）
   - 需要消息审计

2. **需要消息回溯**
   - 故障恢复后处理离线期间的消息
   - 消息重放和调试

3. **多实例负载均衡**
   - 消息处理有一定开销
   - 希望多实例分担处理压力

4. **消息堆积处理**
   - 高峰期消息堆积
   - 需要削峰填谷

**实际案例**：
- 异步任务队列
- 事件溯源系统
- 消息审计日志
- 高可靠性缓存同步（金融、医疗等对数据一致性要求极高的场景）

---

## 四、性能对比

### 4.1 吞吐量测试（理论值）

| 操作 | Pub/Sub | Stream |
|------|---------|--------|
| 发布消息 | ~100,000 msg/s | ~80,000 msg/s |
| 消费消息 | ~100,000 msg/s | ~70,000 msg/s |
| 延迟 | <1ms | 1-3ms |

**结论**：Pub/Sub 性能优势约 20-30%

### 4.2 资源消耗

| 资源 | Pub/Sub | Stream |
|------|---------|--------|
| 内存 | 低（仅缓冲区） | 中（需持久化数据） |
| 磁盘 I/O | 无 | 有（AOF 写入） |
| 网络 | 低（直接分发） | 中（拉模式需轮询） |
| CPU | 低 | 中（序列化/反序列化） |

---

## 五、可靠性对比

### 5.1 消息丢失场景

#### Pub/Sub 会丢消息的情况：
1. ❌ 订阅者离线（网络抖动、重启）
2. ❌ 客户端缓冲区溢出（`client-output-buffer-limit pubsub`）
3. ❌ Redis 主从切换期间
4. ❌ 消费者处理慢导致缓冲区满

#### Stream 可能丢消息的情况：
1. ⚠️ Redis 宕机且未持久化（可配置 AOF `always`）
2. ⚠️ 消费者未 ACK 且超过 Pending 保留时间
3. ✅ 其他情况基本不丢（持久化 + ACK）

---

### 5.2 故障恢复

| 场景 | Pub/Sub | Stream |
|------|---------|--------|
| 应用重启 | ❌ 丢失所有消息 | ✅ 从上次位置继续消费 |
| Redis 重启 | ❌ 订阅关系丢失 | ✅ 消费者组和消息保留 |
| 网络抖动 | ❌ 抖动期间消息丢失 | ✅ 重连后继续消费 |
| 主从切换 | ❌ 可能丢消息 | ✅ 持久化保证不丢 |

---

## 六、配置复杂度对比

### 6.1 Pub/Sub 配置（简单）

```yaml
composite-cache:
  config:
    cache-sync-policy:
      msg-type: REDIS
      topic: cache-sync-topic
      async: true
```

**Redis 配置注意事项**：
```redis
# 必须配置缓冲区限制，防止溢出断连
client-output-buffer-limit pubsub 32mb 8mb 60
```

---

### 6.2 Stream 配置（复杂）

```yaml
composite-cache:
  config:
    cache-sync-policy:
      msg-type: REDIS_STREAM
      topic: cache-sync-stream
      consumer-group: cache-sync-group
      consumer-name: ${spring.application.name}-${server.port}
      max-len: 10000  # Stream 最大长度
      block-time: 2000  # 阻塞读取超时
      async: true
```

**额外运维任务**：
```bash
# 监控 Pending 消息（未 ACK）
XPENDING cache-sync-stream cache-sync-group

# 清理长时间未 ACK 的消息
XACK cache-sync-stream cache-sync-group <message-id>

# 手动删除过期 Stream
DEL cache-sync-stream
```

---

## 七、推荐选择

### 当前项目（缓存同步）推荐：**Pub/Sub** ✅

**理由**：
1. ✅ 缓存同步属于"允许偶尔丢失"的场景（最终一致性）
2. ✅ 实时性要求高（毫秒级失效通知）
3. ✅ 广播模式天然匹配（所有实例都需要清理本地缓存）
4. ✅ 简单易维护（无需管理消费者组、Pending 消息）
5. ✅ 性能更优（20-30% 优势）

**Stream 的优势在这里不明显**：
- ❌ 持久化：缓存失效消息不需要持久化
- ❌ ACK 机制：丢失少量消息不影响系统正确性
- ❌ 负载均衡：每个实例都必须处理（不能只有一个实例清缓存）

---

### Stream 更适合的场景：

```java
// 示例：异步任务队列
// 场景：订单创建后异步发送通知邮件
// 需求：消息不能丢、需要重试、多实例负载均衡
// 注意：以下为 Stream 设计示意，当前项目未实现 RedisStreamCacheSyncPolicy

public class OrderNotificationService {
    
    @Autowired
    private RedisStreamCacheSyncPolicy streamPolicy;
    
    public void sendOrderCreatedNotification(Order order) {
        // 发送到 Stream
        streamPolicy.publish(new OrderCreatedMessage(order));
        
        // 消费者组内的某个实例会处理（负载均衡）
        // 处理失败不 ACK，消息会重试
        // 支持查看 Pending 消息排查问题
    }
}
```

---

## 八、总结

| 维度 | Pub/Sub | Stream | 推荐场景 |
|------|---------|--------|----------|
| **性能** | ⭐⭐⭐⭐⭐ | ⭐⭐⭐⭐ | 高并发 → Pub/Sub |
| **可靠性** | ⭐⭐ | ⭐⭐⭐⭐⭐ | 关键业务 → Stream |
| **复杂度** | ⭐ | ⭐⭐⭐ | 快速上手 → Pub/Sub |
| **功能** | ⭐⭐ | ⭐⭐⭐⭐⭐ | 高级特性 → Stream |

**一句话总结**：
- **Pub/Sub**：快速、简单、适合"允许丢失"的实时通知（如缓存同步）
- **Stream**：可靠、功能强大、适合"不能丢失"的业务消息（如订单、支付）

**当前项目建议**：继续使用 Pub/Sub，在特定高可靠性需求场景（如金融版本）考虑提供 Stream 作为可选项。

---

> 相关：[写路径与一致性](../architecture/03-写路径与一致性.md) · [延迟双删](01-延迟双删.md)
