package io.github.nitouge.cache.test.perf;

import org.springframework.context.annotation.Profile;
import org.springframework.jdbc.core.BatchPreparedStatementSetter;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import java.sql.PreparedStatement;
import java.sql.SQLException;
import java.util.LinkedHashMap;
import java.util.Map;

/**
 * 压测数据准备端点（仅 {@code perf} profile生效）。
 *
 * <p>用于快速造百万级用户数据，避免手工写SQL/CSV。示例：
 * <pre>
 * curl -X POST 'http://127.0.0.1:8000/perf/seed?count=1000000'
 * curl 'http://127.0.0.1:8000/perf/ids'          # 拿minId/maxId给压测脚本用
 * curl -X POST 'http://127.0.0.1:8000/perf/clean' # 清理perf_前缀数据
 * </pre>
 *
 * 注意：造数会写MySQL并维护username唯一索引，百万级通常需要几十秒到数分钟。
 */
@RestController
@RequestMapping("/perf")
@Profile("perf")
public class PerfSeedController {

    private static final String LIKE_PERF = "perf\\_%";
    private static final String INSERT_SQL =
            "INSERT INTO t_user(username, email, age, address) VALUES (?, ?, ?, ?)";

    private final JdbcTemplate jdbcTemplate;

    public PerfSeedController(JdbcTemplate jdbcTemplate) {
        this.jdbcTemplate = jdbcTemplate;
    }

    @PostMapping("/seed")
    public Map<String, Object> seed(@RequestParam(defaultValue = "1000000") int count,
                                    @RequestParam(defaultValue = "true") boolean truncate) {
        long start = System.currentTimeMillis();
        long deleted = 0L;
        if (truncate) {
            deleted = jdbcTemplate.update("DELETE FROM t_user WHERE username LIKE ?", LIKE_PERF);
        }

        final int total = Math.max(0, count);
        final int batchSize = 2000;
        long inserted = 0L;
        for (int from = 0; from < total; from += batchSize) {
            final int batchFrom = from;
            final int batchTo = Math.min(total, from + batchSize);
            int[] rows = jdbcTemplate.batchUpdate(INSERT_SQL, new BatchPreparedStatementSetter() {
                @Override
                public void setValues(PreparedStatement ps, int i) throws SQLException {
                    int n = batchFrom + i;
                    ps.setString(1, "perf_" + n);
                    ps.setString(2, "perf_" + n + "@example.com");
                    ps.setInt(3, 20 + (n % 50));
                    ps.setString(4, "addr-" + (n % 1000));
                }

                @Override
                public int getBatchSize() {
                    return batchTo - batchFrom;
                }
            });
            for (int row : rows) {
                inserted += row;
            }
        }
        // rewriteBatchedStatements=true时JDBC可能返回SUCCESS_NO_INFO(-2)，按实际请求数回填
        if (inserted <= 0L) {
            inserted = total;
        }

        Map<String, Object> result = new LinkedHashMap<>();
        result.put("requested", total);
        result.put("inserted", inserted);
        result.put("deletedBeforeInsert", deleted);
        result.put("durationMs", System.currentTimeMillis() - start);
        result.putAll(range());
        return result;
    }

    @PostMapping("/clean")
    public Map<String, Object> clean() {
        long start = System.currentTimeMillis();
        int deleted = jdbcTemplate.update("DELETE FROM t_user WHERE username LIKE ?", LIKE_PERF);
        Map<String, Object> result = new LinkedHashMap<>();
        result.put("deleted", deleted);
        result.put("durationMs", System.currentTimeMillis() - start);
        return result;
    }

    /**
     * 返回perv_前缀数据的id范围与条数，供压测脚本随机取id。
     */
    @RequestMapping("/ids")
    public Map<String, Object> ids() {
        return range();
    }

    private Map<String, Object> range() {
        Map<String, Object> result = new LinkedHashMap<>();
        Map<String, Object> row = jdbcTemplate.queryForMap(
                "SELECT COUNT(*) AS cnt, MIN(id) AS minId, MAX(id) AS maxId FROM t_user WHERE username LIKE ?",
                LIKE_PERF);
        result.put("count", row.get("cnt"));
        result.put("minId", row.get("minId"));
        result.put("maxId", row.get("maxId"));
        return result;
    }
}
