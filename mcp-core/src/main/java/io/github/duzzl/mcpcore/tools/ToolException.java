package io.github.duzzl.mcpcore.tools;

/**
 * Thrown by tool handlers for problems the model should see and fix. Becomes a result with
 * {@code isError: true} instead of a protocol error.
 */
public final class ToolException extends Exception {
	public ToolException(String message) {
		super(message);
	}
}
