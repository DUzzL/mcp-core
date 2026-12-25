package io.github.duzzl.mcpcore.http;

import java.util.List;
import java.util.Locale;
import java.util.Optional;
import java.util.Set;

/**
 * Transport-level checks that run before a request body is read. Pure logic so it can be unit-tested.
 * <ul>
 *   <li>Host must name the loopback address and our port (defeats DNS rebinding).</li>
 *   <li>Origin, if present, must be in the allowlist (blocks browser pages).</li>
 *   <li>Only POST with a JSON body is accepted on the endpoint.</li>
 * </ul>
 */
public final class RequestGuard {
	public static final String ENDPOINT = "/mcp";

	public record Rejection(int status, String message, String allowHeader) {
	}

	private final Set<String> allowedHosts;
	private final Set<String> allowedOrigins;
	private final long maxBodyBytes;
	private final String configFile;
	private final String splitHint;

	/** @param configFile, splitHint see {@link McpHttpServer.Options} */
	public RequestGuard(int port, List<String> allowedOrigins, long maxBodyBytes, String configFile, String splitHint) {
		this.allowedHosts = Set.of("127.0.0.1:" + port, "localhost:" + port, "[::1]:" + port);
		this.allowedOrigins = Set.copyOf(allowedOrigins);
		this.maxBodyBytes = maxBodyBytes;
		this.configFile = configFile;
		this.splitHint = splitHint;
	}

	/**
	 * @param hostHeaders   all Host header values (normally exactly one)
	 * @param originHeaders all Origin header values (empty for non-browser clients)
	 * @param contentLength declared body length, or -1 if unknown
	 */
	public Optional<Rejection> check(String method, String path, List<String> hostHeaders, List<String> originHeaders,
									 String contentType, long contentLength) {
		if (hostHeaders == null || hostHeaders.size() != 1
				|| !allowedHosts.contains(hostHeaders.getFirst().trim().toLowerCase(Locale.ROOT))) {
			return reject(403, "Forbidden: Host header must be 127.0.0.1, localhost or [::1] with this server's port");
		}
		if (originHeaders != null && !originHeaders.isEmpty()) {
			if (originHeaders.size() != 1 || !isAllowedOrigin(originHeaders.getFirst())) {
				return reject(403, "Forbidden: Origin not allowed. Browser pages cannot use this server; server.allowedOrigins only admits "
						+ "non-browser clients that send an Origin header");
			}
		}
		if (!ENDPOINT.equals(path)) {
			return reject(404, "Not found: the MCP endpoint is " + ENDPOINT);
		}
		if (!"POST".equals(method)) {
			return Optional.of(new Rejection(405, "Method not allowed: this server only accepts POST (no SSE stream, no sessions)", "POST"));
		}
		if (contentType == null || !mediaType(contentType).equals("application/json")) {
			return reject(415, "Unsupported media type: Content-Type must be application/json");
		}
		if (contentLength > maxBodyBytes) {
			return reject(413, tooLargeMessage(contentLength));
		}
		return Optional.empty();
	}

	/** The 413 message. @param size the request's size in bytes, or -1 when unknown (chunked) */
	public String tooLargeMessage(long size) {
		return "Payload too large: " + (size >= 0 ? "the request has " + size + " bytes, " : "") + "the maximum request size is "
				+ maxBodyBytes + " bytes (server.maxRequestBytes in config/" + configFile + ")."
				+ (splitHint.isEmpty() ? "" : " " + splitHint);
	}

	public long maxBodyBytes() {
		return maxBodyBytes;
	}

	private boolean isAllowedOrigin(String origin) {
		String normalized = origin.trim().toLowerCase(Locale.ROOT);
		if (normalized.endsWith("/")) {
			normalized = normalized.substring(0, normalized.length() - 1);
		}
		return allowedOrigins.contains(normalized);
	}

	private static String mediaType(String contentType) {
		int semicolon = contentType.indexOf(';');
		String type = semicolon >= 0 ? contentType.substring(0, semicolon) : contentType;
		return type.trim().toLowerCase(Locale.ROOT);
	}

	private static Optional<Rejection> reject(int status, String message) {
		return Optional.of(new Rejection(status, message, null));
	}
}
