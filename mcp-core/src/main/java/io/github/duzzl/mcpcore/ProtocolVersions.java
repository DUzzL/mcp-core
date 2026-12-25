package io.github.duzzl.mcpcore;

import java.util.List;
import java.util.stream.Stream;

/**
 * MCP protocol revisions this server speaks. Modern revisions carry the version in every request's
 * {@code _meta}; legacy revisions negotiate it once with {@code initialize}.
 */
public final class ProtocolVersions {
	public static final List<String> MODERN = List.of("2026-07-28");
	public static final List<String> LEGACY = List.of("2025-11-25", "2025-06-18", "2025-03-26");
	/** Version assumed for legacy requests without an MCP-Protocol-Version header (spec allows this). */
	public static final String LEGACY_DEFAULT = "2025-03-26";

	private ProtocolVersions() {
	}

	public static boolean isModern(String version) {
		return MODERN.contains(version);
	}

	public static boolean isLegacy(String version) {
		return LEGACY.contains(version);
	}

	public static List<String> all() {
		return Stream.concat(MODERN.stream(), LEGACY.stream()).toList();
	}
}
