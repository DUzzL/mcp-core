package io.github.duzzl.mcpcore.tools;

/**
 * An argument the model sent cannot be used. The unchecked counterpart of {@link ToolException} for code far below a
 * tool handler: the message is written for the model and returned as a tool error, without a stack trace in the log.
 */
public class InvalidInputException extends IllegalArgumentException {
	public InvalidInputException(String message) {
		super(message);
	}
}
