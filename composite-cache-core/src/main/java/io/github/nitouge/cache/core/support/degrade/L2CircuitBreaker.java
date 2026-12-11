package io.github.nitouge.cache.core.support.degrade;

import lombok.Getter;
import lombok.extern.slf4j.Slf4j;

import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicLong;

/**
 * L2（Redis）运行期降级熔断器。
 *
 * <p>用于在Redis抖动/不可用时保护应用：连续失败达阈值后<b>短路</b>，让调用方快速降级（仅L1 + 回源DB），
 * 而不是每个请求都卡在Redis超时上；Redis恢复后自动闭合。
 *
 * <h3>状态机</h3>
 * <pre>
 * CLOSED  正常放行；连续失败计数达failureThreshold → OPEN
 * OPEN    短路（不打Redis），直接降级；经过openMillis → 进入HALF_OPEN
 * HALF_OPEN 只放行<b>一个</b>试探请求：成功 → CLOSED（恢复），失败 → OPEN（重新计时）
 * </pre>
 *
 * <p>线程安全。{@code enabled=false} 时为透明直通（{@link #allowRequest()} 恒为true，回调为空操作），
 * 保证未开启降级时零行为变化。
 *
 */
@Slf4j
public class L2CircuitBreaker {

    public enum State {
        CLOSED, OPEN, HALF_OPEN
    }

    /** 是否启用熔断降级。
     */
    @Getter
    private final boolean enabled;

    /** 连续失败达到该次数后打开熔断。 */
    private final int failureThreshold;

    /** 熔断打开持续时长（ms），到期转入半开试探。 */
    private final long openMillis;

    /** 当前状态（volatile：读路径无锁读取）。 */
    private volatile State state = State.CLOSED;

    /** 连续失败计数（成功即清零）。 */
    private final AtomicInteger consecutiveFailures = new AtomicInteger(0);

    /** 本次OPEN的开启时间戳，用于判断是否到期进入半开。 */
    private final AtomicLong openedAt = new AtomicLong(0L);

    /**
     * HALF_OPEN（或OPEN窗口刚到）下只允许一个试探请求在途，避免恢复探测时的并发冲击。
     */
    private final AtomicBoolean trialInFlight = new AtomicBoolean(false);

    /**
     * 状态迁移锁：保证"OPEN窗口到期 → HALF_OPEN"的判定与写入是原子的。
     *
     * <p>若无锁，一个在 {@code onSuccess()} 把状态恢复成CLOSED之前就读到OPEN的线程，
     * 会在恢复之后把状态写回HALF_OPEN（不再负责推进），使已恢复的熔断器退化为半开。
     */
    private final Object stateLock = new Object();

    /** 试探令牌的占用时间戳（ms），用于"持有者未回报"超时自愈。 */
    private volatile long trialStartedAt = 0L;

    /**
     * 试探令牌的最长持有时间（ms）。
     *
     * <p>调用方在拿到令牌后<b>必须</b>回报成功/失败；若因为抛 {@link Error}、线程中断、进程内bug等原因没回报，
     * 该令牌永不释放 → 熔断器永久停在HALF_OPEN、后续所有Redis调用被短路（L2永久降级）。
     * 超过该时间即视为"试探丢失"，复位回OPEN重新计时。
     */
    private final long trialTimeoutMillis;

    public L2CircuitBreaker(boolean enabled, int failureThreshold, long openMillis) {
        this.enabled = enabled;
        this.failureThreshold = failureThreshold > 0 ? failureThreshold : 5;
        this.openMillis = openMillis > 0 ? openMillis : 10_000L;
        // 试探超时取"打开时长"与30s的较大者：既不会比正常Redis超时更短而误判，也不会无限挂住
        this.trialTimeoutMillis = Math.max(this.openMillis, 30_000L);
    }

    /** 当前熔断状态（CLOSED/OPEN/HALF_OPEN）。 */
    public State state() {
        return state;
    }

    /**
     * 是否放行本次Redis调用。
     *
     * <p>返回false表示熔断短路，调用方应直接走降级路径（不要触碰Redis）。
     * 返回true表示放行；若此次是HALF_OPEN试探，调用方<b>必须</b>随后调用 {@link #onSuccess()} 或
     * {@link #onFailure()}，否则试探令牌不会释放，熔断器将无法恢复。
     */
    public boolean allowRequest() {
        if (!enabled) {
            return true;
        }
        if (state == State.CLOSED) {
            return true;
        }
        long now = System.currentTimeMillis();

        if (state == State.OPEN) {
            // 窗口未到期：短路
            if (now - openedAt.get() < openMillis) {
                return false;
            }
            // 窗口已到期：原子地把OPEN推进为HALF_OPEN（避免把并发中刚恢复的CLOSED写回HALF_OPEN）
            synchronized (stateLock) {
                if (state == State.OPEN && now - openedAt.get() >= openMillis) {
                    state = State.HALF_OPEN;
                    // 新窗口开始：清空上一轮可能残留的令牌
                    trialInFlight.set(false);
                    trialStartedAt = 0L;
                }
            }
            // 抢锁期间状态可能已被其它线程推进，按最新状态判断
            if (state == State.CLOSED) {
                return true;
            }
            if (state == State.OPEN) {
                return false;
            }
        }

        // HALF_OPEN：仅放行一个试探
        if (trialInFlight.compareAndSet(false, true)) {
            trialStartedAt = now;
            return true;
        }

        // 令牌长时间未归还（调用方未回报）：视为试探丢失，复位回OPEN重新计时，避免永久降级
        if (now - trialStartedAt > trialTimeoutMillis) {
            synchronized (stateLock) {
                if (state == State.HALF_OPEN && trialInFlight.get()
                        && now - trialStartedAt > trialTimeoutMillis) {
                    log.warn("[L2CircuitBreaker] half-open trial not reported within {}ms, reset to OPEN (self-heal)",
                            trialTimeoutMillis);
                    openedAt.set(now);
                    state = State.OPEN;
                    trialInFlight.set(false);
                }
            }
        }
        return false;
    }

    /**
     * Redis调用成功（或返回正常结果 / 抛出非连接类异常——说明连接健康）时回调。
     */
    public void onSuccess() {
        if (!enabled) {
            return;
        }
        consecutiveFailures.set(0);
        if (state != State.CLOSED) {
            state = State.CLOSED;
            trialInFlight.set(false);
            log.info("[L2CircuitBreaker] redis recovered -> CLOSED");
        }
    }

    /**
     * Redis连接类调用失败（超时/连接异常）时回调。
     */
    public void onFailure() {
        if (!enabled) {
            return;
        }
        if (state == State.HALF_OPEN) {
            // 试探失败：重新打开并计时
            openedAt.set(System.currentTimeMillis());
            state = State.OPEN;
            trialInFlight.set(false);
            log.warn("[L2CircuitBreaker] half-open trial failed -> OPEN for {}ms", openMillis);
            return;
        }
        int failures = consecutiveFailures.incrementAndGet();
        if (failures >= failureThreshold && state == State.CLOSED) {
            openedAt.set(System.currentTimeMillis());
            state = State.OPEN;
            log.warn("[L2CircuitBreaker] failure threshold({}) reached -> OPEN for {}ms", failureThreshold, openMillis);
        }
    }
}
