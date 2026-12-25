package io.github.duzzl.mcpcore;

import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonPrimitive;
import io.github.duzzl.mcpcore.jobs.Job;
import io.github.duzzl.mcpcore.jsonrpc.JsonRpc;
import io.github.duzzl.mcpcore.jsonrpc.JsonRpcException;
import io.github.duzzl.mcpcore.tools.InvalidInputException;
import io.github.duzzl.mcpcore.tools.SchemaValidator;
import io.github.duzzl.mcpcore.tools.Tool;
import io.github.duzzl.mcpcore.tools.ToolException;
import io.github.duzzl.mcpcore.tools.ToolResult;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.nio.charset.StandardCharsets;
import java.util.Base64;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * Transport-independent MCP request handling for both protocol eras.
 * <ul>
 *   <li><b>Modern</b> (2026-07-28): stateless, version and client capabilities in every request's
 *   {@code _meta}, HTTP headers mirror the body and are validated, {@code server/discover}.</li>
 *   <li><b>Legacy</b> (2025-11-25 and earlier): {@code initialize} handshake, version in the
 *   {@code MCP-Protocol-Version} header. No session IDs are minted (sessions are optional there).</li>
 * </ul>
 */
public final class McpDispatcher {
	static final String META_PROTOCOL_VERSION = "io.modelcontextprotocol/protocolVersion";
	static final String META_CLIENT_CAPABILITIES = "io.modelcontextprotocol/clientCapabilities";
	static final String META_SERVER_INFO = "io.modelcontextprotocol/serverInfo";
	private static final Set<String> NAMED_METHODS = Set.of("tools/call", "resources/read", "prompts/get");
	private static final Set<String> CACHEABLE_METHODS = Set.of("server/discover", "tools/list", "resources/list",
			"resources/read", "resources/templates/list", "prompts/list");
	/** Freshness hint for cacheable results. Lists are static; resource contents change with jobs. */
	private static final long LIST_TTL_MS = 60_000;

	public record ServerInfo(String name, String title, String version, String instructions) {
	}

	/** Case-insensitive access to request headers. */
	public interface Headers {
		String first(String name);
	}

	/** HTTP status plus JSON body; a null body means "202 Accepted, no content". */
	public record Response(int status, JsonObject body) {
	}

	private enum Era {MODERN, LEGACY}

	private final McpRegistry registry;
	private final ServerInfo serverInfo;
	private final boolean structuredContent;
	private final Logger logger;

	public McpDispatcher(McpRegistry registry, ServerInfo serverInfo) {
		this(registry, serverInfo, false);
	}

	/** @param structuredContent also send tool results as MCP structuredContent */
	public McpDispatcher(McpRegistry registry, ServerInfo serverInfo, boolean structuredContent) {
		this.registry = registry;
		this.serverInfo = serverInfo;
		this.structuredContent = structuredContent;
		this.logger = LoggerFactory.getLogger(serverInfo.title());
	}

	public Response handle(Headers headers, String body) {
		JsonRpc.Message message;
		try {
			message = JsonRpc.parse(body);
		} catch (JsonRpcException e) {
			return errorResponse(e);
		}
		if (message.isNotification()) {
			// notifications/initialized, notifications/cancelled, ...: nothing to do, no response allowed.
			return new Response(202, null);
		}
		try {
			Era era = detectEra(headers, message);
			JsonObject result = route(era, message);
			if (era == Era.MODERN) {
				decorateModern(message.method(), result);
			}
			return new Response(200, JsonRpc.result(message.id(), result));
		} catch (JsonRpcException e) {
			return errorResponse(e.id() == null ? e.withId(message.id()) : e);
		} catch (RuntimeException e) {
			logger.warn("Unexpected error while handling {}", message.method(), e);
			return new Response(500, JsonRpc.error(message.id(), JsonRpc.INTERNAL_ERROR, "Internal error while handling " + message.method(), null));
		}
	}

