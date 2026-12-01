package io.github.nitouge.cache.test.service;

import io.github.nitouge.cache.core.api.CacheTemplate;
import io.github.nitouge.cache.test.dto.OrderProductVO;
import io.github.nitouge.cache.test.dto.UserOrdersVO;
import io.github.nitouge.cache.test.entity.Order;
import io.github.nitouge.cache.test.entity.Product;
import io.github.nitouge.cache.test.entity.User;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Service;

import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.stream.Collectors;

/**
 * 批量缓存操作测试服务
 * 
 * <p>演示 BatchCacheOperations 的所有方法使用
 * 
 */
@Slf4j
@Service
public class BatchCacheTestService {

    @Autowired
    private CacheTemplate batchCacheOperations;

    @Autowired
    private UserService userService;

    @Autowired
    private OrderService orderService;

    @Autowired
    private ProductService productService;

    /**
     * 测试1：批量获取或加载用户（返回List）
     */
    public List<User> batchGetUsers(List<Long> userIds) {
        log.info("=== 测试批量获取用户 ===");
        
        return batchCacheOperations.batchGetOrLoadList(
            "user",
            userIds,
            User::getId,
            ids -> {
                log.info("缓存未命中，从数据库加载用户: {}", ids);
                return userService.getUsersByIds(ids);
            }
        );
    }

    /**
     * 测试2：批量获取或加载用户（返回Map）
     */
    public Map<Long, User> batchGetUsersAsMap(List<Long> userIds) {
        log.info("=== 测试批量获取用户（Map形式） ===");
        
        return batchCacheOperations.batchGetOrLoadAsMap(
            "user",
            userIds,
            User::getId,
            ids -> {
                log.info("缓存未命中，从数据库加载用户: {}", ids);
                return userService.getUsersByIds(ids);
            }
        );
    }

    /**
     * 测试3：批量更新用户缓存
     */
    public void batchPutUsers(List<User> users) {
        log.info("=== 测试批量更新用户缓存 ===");
        
        batchCacheOperations.batchPut(
            "user",
            users,
            User::getId
        );
        
        log.info("批量更新了 {} 个用户缓存", users.size());
    }

    /**
     * 测试4：批量删除用户缓存
     */
    public void batchEvictUsers(List<Long> userIds) {
        log.info("=== 测试批量删除用户缓存 ===");
        
        batchCacheOperations.batchEvict("user", userIds);
        
        log.info("批量删除了 {} 个用户缓存", userIds.size());
    }

    /**
     * 测试7：订单 + 商品级联加载（<b>安全版 DTO</b>）。
     *
     * <p>用 {@code batchGetOrLoadCombined} 的 assembler 组装新的 {@link OrderProductVO}，
     * <b>不修改被缓存的 Order</b>。旧实现（{@code batchGetOrLoadWithRelated} + {@code order.setProduct(...)}）
     * 在命中 L1 时会污染缓存且并发不安全，已从示例中删除（T1-5）。
     */
    public List<OrderProductVO> getOrdersWithProducts(List<Long> orderIds) {
        log.info("=== 测试级联加载：订单 + 商品（安全版 DTO） ===");

        return batchCacheOperations.batchGetOrLoadCombined(
            "order",
            orderIds,
            Order::getId,
            // 主数据加载器：加载订单
            ids -> {
                log.info("加载订单主数据: {}", ids);
                return orderService.getOrdersByIds(ids);
            },
            // 关联数据加载器：仅返回 productId -> Product，不修改 order
            orders -> {
                List<Long> productIds = orders.stream()
                    .map(Order::getProductId)
                    .distinct()
                    .collect(Collectors.toList());
                if (productIds.isEmpty()) {
                    return new HashMap<>();
                }
                List<Product> products = batchCacheOperations.batchGetOrLoadList(
                    "product",
                    productIds,
                    Product::getId,
                    ids -> {
                        log.info("加载商品数据: {}", ids);
                        return productService.getProductsByIds(ids);
                    }
                );
                return products.stream().collect(Collectors.toMap(Product::getId, p -> p));
            },
            // assembler：组合出新 DTO（不 mutate order/product）
            (order, product) -> new OrderProductVO(order, product)
        );
    }

