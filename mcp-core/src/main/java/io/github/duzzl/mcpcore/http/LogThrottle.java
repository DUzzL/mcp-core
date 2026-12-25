package io.github.duzzl.mcpcore.http;

import java.time.Duration;
import java.util.function.LongSupplier;

/**
 * Rate limit for one repeated log message: any web page can make the browser send rejected
 * requests in a loop, and Minecraft's log has no size cap. The first occurrence is logged, then at most one line per
 * interval, which reports how many occurrences were left out since the previous line.
 */
final class LogThrottle {
	private final long intervalNanos;
	private final LongSupplier clock;
	private boolean started;
	private long windowStart;
	private long suppressed;

	LogThrottle(Duration interval, LongSupplier nanoClock) {
		this.intervalNanos = interval.toNanos();
		this.clock = nanoClock;
	}

	LogThrottle(Duration interval) {
		this(interval, System::nanoTime);
	}

	/**
	 * Records one occurrence.
	 *
	 * @return -1 when this occurrence should not be logged, otherwise the number of occurrences left out before it
	 */
	synchronized long next() {
		long now = clock.getAsLong();
		if (!started || now - windowStart >= intervalNanos) {
			started = true;
			windowStart = now;
			long left = suppressed;
			suppressed = 0;
			return left;
		}
		suppressed++;
		return -1;
	}
}