	private Era detectEra(Headers headers, JsonRpc.Message message) throws JsonRpcException {
		JsonObject meta = objectOrNull(message.params().get("_meta"));
		String metaVersion = meta == null ? null : stringOrNull(meta.get(META_PROTOCOL_VERSION));
		String headerVersion = headers.first("MCP-Protocol-Version");

		if (metaVersion != null) {
			validateModern(headers, message, meta, metaVersion, headerVersion);
			return Era.MODERN;
		}
		if (headerVersion != null && ProtocolVersions.isModern(headerVersion)) {
			throw new JsonRpcException(JsonRpc.HEADER_MISMATCH, "Header mismatch: MCP-Protocol-Version is '" + headerVersion
					+ "' but the request has no _meta." + META_PROTOCOL_VERSION, message.id(), null, 400);
		}
		if (headerVersion != null && !ProtocolVersions.isLegacy(headerVersion) && !"initialize".equals(message.method())) {
			throw unsupportedVersion(headerVersion, ProtocolVersions.all(), message.id());
		}
		return Era.LEGACY;
	}

	private static void validateModern(Headers headers, JsonRpc.Message message, JsonObject meta, String metaVersion,
									   String headerVersion) throws JsonRpcException {
		if (!ProtocolVersions.isModern(metaVersion)) {
			throw unsupportedVersion(metaVersion, ProtocolVersions.MODERN, message.id());
		}
		if (!metaVersion.equals(headerVersion)) {
			throw headerMismatch("MCP-Protocol-Version header value '" + headerVersion + "' does not match body value '" + metaVersion + "'", message);
		}
		String methodHeader = headers.first("Mcp-Method");
		if (!message.method().equals(methodHeader)) {
			throw headerMismatch("Mcp-Method header value '" + methodHeader + "' does not match body value '" + message.method() + "'", message);
		}
		if (NAMED_METHODS.contains(message.method())) {
			String bodyName = stringOrNull(message.params().get("resources/read".equals(message.method()) ? "uri" : "name"));
			String nameHeader = headers.first("Mcp-Name");
			String decoded = decodeHeaderValue(nameHeader);
			if (bodyName == null || !bodyName.equals(decoded)) {
				throw headerMismatch("Mcp-Name header value '" + nameHeader + "' does not match body value '" + bodyName + "'", message);
			}
		}
		if (objectOrNull(meta.get(META_CLIENT_CAPABILITIES)) == null) {
			throw new JsonRpcException(JsonRpc.INVALID_PARAMS, "Invalid params: _meta." + META_CLIENT_CAPABILITIES + " is required",
					message.id(), null, 400);
		}
	}

	/** Decodes the {@code =?base64?...?=} sentinel used for non-ASCII header values. */
	static String decodeHeaderValue(String value) {
		if (value == null) {
			return null;
		}
		if (value.startsWith("=?base64?") && value.endsWith("?=") && value.length() >= 11) {
			try {
				return new String(Base64.getDecoder().decode(value.substring(9, value.length() - 2)), StandardCharsets.UTF_8);
			} catch (IllegalArgumentException e) {
				return null;
			}
		}
		return value;
	}

	private JsonObject route(Era era, JsonRpc.Message message) throws JsonRpcException {
		JsonObject params = message.params();
		return switch (message.method()) {
			case "initialize" -> {
				if (era == Era.MODERN) {
					throw methodNotFound(era, message);
				}
				yield initialize(params);
			}
			case "ping" -> {
				if (era == Era.MODERN) {
					throw methodNotFound(era, message);
				}
				yield new JsonObject();
			}
			case "server/discover" -> discover();
			case "tools/list" -> toolsList();
			case "tools/call" -> toolsCall(params);
			case "resources/list" -> resourcesList();
			case "resources/read" -> resourcesRead(era, params);
			case "resources/templates/list" -> {
				JsonObject result = new JsonObject();
				result.add("resourceTemplates", new JsonArray());
				yield result;
			}
			case "prompts/list" -> promptsList();
			case "prompts/get" -> promptsGet(params);
			default -> throw methodNotFound(era, message);
		};
	}

	/**
	 * Modern revisions require 404 for unknown methods. Legacy clients treat 404 as "session expired" or a
	 * transport failure, so they get the JSON-RPC error with 200.
	 */
	private static JsonRpcException methodNotFound(Era era, JsonRpc.Message message) {
		return new JsonRpcException(JsonRpc.METHOD_NOT_FOUND, "Method not found: " + message.method(), message.id(), null,
				era == Era.MODERN ? 404 : 200);
	}

	private JsonObject initialize(JsonObject params) {
		String requested = stringOrNull(params.get("protocolVersion"));
		String negotiated = requested != null && ProtocolVersions.isLegacy(requested) ? requested : ProtocolVersions.LEGACY.getFirst();
		JsonObject result = new JsonObject();
		result.addProperty("protocolVersion", negotiated);
		result.add("capabilities", capabilities());
		result.add("serverInfo", serverInfoJson());
		result.addProperty("instructions", serverInfo.instructions());
		return result;
	}

