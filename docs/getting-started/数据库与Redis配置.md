# 数据库与 Redis 配置（演示工程）

> 面向 `composite-cache-test` 演示工程；SQL 脚本位于 `composite-cache-test/src/main/resources/sql/init.sql`。
> 密码通过 `MYSQL_PASSWORD` / `REDIS_PASSWORD` 环境变量注入，不要把口令写进仓库。
> 相关：[QUICK_START](../../QUICK_START.md) · [配置指南](../CONFIGURATION_GUIDE.md)

---

## 📋 前置要求

- MySQL 5.7+ 或 MySQL 8.0+
- Redis 5.0+

---

## 🗄️ MySQL 数据库配置

### 1. 创建数据库

执行 SQL 脚本：

```bash
mysql -u root -p < composite-cache-test/src/main/resources/sql/init.sql
```

或者手动执行：

```sql
-- 创建数据库
CREATE DATABASE IF NOT EXISTS composite_cache_test 
DEFAULT CHARACTER SET utf8mb4 COLLATE utf8mb4_unicode_ci;

USE composite_cache_test;

-- 创建用户表
CREATE TABLE t_user (
    id BIGINT AUTO_INCREMENT PRIMARY KEY COMMENT '用户ID',
    username VARCHAR(50) NOT NULL COMMENT '用户名',
    email VARCHAR(100) COMMENT '邮箱',
    age INT COMMENT '年龄',
    address VARCHAR(200) COMMENT '地址',
    create_time DATETIME DEFAULT CURRENT_TIMESTAMP COMMENT '创建时间',
    update_time DATETIME DEFAULT CURRENT_TIMESTAMP ON UPDATE CURRENT_TIMESTAMP COMMENT '更新时间',
    UNIQUE KEY uk_username (username),
    KEY idx_email (email)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_unicode_ci COMMENT='用户表';

-- 插入测试数据
INSERT INTO t_user (username, email, age, address) VALUES
('Alice', 'alice@example.com', 25, 'Beijing'),
('Bob', 'bob@example.com', 30, 'Shanghai'),
('Charlie', 'charlie@example.com', 28, 'Guangzhou'),
('David', 'david@example.com', 35, 'Shenzhen'),
('Eve', 'eve@example.com', 22, 'Hangzhou'),
('Frank', 'frank@example.com', 27, 'Chengdu'),
('Grace', 'grace@example.com', 29, 'Wuhan'),
('Henry', 'henry@example.com', 31, 'Xian'),
('Ivy', 'ivy@example.com', 24, 'Nanjing'),
('Jack', 'jack@example.com', 33, 'Chongqing');
```

### 2. 修改配置文件

编辑 `src/main/resources/application.yml`，修改数据库连接信息：

```yaml
spring:
  datasource:
    url: jdbc:mysql://localhost:3306/composite_cache_test?useUnicode=true&characterEncoding=utf8&useSSL=false&serverTimezone=Asia/Shanghai&allowPublicKeyRetrieval=true
    username: root
    password: your_password_here  # 修改为你的MySQL密码
```

**配置说明**：

| 配置项 | 说明 | 示例 |
|--------|------|------|
| `url` | 数据库连接地址 | `jdbc:mysql://localhost:3306/composite_cache_test` |
| `username` | 数据库用户名 | `root` |
| `password` | 数据库密码 | `123456` |

---

## 🔴 Redis 配置

### 1. 启动 Redis

```bash
# Linux/Mac
redis-server

# Windows
redis-server.exe
```

### 2. 修改配置文件

编辑 `src/main/resources/application.yml`，修改 Redis 连接信息：

```yaml
spring:
  redis:
    host: localhost
    port: 6379
    password:  # 如果有密码请填写
    database: 0
```

**配置说明**：

| 配置项 | 说明 | 默认值 |
|--------|------|--------|
| `host` | Redis 服务器地址 | `localhost` |
| `port` | Redis 端口 | `6379` |
| `password` | Redis 密码 | 空（无密码） |
| `database` | Redis 数据库编号 | `0` |

---

## 🚀 启动应用

### 1. 确认配置

检查以下配置是否正确：

- [x] MySQL 数据库已创建
- [x] 测试数据已插入
- [x] `application.yml` 中的数据库密码已修改
- [x] Redis 服务已启动
- [x] `application.yml` 中的 Redis 配置已修改

### 2. 启动应用

```bash
# Maven
mvn spring-boot:run

# 或者运行打包产物（先执行 mvn -pl composite-cache-test -am -DskipTests package）
java -jar composite-cache-test/target/composite-cache-test-1.0.0-SNAPSHOT.jar
```

### 3. 验证启动

查看日志输出：

```
INFO  c.l.c.test.CacheTestApplication : Started CacheTestApplication in 3.5 seconds
INFO  c.l.c.a.CompositeCacheConfiguration : Creating CacheManager with RedissonClient
INFO  c.l.c.a.CompositeCacheConfiguration : Composite Cache initialized successfully
```

---

## 🧪 测试接口

### 1. 查询用户（测试缓存）

```bash
# 第一次查询（从数据库）
curl http://localhost:8080/api/users/1

# 第二次查询（从缓存，速度更快）
curl http://localhost:8080/api/users/1
```

### 2. 查询所有用户

```bash
curl http://localhost:8080/api/users
```

