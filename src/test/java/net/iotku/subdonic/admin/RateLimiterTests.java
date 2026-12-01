package net.iotku.subdonic.admin;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.*;

class RateLimiterTests {
    @Test
    void allowsUpToLimitThenBlocksUntilWindowPasses() {
        RateLimiter rl = new RateLimiter();
        for (int i = 0; i < 3; i++) assertTrue(rl.tryAcquire("u", 3, 1_000 + i));
        assertFalse(rl.tryAcquire("u", 3, 2_000));
        assertTrue(rl.tryAcquire("other", 3, 2_000)); // keys are independent
        assertTrue(rl.tryAcquire("u", 3, 61_001)); // first hit left the window
    }

    @Test
    void blockedAttemptsDoNotExtendTheBlock() {
        RateLimiter rl = new RateLimiter();
        assertTrue(rl.tryAcquire("u", 1, 0));
        for (int t = 1_000; t < 60_000; t += 1_000) assertFalse(rl.tryAcquire("u", 1, t));
        assertTrue(rl.tryAcquire("u", 1, 60_000));
    }
}