	private JsonObject discover() {
		JsonObject result = new JsonObject();
		JsonArray versions = new JsonArray();
		ProtocolVersions.all().forEach(versions::add);
		result.add("supportedVersions", versions);
		result.add("capabilities", capabilities());
		result.addProperty("instructions", serverInfo.instructions());
		return result;
	}

	private static JsonObject capabilities() {
		JsonObject capabilities = new JsonObject();
		JsonObject tools = new JsonObject();
		tools.addProperty("listChanged", false);
		capabilities.add("tools", tools);
		JsonObject resources = new JsonObject();
		resources.addProperty("listChanged", false);
		capabilities.add("resources", resources);
		JsonObject prompts = new JsonObject();
		prompts.addProperty("listChanged", false);
		capabilities.add("prompts", prompts);
		return capabilities;
	}

	private JsonObject serverInfoJson() {
		JsonObject info = new JsonObject();
		info.addProperty("name", serverInfo.name());
		info.addProperty("title", serverInfo.title());
		info.addProperty("version", serverInfo.version());
		return info;
	}

	private JsonObject toolsList() {
		JsonArray tools = new JsonArray();
		for (Tool tool : registry.tools()) {
			tools.add(tool.toJson());
		}
		JsonObject result = new JsonObject();
		result.add("tools", tools);
		return result;
	}

	private JsonObject toolsCall(JsonObject params) throws JsonRpcException {
		String name = stringOrNull(params.get("name"));
		if (name == null) {
			throw new JsonRpcException(JsonRpc.INVALID_PARAMS, "Invalid params: \"name\" (string) is required");
		}
		Tool tool = registry.tool(name).orElse(null);
		if (tool == null) {
			throw new JsonRpcException(JsonRpc.INVALID_PARAMS, "Unknown tool: " + name + ". Available tools: "
					+ registry.tools().stream().map(Tool::name).toList());
		}
		JsonElement argumentsElement = params.get("arguments");
		JsonObject arguments;
		if (argumentsElement == null || argumentsElement.isJsonNull()) {
			arguments = new JsonObject();
		} else if (argumentsElement.isJsonObject()) {
			arguments = argumentsElement.getAsJsonObject();
		} else {
			throw new JsonRpcException(JsonRpc.INVALID_PARAMS, "Invalid params: \"arguments\" must be an object");
		}

		arguments = SchemaValidator.stripNulls(tool.inputSchema(), arguments);
		ToolResult result;
		List<String> problems = SchemaValidator.validate(tool.inputSchema(), arguments);
		if (!problems.isEmpty()) {
			result = ToolResult.error("Invalid arguments for " + name + ":\n- " + String.join("\n- ", problems));
		} else {
			try {
				result = tool.handler().call(arguments);
			} catch (ToolException | InvalidInputException e) {
				result = ToolResult.error(e.getMessage());
			} catch (RuntimeException e) {
				logger.warn("Tool {} failed", name, e);
				result = ToolResult.error("Internal error in " + name + ": " + Job.errorText(e));
			}
		}
		return result.toJson(structuredContent);
	}

	private JsonObject resourcesList() {
		JsonArray resources = new JsonArray();
		for (Resource resource : registry.resources()) {
			resources.add(resource.toJson());
		}
		JsonObject result = new JsonObject();
		result.add("resources", resources);
		return result;
	}

	private JsonObject resourcesRead(Era era, JsonObject params) throws JsonRpcException {
		String uri = stringOrNull(params.get("uri"));
		if (uri == null) {
			throw new JsonRpcException(JsonRpc.INVALID_PARAMS, "Invalid params: \"uri\" (string) is required");
		}
		Resource resource = registry.resource(uri).orElse(null);
		if (resource == null) {
			// -32002 was the resource-not-found code before 2026-07-28.
			int code = era == Era.MODERN ? JsonRpc.INVALID_PARAMS : -32002;
			JsonObject data = new JsonObject();
			data.addProperty("uri", uri);
			throw new JsonRpcException(code, "Resource not found: " + uri, null, data, 200);
		}
		String text;
		try {
			text = resource.reader().get();
		} catch (RuntimeException e) {
			logger.warn("Reading resource {} failed", uri, e);
			throw new JsonRpcException(JsonRpc.INTERNAL_ERROR, "Internal error while reading " + uri + ": "
					+ Job.errorText(e), null, null, 200);
		}
		JsonObject content = new JsonObject();
		content.addProperty("uri", uri);
		content.addProperty("mimeType", resource.mimeType());
		content.addProperty("text", text);
		JsonArray contents = new JsonArray();
		contents.add(content);
		JsonObject result = new JsonObject();
		result.add("contents", contents);
		return result;
	}

