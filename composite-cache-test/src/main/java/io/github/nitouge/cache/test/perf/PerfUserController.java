package io.github.nitouge.cache.test.perf;

import io.github.nitouge.cache.annotation.CacheAble;
import io.github.nitouge.cache.annotation.Cache_L1;
import io.github.nitouge.cache.annotation.Cache_L2;
import io.github.nitouge.cache.core.api.Cache;
import io.github.nitouge.cache.core.api.CacheManager;
import io.github.nitouge.cache.core.api.CacheTemplate;
import io.github.nitouge.cache.core.consts.enums.CacheModeEnum;
import io.github.nitouge.cache.core.consts.enums.RedisLoadStrategyEnum;
import io.github.nitouge.cache.test.entity.User;
import io.github.nitouge.cache.test.mapper.UserMapper;
import org.springframework.context.annotation.Profile;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * 端到端压测端点（仅 {@code perf} profile生效）。
 *
 * <ul>
 *   <li>{@code GET /perf/users/{id}}：L1+L2缓存读（注解路径，含切面/序列化/HTTP全链路）</li>
 *   <li>{@code GET /perf/users/nocache/{id}}：直查DB基线</li>
 *   <li>{@code GET /perf/users/batch?ids=1,2,3}：批量缓存读（CacheTemplate）</li>
 *   <li>{@code GET /perf/users/clear}：清空perfUser缓存（冷缓存基线用）</li>
 * </ul>
 *
 * 缓存参数按压测规模设置：L1 maximumSize=20万、L2 TTL=30min、回源策略NONE（吞吐优先）。
 * 需要测击穿保护时把 {@code loadStrategy} 改为LOCK或LOGICAL_EXPIRE。
 */
@RestController
@RequestMapping("/perf/users")
@Profile("perf")
public class PerfUserController {

    private final UserMapper userMapper;
    private final CacheTemplate cacheTemplate;
    private final CacheManager cacheManager;

    public PerfUserController(UserMapper userMapper, CacheTemplate cacheTemplate, CacheManager cacheManager) {
        this.userMapper = userMapper;
        this.cacheTemplate = cacheTemplate;
        this.cacheManager = cacheManager;
    }

    @GetMapping("/{id}")
    @CacheAble(
            cacheName = "perfUser",
            keyExpr = "#id",
            cacheMode = CacheModeEnum.L1_L2,
            // 压测专用：TTL放大到1小时，避免10分钟L1过期在长跑中引入回源风暴，
            // 干扰"稳态命中"测量；生产环境按业务热度设置，不要照搬。
            cacheL1 = @Cache_L1(initialCapacity = 20000, maximumSize = 200000, TTL = 3600),
            cacheL2 = @Cache_L2(TTL = 3600, loadStrategy = RedisLoadStrategyEnum.NONE)
    )
    public User get(@PathVariable Long id) {
        return userMapper.selectById(id);
    }

    @GetMapping("/nocache/{id}")
    public User getNoCache(@PathVariable Long id) {
        return userMapper.selectById(id);
    }

    @GetMapping("/batch")
    public List<User> batch(@RequestParam String ids) {
        List<Long> userIds = parseIds(ids);
        if (userIds.isEmpty()) {
            return Collections.emptyList();
        }
        return cacheTemplate.batchGetOrLoadList("perfUser", userIds, User::getId,
                missed -> userMapper.selectBatchIds(missed));
    }

    @RequestMapping(value = "/clear", method = {org.springframework.web.bind.annotation.RequestMethod.GET,
            org.springframework.web.bind.annotation.RequestMethod.DELETE})
    public Map<String, Object> clearCache() {
        Cache cache = cacheManager.getCache("perfUser");
        if (cache != null) {
            cache.clear();
        }
        Map<String, Object> result = new LinkedHashMap<>();
        result.put("cache", "perfUser");
        result.put("cleared", cache != null);
        return result;
    }

    private List<Long> parseIds(String ids) {
        List<Long> result = new ArrayList<>();
        if (ids == null || ids.trim().isEmpty()) {
            return result;
        }
        for (String part : ids.split(",")) {
            String trimmed = part.trim();
            if (!trimmed.isEmpty()) {
                result.add(Long.parseLong(trimmed));
            }
        }
        return result;
    }
}
