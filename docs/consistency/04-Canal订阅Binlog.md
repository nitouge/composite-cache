# Canal 订阅 Binlog

> 用 binlog 驱动缓存失效，业务代码零侵入。
> 相关：[写路径与一致性](../architecture/03-写路径与一致性.md) · [逻辑过期](03-逻辑过期.md) · [发布订阅与 Stream](05-发布订阅与Stream.md)

---

## 核心思想

```java
/**
 * Canal订阅MySQL Binlog方案
 * 
 * 核心思想：
 * 1. 应用只管更新数据库
 * 2. Canal监听MySQL Binlog
 * 3. Canal解析Binlog，发送到MQ
 * 4. 应用消费MQ消息，删除缓存
 * 
 * 优点：
 * - 业务代码简单，只需要更新DB
 * - 缓存删除与业务解耦
 * - 可靠性高（Binlog不会丢失）
 * - 最终一致性保证
 * 
 * 缺点：
 * - 架构复杂，需要部署Canal
 * - 有一定延迟（通常<100ms）
 */
```

## 架构图

```
┌─────────────────────────────────────────────────────────┐
│                      Application                         │
│                                                          │
│  @Transactional                                          │
│  public void updateUser(User user) {                     │
│      userRepository.save(user);  // 只更新数据库         │
│  }                                                       │
└─────────────────────────────────────────────────────────┘
                         │
                         ↓ 写入
┌─────────────────────────────────────────────────────────┐
│                      MySQL                               │
│                                                          │
│  - 数据写入                                              │
│  - 生成Binlog                                            │
└─────────────────────────────────────────────────────────┘
                         │
                         ↓ 订阅Binlog
┌─────────────────────────────────────────────────────────┐
│                      Canal                               │
│                                                          │
│  - 伪装成MySQL Slave                                     │
│  - 订阅Binlog                                            │
│  - 解析Binlog                                            │
│  - 发送到MQ                                              │
└─────────────────────────────────────────────────────────┘
                         │
                         ↓ 发送消息
┌─────────────────────────────────────────────────────────┐
│                   RocketMQ / Kafka                       │
└─────────────────────────────────────────────────────────┘
                         │
                         ↓ 消费消息
┌─────────────────────────────────────────────────────────┐
│              Cache Sync Consumer                         │
│                                                          │
│  @RocketMQMessageListener                                │
│  public void onMessage(BinlogMessage msg) {              │
│      cache.evict(msg.getKey());  // 删除缓存             │
│  }                                                       │
└─────────────────────────────────────────────────────────┘
```

## 完整实现

### 步骤1：Canal配置

```yaml
# canal.properties
canal.instance.master.address=127.0.0.1:3306
canal.instance.dbUsername=canal
canal.instance.dbPassword=canal
canal.instance.connectionCharset=UTF-8

# 订阅的数据库和表
canal.instance.filter.regex=.*\\..*
# 只订阅user表
canal.instance.filter.regex=test\\.user
```

### 步骤2：Canal客户端

