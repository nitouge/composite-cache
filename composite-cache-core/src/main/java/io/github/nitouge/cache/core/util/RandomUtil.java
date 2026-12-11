package io.github.nitouge.cache.core.util;

import java.util.UUID;
import java.util.concurrent.ThreadLocalRandom;

/**
 * 随机工具类。
 *
 */
public final class RandomUtil {

    private RandomUtil() {
    }

    /**
     * 基于UUID生成随机字符串（用于trace id等）。
     */
    public static String getUUID() {
        return UUID.randomUUID().toString().replace("-", "");
    }

    /**
     * 给基础过期时间叠加随机抖动，用于缓解缓存雪崩（大量key同一时刻集体过期）。
     *
     * <p>返回值 = {@code base + random[0, base*ratio]}，落在 {@code [base, base*(1+ratio)]} 区间内，
     * 使不同key的过期时间被打散。
     *
     * <p>当 {@code base<=0}（永久/不过期）或 {@code ratio<=0}（关闭抖动）时，原样返回 {@code base}，
     * 保证"不设置TTL"的语义不被破坏。
     *
     * @param base  基础过期时间（任意时间单位，调用方自行保证单位一致）
     * @param ratio 抖动比例（如0.1表示最多上浮10%）
     * @return 叠加抖动后的过期时间
     */
    public static long jitter(long base, double ratio) {
        if (base <= 0 || ratio <= 0) {
            return base;
        }
        long delta = (long) (base * ratio);
        if (delta <= 0) {
            return base;
        }
        // 防溢出：nextLong(bound) 的bound必须 > 0，且base+delta不能越过Long.MAX_VALUE。
        // 极端配置（ratio很大乘上大base）会让base*ratio溢出/超出可加范围，收敛到"可安全上浮的上限"。
        long maxDelta = Long.MAX_VALUE - base;
        if (delta > maxDelta) {
            delta = maxDelta;
        }
        if (delta <= 0) {
            return base;
        }
        return base + ThreadLocalRandom.current().nextLong(delta + 1);
    }
}
