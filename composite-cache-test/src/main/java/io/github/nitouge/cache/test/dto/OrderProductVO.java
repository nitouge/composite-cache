package io.github.nitouge.cache.test.dto;

import io.github.nitouge.cache.test.entity.Order;
import io.github.nitouge.cache.test.entity.Product;
import lombok.AllArgsConstructor;
import lombok.Data;
import lombok.NoArgsConstructor;

/**
 * 订单 + 商品 组合视图（级联加载的安全产物）。
 *
 * <p>由 {@code CacheTemplate.batchGetOrLoadCombined} 的assembler组合而成：它是一个<b>新对象</b>，
 * 不修改被缓存的 {@link Order}/{@link Product}，因此不会污染L1缓存
 *
 */
@Data
@NoArgsConstructor
@AllArgsConstructor
public class OrderProductVO {

    private Order order;

    private Product product;
}