	private JsonObject promptsList() {
		JsonArray prompts = new JsonArray();
		for (Prompt prompt : registry.prompts()) {
			prompts.add(prompt.toJson());
		}
		JsonObject result = new JsonObject();
		result.add("prompts", prompts);
		return result;
	}

	private JsonObject promptsGet(JsonObject params) throws JsonRpcException {
		String name = stringOrNull(params.get("name"));
		if (name == null) {
			throw new JsonRpcException(JsonRpc.INVALID_PARAMS, "Invalid params: \"name\" (string) is required");
		}
		Prompt prompt = registry.prompt(name).orElseThrow(() -> new JsonRpcException(JsonRpc.INVALID_PARAMS,
				"Unknown prompt: " + name + ". Available prompts: " + registry.prompts().stream().map(Prompt::name).toList()));
		Map<String, String> arguments = new LinkedHashMap<>();
		JsonObject args = objectOrNull(params.get("arguments"));
		if (args != null) {
			for (Map.Entry<String, JsonElement> entry : args.entrySet()) {
				String value = stringOrNull(entry.getValue());
				if (value == null) {
					throw new JsonRpcException(JsonRpc.INVALID_PARAMS, "Invalid params: prompt argument '" + entry.getKey() + "' must be a string");
				}
				arguments.put(entry.getKey(), value);
			}
		}
		for (Prompt.Argument argument : prompt.arguments()) {
			if (argument.required() && !arguments.containsKey(argument.name())) {
				throw new JsonRpcException(JsonRpc.INVALID_PARAMS, "Invalid params: prompt argument '" + argument.name() + "' is required");
			}
		}
		JsonObject content = new JsonObject();
		content.addProperty("type", "text");
		content.addProperty("text", prompt.render().apply(arguments));
		JsonObject messageJson = new JsonObject();
		messageJson.addProperty("role", "user");
		messageJson.add("content", content);
		JsonArray messages = new JsonArray();
		messages.add(messageJson);
		JsonObject result = new JsonObject();
		result.addProperty("description", prompt.description());
		result.add("messages", messages);
		return result;
	}

	private void decorateModern(String method, JsonObject result) {
		result.addProperty("resultType", "complete");
		JsonObject meta = objectOrNull(result.get("_meta"));
		if (meta == null) {
			meta = new JsonObject();
			result.add("_meta", meta);
		}
		meta.add(META_SERVER_INFO, serverInfoJson());
		if (CACHEABLE_METHODS.contains(method)) {
			result.addProperty("ttlMs", "resources/read".equals(method) ? 0 : LIST_TTL_MS);
			result.addProperty("cacheScope", "private");
		}
	}

	private static JsonRpcException unsupportedVersion(String requested, List<String> supported, JsonElement id) {
		JsonObject data = new JsonObject();
		JsonArray list = new JsonArray();
		supported.forEach(list::add);
		data.add("supported", list);
		data.addProperty("requested", requested);
		return new JsonRpcException(JsonRpc.UNSUPPORTED_PROTOCOL_VERSION, "Unsupported protocol version", id, data, 400);
	}

	private static JsonRpcException headerMismatch(String detail, JsonRpc.Message message) {
		return new JsonRpcException(JsonRpc.HEADER_MISMATCH, "Header mismatch: " + detail, message.id(), null, 400);
	}

	private static Response errorResponse(JsonRpcException e) {
		return new Response(e.httpStatus(), JsonRpc.error(e.id(), e.code(), e.getMessage(), e.data()));
	}

	private static JsonObject objectOrNull(JsonElement element) {
		return element != null && element.isJsonObject() ? element.getAsJsonObject() : null;
	}

	private static String stringOrNull(JsonElement element) {
		if (element instanceof JsonPrimitive primitive && primitive.isString()) {
			return primitive.getAsString();
		}
		return null;
	}
}
