package io.github.duzzl.mcpcore.http;

import org.junit.jupiter.api.Test;

import java.time.Duration;
import java.util.concurrent.atomic.AtomicLong;

import static org.junit.jupiter.api.Assertions.assertEquals;

/** T-2: rejected requests in a loop do not flood the game log. */
class LogThrottleTest {
	@Test
	void logsTheFirstThenOneLinePerIntervalWithTheCount() {
		AtomicLong now = new AtomicLong(1_000);
		LogThrottle throttle = new LogThrottle(Duration.ofMinutes(1), now::get);
		assertEquals(0, throttle.next(), "the first occurrence is logged");
		for (int i = 0; i < 10_000; i++) {
			assertEquals(-1, throttle.next());
		}
		now.addAndGet(Duration.ofSeconds(59).toNanos());
		assertEquals(-1, throttle.next());
		now.addAndGet(Duration.ofSeconds(1).toNanos());
		assertEquals(10_001, throttle.next(), "one line reports what was left out");
		assertEquals(-1, throttle.next());
		now.addAndGet(Duration.ofMinutes(5).toNanos());
		assertEquals(1, throttle.next());
	}
}