### 3. 创建用户

```bash
curl -X POST http://localhost:8080/api/users \
  -H "Content-Type: application/json" \
  -d '{
    "username": "TestUser",
    "email": "test@example.com",
    "age": 25,
    "address": "Test City"
  }'
```

### 4. 更新用户

```bash
curl -X PUT http://localhost:8080/api/users/1 \
  -H "Content-Type: application/json" \
  -d '{
    "id": 1,
    "username": "Alice",
    "email": "alice.new@example.com",
    "age": 26,
    "address": "Beijing"
  }'
```

### 5. 删除用户

```bash
curl -X DELETE http://localhost:8080/api/users/1
```

### 6. 清空缓存

```bash
curl -X POST http://localhost:8080/api/users/cache/clear
```

---

## 📊 查看缓存效果

### 1. 查看日志

第一次查询（从数据库）：

```
INFO  c.l.c.test.service.UserService : 从数据库查询用户, id=1
DEBUG c.l.c.annotation.aspect.CompositeAspect : [@CacheAble] Cache miss: cacheName=user, key=1
```

第二次查询（从缓存）：

```
DEBUG c.l.c.annotation.aspect.CompositeAspect : [@CacheAble] Cache hit: cacheName=user, key=1
```

### 2. 查看 Redis

```bash
# 连接到 Redis
redis-cli

# 查看所有缓存 key
KEYS *

# 查看具体的缓存值
GET cache:user:1
```

### 3. 性能对比

| 操作 | 第一次（数据库） | 第二次（缓存） | 提升 |
|------|-----------------|---------------|------|
| 查询用户 | ~500ms | ~5ms | 100倍 |
| 查询列表 | ~800ms | ~10ms | 80倍 |

---

## 🔧 常见问题

### Q1: 数据库连接失败

**错误信息**：
```
Communications link failure
```

**解决方法**：
1. 检查 MySQL 服务是否启动
2. 检查数据库地址、端口是否正确
3. 检查用户名、密码是否正确
4. 检查防火墙是否开放 3306 端口

### Q2: Redis 连接失败

**错误信息**：
```
Unable to connect to Redis
```

**解决方法**：
1. 检查 Redis 服务是否启动
2. 检查 Redis 地址、端口是否正确
3. 检查 Redis 密码是否正确
4. 检查防火墙是否开放 6379 端口

### Q3: 表不存在

**错误信息**：
```
Table 'composite_cache_test.t_user' doesn't exist
```

**解决方法**：
1. 执行 `composite-cache-test/src/main/resources/sql/init.sql` 脚本
2. 确认数据库名称是否正确

### Q4: 缓存不生效

**检查项**：
1. 确认 `composite-cache.enabled=true`
2. 确认 Redis 连接正常
3. 查看日志是否有错误信息
4. 确认注解是否正确使用

---

## 📝 配置文件模板

### application.yml（完整配置）

```yaml
server:
  port: 8080

spring:
  application:
    name: composite-cache-test
  
  # 数据源配置
  datasource:
    type: com.alibaba.druid.pool.DruidDataSource
    driver-class-name: com.mysql.cj.jdbc.Driver
    url: jdbc:mysql://localhost:3306/composite_cache_test?useUnicode=true&characterEncoding=utf8&useSSL=false&serverTimezone=Asia/Shanghai&allowPublicKeyRetrieval=true
    username: root
    password: your_password_here  # 修改这里
    druid:
      initial-size: 5
      min-idle: 5
      max-active: 20
  
  # Redis配置
  redis:
    host: localhost
    port: 6379
    password:  # 如果有密码请填写
    database: 0

# Composite Cache配置
composite-cache:
  enabled: true
  config:
    cache-mode: L1_L2
    composite:
      l1-cache-type: CAFFEINE
      l2-cache-type: REDIS

# MyBatis Plus配置
mybatis-plus:
  configuration:
    log-impl: org.apache.ibatis.logging.stdout.StdOutImpl
    map-underscore-to-camel-case: true

logging:
  level:
    io.github.nitouge.cache: DEBUG
    io.github.nitouge.cache.test.mapper: DEBUG
```

---

## 🎯 快速开始脚本

创建一个启动脚本 `start.sh`：

```bash
#!/bin/bash

echo "=== Composite Cache Test 启动脚本 ==="

# 1. 检查 MySQL
echo "1. 检查 MySQL..."
mysql -u root -p -e "SELECT 1" > /dev/null 2>&1
if [ $? -eq 0 ]; then
    echo "✅ MySQL 连接成功"
else
    echo "❌ MySQL 连接失败，请检查配置"
    exit 1
fi

# 2. 初始化数据库
echo "2. 初始化数据库..."
mysql -u root -p < composite-cache-test/src/main/resources/sql/init.sql
echo "✅ 数据库初始化完成"

# 3. 检查 Redis
echo "3. 检查 Redis..."
redis-cli ping > /dev/null 2>&1
if [ $? -eq 0 ]; then
    echo "✅ Redis 连接成功"
else
    echo "❌ Redis 连接失败，请启动 Redis"
    exit 1
fi

# 4. 启动应用
echo "4. 启动应用..."
mvn spring-boot:run

echo "=== 启动完成 ==="
```

---

**配置完成后，即可开始测试 Composite Cache！** 🎉
