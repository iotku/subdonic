package net.iotku.subdonic.admin;

import java.util.ArrayDeque;
import java.util.Deque;
import java.util.concurrent.ConcurrentHashMap;

/** Sliding one-minute window limiter, keyed by an arbitrary string (category + user). */
public class RateLimiter {
    private static final long WINDOW_MS = 60_000;
    private final ConcurrentHashMap<String, Deque<Long>> hits = new ConcurrentHashMap<>();

    /** Record an attempt; @return false (and don't count it) if the key already used up {@code limit} in the window. */
    public boolean tryAcquire(String key, int limit, long nowMs) {
        if (hits.size() > 10_000) purge(nowMs);
        Deque<Long> q = hits.computeIfAbsent(key, k -> new ArrayDeque<>());
        synchronized (q) {
            while (!q.isEmpty() && nowMs - q.peekFirst() >= WINDOW_MS) q.pollFirst();
            if (q.size() >= limit) return false;
            q.addLast(nowMs);
            return true;
        }
    }

    private void purge(long nowMs) {
        hits.entrySet().removeIf(e -> {
            synchronized (e.getValue()) {
                Long last = e.getValue().peekLast();
                return last == null || nowMs - last >= WINDOW_MS;
            }
        });
    }
}
