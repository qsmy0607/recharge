package cn.lkx.kami.support;

import java.util.ArrayDeque;
import java.util.Deque;

/**
 * 滑动窗口限流器，对齐上游「每分钟每 IP」的限额。
 *
 * <p>上游限额是按出口 IP 全局计的，所以这里必须用单例共享计数，
 * 不能按用户或按线程计数，否则一多就 429。
 */
public class SlidingWindowLimiter {

    private static final long WINDOW_MS = 60_000L;

    private final int limit;
    private final Deque<Long> stamps = new ArrayDeque<>();

    public SlidingWindowLimiter(int limit) {
        this.limit = Math.max(1, limit);
    }

    public synchronized boolean tryAcquire() {
        long now = System.currentTimeMillis();
        evict(now);
        if (stamps.size() >= limit) {
            return false;
        }
        stamps.addLast(now);
        return true;
    }

    /** 距离下一次可用的毫秒数，0 表示现在就能用。 */
    public synchronized long waitMillis() {
        long now = System.currentTimeMillis();
        evict(now);
        if (stamps.size() < limit) {
            return 0L;
        }
        return Math.max(0L, WINDOW_MS - (now - stamps.peekFirst()));
    }

    public int limit() {
        return limit;
    }

    private void evict(long now) {
        while (!stamps.isEmpty() && now - stamps.peekFirst() >= WINDOW_MS) {
            stamps.pollFirst();
        }
    }
}
