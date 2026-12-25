package io.github.duzzl.mcpcore.config;

import com.google.gson.Gson;
import com.google.gson.GsonBuilder;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParseException;
import com.google.gson.JsonParser;
import org.slf4j.Logger;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.function.Supplier;

/**
 * Loads, validates and creates a mod's config file. Invalid values are replaced by defaults and reported as warnings;
 * an existing file is never overwritten, so user edits are preserved.
 *
 * @param <T> config class: public fields whose initialisers are the defaults
 */
public final class JsonConfig<T> {
	private static final Gson GSON = new GsonBuilder().setPrettyPrinting().disableHtmlEscaping().create();

	/** Mod-specific checks. */
	public interface Rules<T> {
		/**
		 * Brings an older config to the current version in memory.
		 *
		 * @return a note about what changed for the log, or null
		 */
		default String migrate(T config) {
			return null;
		}

		/** Replaces invalid values (also null sections) with the ones from {@code defaults}, one warning each. */
		void validate(T config, T defaults, List<String> warnings);
	}

	public record Result<T>(T config, List<String> warnings, boolean created) {
	}

	private final Path file;
	private final Class<T> type;
	private final Supplier<T> defaults;
	private final Set<String> mapKeys;
	private final Rules<T> rules;
	private final Logger logger;

	/** @param mapKeys keys whose values are free-form maps; their entries are not checked against the defaults */
	public JsonConfig(Path file, Class<T> type, Supplier<T> defaults, Set<String> mapKeys, Rules<T> rules, Logger logger) {
		this.file = file;
		this.type = type;
		this.defaults = defaults;
		this.mapKeys = Set.copyOf(mapKeys);
		this.rules = rules;
		this.logger = logger;
	}

	/** Loads the config, creating the file with defaults if it does not exist. Logs all warnings. */
	public T loadOrCreate() {
		Result<T> result = load();
		if (result.created()) {
			logger.info("Created default config at {}", file);
		}
		for (String warning : result.warnings()) {
			logger.warn("Config {}: {}", file.getFileName(), warning);
		}
		return result.config();
	}

	public Result<T> load() {
		List<String> warnings = new ArrayList<>();
		if (!Files.exists(file)) {
			T config = defaults.get();
			try {
				write(config);
			} catch (IOException e) {
				warnings.add("could not write default config: " + e.getMessage());
				return new Result<>(config, warnings, false);
			}
			return new Result<>(config, warnings, true);
		}

		T config;
		try {
			JsonElement tree = JsonParser.parseString(Files.readString(file, StandardCharsets.UTF_8));
			if (!tree.isJsonObject()) {
				throw new JsonParseException("top level must be a JSON object");
			}
			collectUnknownKeys("", tree.getAsJsonObject(), GSON.toJsonTree(defaults.get()).getAsJsonObject(), warnings);
			config = GSON.fromJson(tree, type);
			String migrated = rules.migrate(config);
			if (migrated != null) {
				logger.info("Config {}: {}", file.getFileName(), migrated);
			}
		} catch (IOException | RuntimeException e) {
			warnings.add("could not be read, using defaults (" + e.getMessage() + ")");
			return new Result<>(defaults.get(), warnings, false);
		}
		rules.validate(config, defaults.get(), warnings);
		return new Result<>(config, warnings, false);
	}

	public void write(T config) throws IOException {
		Path parent = file.toAbsolutePath().getParent();
		if (parent != null) {
			Files.createDirectories(parent);
		}
		Files.writeString(file, GSON.toJson(config) + "\n", StandardCharsets.UTF_8);
	}

	private void collectUnknownKeys(String prefix, JsonObject actual, JsonObject known, List<String> warnings) {
		for (Map.Entry<String, JsonElement> entry : actual.entrySet()) {
			String key = entry.getKey();
			String path = prefix.isEmpty() ? key : prefix + "." + key;
			JsonElement knownValue = known.get(key);
			if (knownValue == null) {
				warnings.add("unknown field '" + path + "' ignored, valid fields: " + known.keySet());
			} else if (knownValue.isJsonObject() && entry.getValue().isJsonObject() && !mapKeys.contains(key)) {
				collectUnknownKeys(path, entry.getValue().getAsJsonObject(), knownValue.getAsJsonObject(), warnings);
			}
		}
	}
}
