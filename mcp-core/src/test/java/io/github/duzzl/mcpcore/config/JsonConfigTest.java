package io.github.duzzl.mcpcore.config;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.slf4j.LoggerFactory;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class JsonConfigTest {
	public static final class Config {
		public int configVersion = 2;
		public Server server = new Server();
		public JobsConfig jobs = new JobsConfig();
		public Map<String, Double> weights = Map.of("kill", 1.0);

		public static final class Server extends ServerConfig {
			public Server() {
				super(25590, 1 << 20);
			}
		}
	}

	private static final class Rules implements JsonConfig.Rules<Config> {
		@Override
		public String migrate(Config config) {
			if (config.configVersion != 1) {
				return null;
			}
			config.configVersion = 2;
			return "migrated";
		}

		@Override
		public void validate(Config config, Config defaults, List<String> warnings) {
			if (config.server == null) {
				config.server = defaults.server;
			}
			if (config.jobs == null) {
				config.jobs = defaults.jobs;
			}
			config.server.validate(defaults.server, warnings);
			config.jobs.validate(defaults.jobs, warnings);
		}
	}

	@TempDir
	Path dir;

	@Test
	void aByteOrderMarkFromWindowsEditorsIsIgnored() throws Exception {
		Path file = dir.resolve("bom.json");
		Files.writeString(file, "\uFEFF{\"configVersion\": 2, \"server\": {\"port\": 25999}}");
		JsonConfig.Result<Config> result = config(file).load();
		assertEquals(List.of(), result.warnings());
		assertEquals(25999, result.config().server.port);
	}

	private JsonConfig<Config> config(Path file) {
		return new JsonConfig<>(file, Config.class, Config::new, Set.of("weights"), new Rules(), LoggerFactory.getLogger("test"));
	}

	private JsonConfig.Result<Config> load(String text) throws Exception {
		Path file = dir.resolve("mod.json");
		Files.writeString(file, text);
		JsonConfig.Result<Config> result = config(file).load();
		assertEquals(text, Files.readString(file), "an existing file is never rewritten");
		return result;
	}

	@Test
	void createsTheFileAndReadsItBackWithoutWarnings() throws Exception {
		Path file = dir.resolve("config").resolve("mod.json");
		JsonConfig.Result<Config> created = config(file).load();
		assertTrue(created.created());
		assertTrue(created.warnings().isEmpty());
		JsonConfig.Result<Config> again = config(file).load();
		assertFalse(again.created());
		assertTrue(again.warnings().isEmpty(), again.warnings()::toString);
		assertEquals(25590, again.config().server.port);
		assertTrue(Files.readString(file).contains("\"allowedOrigins\": []"));
	}

	@Test
	void missingFieldsKeepTheModsOwnDefaults() throws Exception {
		Config config = load("{\"server\":{\"toolProfile\":\"full\"}}").config();
		assertEquals(25590, config.server.port, "defaults from the subclass constructor, not 0");
		assertEquals(1 << 20, config.server.maxRequestBytes);
		assertTrue(config.server.fullProfile());
	}

	@Test
	void invalidValuesFallBackWithOneWarningEach() throws Exception {
		JsonConfig.Result<Config> result = load("""
				{"server":{"port":80,"maxRequestBytes":2000000000,"toolProfile":"all",
				 "allowedOrigins":["HTTP://LocalHost:6274/","*",null]},
				 "jobs":{"maxActiveJobs":0,"keepFinishedJobs":5000}}""");
		assertEquals(25590, result.config().server.port);
		assertEquals(1 << 20, result.config().server.maxRequestBytes);
		assertEquals("standard", result.config().server.toolProfile);
		assertEquals(List.of("http://localhost:6274"), result.config().server.allowedOrigins);
		assertEquals(8, result.config().jobs.maxActiveJobs);
		assertEquals(50, result.config().jobs.keepFinishedJobs);
		assertEquals(7, result.warnings().size(), result.warnings()::toString);
	}

	@Test
	void nullSectionsUnknownKeysAndMaps() throws Exception {
		JsonConfig.Result<Config> result = load("{\"server\":null,\"jobs\":{\"max\":1},\"weights\":{\"anything\":2.0},\"extra\":1}");
		assertEquals(25590, result.config().server.port);
		assertEquals(2, result.warnings().size(), result.warnings()::toString);
		assertTrue(result.warnings().get(0).contains("'jobs.max'"));
		assertTrue(result.warnings().get(1).contains("'extra'"));
	}

	@Test
	void brokenFilesGiveDefaultsAndOldOnesAreMigrated() throws Exception {
		for (String text : List.of("{", "[]", "null", "")) {
			JsonConfig.Result<Config> result = load(text);
			assertEquals(25590, result.config().server.port, text);
			assertEquals(1, result.warnings().size(), text);
		}
		assertEquals(2, load("{\"configVersion\":1}").config().configVersion);
	}

	@Test
	void portOverrideOnlyTakesValidPorts() {
		var logger = LoggerFactory.getLogger("test");
		assertEquals(25611, ServerConfig.portOverride("X_PORT", " 25611 ", 25590, logger));
		for (String value : new String[]{null, "", "abc", "0", "70000"}) {
			assertEquals(25590, ServerConfig.portOverride("X_PORT", value, 25590, logger), String.valueOf(value));
		}
	}
}
