package io.github.duzzl.mcpcore;

import io.github.duzzl.mcpcore.tools.Tool;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;

/**
 * Tools, resources and prompts exposed by the server. Registration happens at startup; lists keep
 * registration order so {@code tools/list} is deterministic.
 */
public final class McpRegistry {
	private final Map<String, Tool> tools = new LinkedHashMap<>();
	private final Map<String, Resource> resources = new LinkedHashMap<>();
	private final Map<String, Prompt> prompts = new LinkedHashMap<>();

	public synchronized McpRegistry tool(Tool tool) {
		if (tools.putIfAbsent(tool.name(), tool) != null) {
			throw new IllegalArgumentException("Duplicate tool: " + tool.name());
		}
		return this;
	}

	public synchronized McpRegistry resource(Resource resource) {
		if (resources.putIfAbsent(resource.uri(), resource) != null) {
			throw new IllegalArgumentException("Duplicate resource: " + resource.uri());
		}
		return this;
	}

	public synchronized McpRegistry prompt(Prompt prompt) {
		if (prompts.putIfAbsent(prompt.name(), prompt) != null) {
			throw new IllegalArgumentException("Duplicate prompt: " + prompt.name());
		}
		return this;
	}

	public synchronized List<Tool> tools() {
		return new ArrayList<>(tools.values());
	}

	public synchronized Optional<Tool> tool(String name) {
		return Optional.ofNullable(tools.get(name));
	}

	public synchronized List<Resource> resources() {
		return new ArrayList<>(resources.values());
	}

	public synchronized Optional<Resource> resource(String uri) {
		return Optional.ofNullable(resources.get(uri));
	}

	public synchronized List<Prompt> prompts() {
		return new ArrayList<>(prompts.values());
	}

	public synchronized Optional<Prompt> prompt(String name) {
		return Optional.ofNullable(prompts.get(name));
	}
}