```java
/**
 * Canal客户端 - 订阅Binlog并发送到MQ
 */
@Component
@Slf4j
public class CanalClient {
    
    @Autowired
    private RocketMQTemplate rocketMQTemplate;
    
    private CanalConnector connector;
    
    @PostConstruct
    public void init() {
        // 创建Canal连接
        connector = CanalConnectors.newSingleConnector(
            new InetSocketAddress("127.0.0.1", 11111),
            "example",  // destination
            "",         // username
            ""          // password
        );
        
        // 启动订阅线程
        new Thread(this::subscribe).start();
    }
    
    /**
     * 订阅Binlog
     */
    private void subscribe() {
        try {
            connector.connect();
            connector.subscribe("test\\.user");  // 订阅user表
            connector.rollback();
            
            while (true) {
                // 获取指定数量的数据
                Message message = connector.getWithoutAck(100);
                long batchId = message.getId();
                int size = message.getEntries().size();
                
                if (batchId == -1 || size == 0) {
                    Thread.sleep(1000);
                    continue;
                }
                
                // 处理Binlog
                handleBinlog(message.getEntries());
                
                // 确认消费
                connector.ack(batchId);
            }
            
        } catch (Exception e) {
            log.error("Canal subscribe error", e);
        } finally {
            connector.disconnect();
        }
    }
    
    /**
     * 处理Binlog
     */
    private void handleBinlog(List<Entry> entries) {
        for (Entry entry : entries) {
            if (entry.getEntryType() != EntryType.ROWDATA) {
                continue;
            }
            
            try {
                RowChange rowChange = RowChange.parseFrom(entry.getStoreValue());
                EventType eventType = rowChange.getEventType();
                
                // 只处理UPDATE和DELETE事件
                if (eventType != EventType.UPDATE && eventType != EventType.DELETE) {
                    continue;
                }
                
                String tableName = entry.getHeader().getTableName();
                
                for (RowData rowData : rowChange.getRowDatasList()) {
                    // 提取主键ID
                    Long id = extractId(rowData, eventType);
                    
                    if (id != null) {
                        // 发送缓存删除消息
                        CacheDeleteMessage message = new CacheDeleteMessage();
                        message.setTableName(tableName);
                        message.setId(id);
                        message.setEventType(eventType.name());
                        message.setTimestamp(System.currentTimeMillis());
                        
                        rocketMQTemplate.syncSend(
                            "cache-delete-topic",
                            MessageBuilder.withPayload(message).build()
                        );
                        
                        log.info("Send cache delete message, table={}, id={}, eventType={}", 
                                tableName, id, eventType);
                    }
                }
                
            } catch (Exception e) {
                log.error("Handle binlog error", e);
            }
        }
    }
    
    /**
     * 提取主键ID
     */
    private Long extractId(RowData rowData, EventType eventType) {
        List<Column> columns = eventType == EventType.DELETE 
            ? rowData.getBeforeColumnsList() 
            : rowData.getAfterColumnsList();
        
        for (Column column : columns) {
            if (column.getIsKey() && "id".equals(column.getName())) {
                return Long.parseLong(column.getValue());
            }
        }
        
        return null;
    }
}
```

### 步骤3：消费MQ消息删除缓存

```java
/**
 * 消费Binlog消息，删除缓存
 */
@Component
@Slf4j
@RocketMQMessageListener(
    topic = "cache-delete-topic",
    consumerGroup = "cache-delete-consumer"
)
public class CacheDeleteConsumer implements RocketMQListener<CacheDeleteMessage> {
    
    @Autowired
    private CacheManager cacheManager;
    
    @Override
    public void onMessage(CacheDeleteMessage message) {
        try {
            String cacheName = getCacheName(message.getTableName());
            Cache cache = cacheManager.getCache(cacheName);
            
            if (cache != null) {
                cache.evict(message.getId());
                log.info("Delete cache by binlog, table={}, id={}", 
                        message.getTableName(), message.getId());
            }
            
        } catch (Exception e) {
            log.error("Delete cache by binlog failed, message={}", message, e);
            throw new RuntimeException(e);  // 触发重试
        }
    }
    
    private String getCacheName(String tableName) {
        // 表名映射到缓存名
        Map<String, String> mapping = new HashMap<>();
        mapping.put("user", "user");
        mapping.put("product", "product");
        
        return mapping.getOrDefault(tableName, tableName);
    }
}
```

### 步骤4：业务代码简化

```java
/**
 * 业务代码 - 只需要更新数据库
 */
@Service
public class UserService {
    
    @Autowired
    private UserRepository userRepository;
    
    /**
     * 更新用户 - 只更新数据库，缓存由Canal自动删除
     */
    @Transactional
    public void updateUser(User user) {
        // 只更新数据库
        userRepository.save(user);
        
        // 不需要手动删除缓存！
        // Canal会监听Binlog，自动发送消息删除缓存
        
        log.info("Update user success, userId={}", user.getId());
    }
    
    /**
     * 删除用户
     */
    @Transactional
    public void deleteUser(Long userId) {
        // 只删除数据库
        userRepository.deleteById(userId);
        
        // 不需要手动删除缓存！
        
        log.info("Delete user success, userId={}", userId);
    }
}
```

---
