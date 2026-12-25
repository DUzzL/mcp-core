package io.github.duzzl.mcpcore.http;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

import java.util.List;
import java.util.Optional;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

class RequestGuardTest {
	private static final int PORT = 25596;
	private final RequestGuard guard = new RequestGuard(PORT, List.of("http://localhost:6274"), 1000, "testmcp.json", "Split it.");

	private Optional<RequestGuard.Rejection> check(List<String> host, List<String> origin) {
		return guard.check("POST", "/mcp", host, origin, "application/json", 10);
	}

	private static int status(Optional<RequestGuard.Rejection> rejection) {
		return rejection.map(RequestGuard.Rejection::status).orElse(200);
	}

	@ParameterizedTest
	@ValueSource(strings = {"127.0.0.1:25596", "localhost:25596", "LOCALHOST:25596", "[::1]:25596"})
	void acceptsLoopbackHostsWithOurPort(String host) {
		assertTrue(check(List.of(host), List.of()).isEmpty());
	}

	@ParameterizedTest
	@ValueSource(strings = {"127.0.0.1", "localhost", "127.0.0.1:80", "evil.example:25596", "attacker.com", "127.0.0.2:25596",
			"localhost.evil.com:25596", ""})
	void rejectsOtherHosts(String host) {
		assertEquals(403, status(check(List.of(host), List.of())));
	}

	@Test
	void rejectsMissingOrDuplicateHost() {
		assertEquals(403, status(check(null, List.of())));
		assertEquals(403, status(check(List.of(), List.of())));
		assertEquals(403, status(check(List.of("127.0.0.1:25596", "127.0.0.1:25596"), List.of())));
	}

	@Test
	void originAbsentIsAllowedListedIsAllowedOthersRejected() {
		List<String> host = List.of("127.0.0.1:25596");
		assertTrue(check(host, null).isEmpty());
		assertTrue(check(host, List.of()).isEmpty());
		assertTrue(check(host, List.of("http://localhost:6274")).isEmpty());
		assertTrue(check(host, List.of("HTTP://LOCALHOST:6274/")).isEmpty());
		assertEquals(403, status(check(host, List.of("http://localhost:6275"))));
		assertEquals(403, status(check(host, List.of("https://evil.example"))));
		assertEquals(403, status(check(host, List.of("null"))));
		assertEquals(403, status(check(host, List.of("http://127.0.0.1:25596"))), "same-origin pages are not trusted either");
		assertEquals(403, status(check(host, List.of("http://localhost:6274", "https://evil.example"))));
	}

	@Test
	void securityChecksRunBeforeRouting() {
		// A forged Host on an unknown path still gets 403, not 404.
		assertEquals(403, status(guard.check("GET", "/other", List.of("evil:1"), List.of(), null, -1)));
	}

	@Test
	void routingMethodContentTypeAndSize() {
		List<String> host = List.of("127.0.0.1:25596");
		assertEquals(404, status(guard.check("POST", "/", host, List.of(), "application/json", 1)));
		assertEquals(404, status(guard.check("POST", "/mcp/", host, List.of(), "application/json", 1)));

		Optional<RequestGuard.Rejection> get = guard.check("GET", "/mcp", host, List.of(), null, -1);
		assertEquals(405, status(get));
		assertEquals("POST", get.orElseThrow().allowHeader());
		assertEquals(405, status(guard.check("DELETE", "/mcp", host, List.of(), null, -1)));

		assertEquals(415, status(guard.check("POST", "/mcp", host, List.of(), null, 1)));
		assertEquals(415, status(guard.check("POST", "/mcp", host, List.of(), "text/plain", 1)));
		assertTrue(guard.check("POST", "/mcp", host, List.of(), "application/json; charset=utf-8", 1).isEmpty());

		assertTrue(guard.check("POST", "/mcp", host, List.of(), "application/json", 1000).isEmpty());
		assertEquals(413, status(guard.check("POST", "/mcp", host, List.of(), "application/json", 1001)));
		assertTrue(guard.check("POST", "/mcp", host, List.of(), "application/json", -1).isEmpty(), "unknown length is limited while reading");
	}
}
