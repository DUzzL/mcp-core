package io.github.duzzl.mcpcore.config;

import org.slf4j.Logger;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.regex.Pattern;

/**
 * The "server" section of a mod's config file. The bind address is not configurable: the server always binds to
 * 127.0.0.1. Each mod subclasses this with a no-argument constructor that sets its own defaults, because Gson creates
 * nested config objects through that constructor.
 */
public abstract class ServerConfig {
	/** Upper bound of maxRequestBytes. Bodies are only buffered as they arrive. */
	public static final int MAX_REQUEST_BYTES = 64 << 20;

	private static final Pattern ORIGIN = Pattern.compile("^https?://[a-z0-9.\\-\\[\\]:]+$");

	/** TCP port on 127.0.0.1. */
	public int port;
	/**
	 * Origins (scheme://host[:port]) allowed to call the server. Requests without an Origin header are
	 * allowed; requests with any other Origin are rejected with 403. Empty by default.
	 */
	public List<String> allowedOrigins = new ArrayList<>();
	/** Maximum accepted HTTP request body size in bytes. */
	public int maxRequestBytes;
	/**
	 * "standard" lists the tools a model needs for everyday work. "full" also lists the low-level and diagnostic
	 * tools (e.g. test_job), which cost context in every session.
	 */
	public String toolProfile = "standard";
	/**
	 * Also send tool results as MCP structuredContent. Off by default: the same JSON is already in the text
	 * block, and clients that pass both to the model pay for it twice.
	 */
	public boolean structuredContent = false;

	protected ServerConfig(int port, int maxRequestBytes) {
		this.port = port;
		this.maxRequestBytes = maxRequestBytes;
	}

	public final boolean fullProfile() {
		return "full".equals(toolProfile);
	}

	/** Replaces invalid values with the ones from {@code defaults} and records a warning for each. */
	public final void validate(ServerConfig defaults, List<String> warnings) {
		if (port < 1024 || port > 65535) {
			warnings.add("server.port must be between 1024 and 65535, using " + defaults.port);
			port = defaults.port;
		}
		if (!"standard".equals(toolProfile) && !"full".equals(toolProfile)) {
			warnings.add("server.toolProfile must be \"standard\" or \"full\", using " + defaults.toolProfile);
			toolProfile = defaults.toolProfile;
		}
		if (maxRequestBytes < 1024 || maxRequestBytes > MAX_REQUEST_BYTES) {
			warnings.add("server.maxRequestBytes must be between 1024 and " + MAX_REQUEST_BYTES + ", using " + defaults.maxRequestBytes);
			maxRequestBytes = defaults.maxRequestBytes;
		}
		List<String> origins = new ArrayList<>();
		if (allowedOrigins != null) {
			for (String origin : allowedOrigins) {
				String normalized = origin == null ? "" : origin.trim().toLowerCase(Locale.ROOT);
				if (normalized.endsWith("/")) {
					normalized = normalized.substring(0, normalized.length() - 1);
				}
				if (ORIGIN.matcher(normalized).matches()) {
					origins.add(normalized);
				} else {
					warnings.add("server.allowedOrigins entry '" + origin + "' ignored, expected scheme://host[:port] (no wildcards)");
				}
			}
		}
		allowedOrigins = origins;
	}

	/**
	 * The port from an environment variable if it holds a valid one, else {@code configured}. Lets game tests and
	 * parallel checkouts run beside a normal game.
	 *
	 * @param variable name of the variable, for the warning about an invalid value
	 * @param value    its value, or null
	 */
	public static int portOverride(String variable, String value, int configured, Logger logger) {
		if (value == null || value.isBlank()) {
			return configured;
		}
		try {
			int port = Integer.parseInt(value.trim());
			if (port >= 1 && port <= 65535) {
				return port;
			}
		} catch (NumberFormatException ignored) {
			// fall through to the warning
		}
		logger.warn("Ignoring invalid {}={}", variable, value);
		return configured;
	}
}