    /**
     * 测试8.5：级联加载（<b>安全版</b>）—— 用户 + 订单，返回组合 DTO，<b>不修改被缓存对象</b>。
     *
     * <p>用 {@code batchGetOrLoadCombined} 的 assembler 组合出新的 {@link UserOrdersVO}，
     * 主对象（被缓存的 User/Order）保持只读；示例中曾用 {@code batchGetOrLoadWithRelated} + setter
     * 把关联挂到被缓存对象上（会污染 L1 缓存），该写法已删除（T1-5）。
     *
     * <p>同时演示 {@code CacheTemplate.chunkedLoadList}：把主数据回源按片切分（此处每片 2 个，便于在日志/调试中观察分片），
     * 避免超大 {@code IN(...)}。
     */
    public List<UserOrdersVO> getUsersWithOrdersVO(List<Long> userIds) {
        log.info("=== 级联加载（安全版 DTO）：用户 + 订单 ===");

        return batchCacheOperations.batchGetOrLoadCombined(
                "user",
                userIds,
                User::getId,
                // 主数据加载器：批量加载用户；用 chunkedLoadList 演示 DB 分片（每片 2 个）
                ids -> CacheTemplate.chunkedLoadList(ids, 2, chunk -> {
                    log.info("加载用户分片（来自 DB）: {}", chunk);
                    return userService.getUsersByIds(chunk);
                }),
                // 关联加载器：返回 userId -> 该用户的订单列表（仅返回，绝不修改主对象 user）
                users -> {
                    List<Long> uids = users.stream().map(User::getId).collect(Collectors.toList());
                    List<Order> orders = orderService.getOrdersByUserIds(uids);
                    log.info("加载到 {} 条订单，按 userId 分组", orders.size());
                    return orders.stream().collect(Collectors.groupingBy(Order::getUserId));
                },
                // assembler：组合出新的 UserOrdersVO（不 mutate user/order）
                (user, orders) -> new UserOrdersVO(user, orders == null ? java.util.Collections.emptyList() : orders));
    }

    /**
     * 测试8：完整的批量操作流程
     *
     * <p>演示：查询 -> 更新 -> 删除 的完整流程
     */
    public void testCompleteBatchFlow(List<Long> userIds) {
        log.info("=== 测试完整批量操作流程 ===");
        
        // 1. 批量查询
        log.info("步骤1：批量查询用户");
        List<User> users = batchCacheOperations.batchGetOrLoadList(
            "user",
            userIds,
            User::getId,
            ids -> userService.getUsersByIds(ids)
        );
        log.info("查询到 {} 个用户", users.size());
        
        // 2. 修改数据
        log.info("步骤2：修改用户数据");
        users.forEach(user -> {
            user.setAddress("Updated Address - " + System.currentTimeMillis());
        });
        
        // 3. 批量更新缓存
        log.info("步骤3：批量更新缓存");
        batchCacheOperations.batchPut("user", users, User::getId);
        log.info("更新了 {} 个用户缓存", users.size());
        
        // 4. 验证缓存
        log.info("步骤4：验证缓存（应该从缓存读取）");
        List<User> cachedUsers = batchCacheOperations.batchGetOrLoadList(
            "user",
            userIds,
            User::getId,
            ids -> {
                log.warn("不应该执行到这里！数据应该从缓存读取");
                return userService.getUsersByIds(ids);
            }
        );
        log.info("从缓存读取到 {} 个用户", cachedUsers.size());
        
        // 5. 批量删除缓存
        log.info("步骤5：批量删除缓存");
        batchCacheOperations.batchEvict("user", userIds);
        log.info("删除了 {} 个用户缓存", userIds.size());
        
        log.info("=== 完整批量操作流程测试完成 ===");
    }
}
