package io.github.duzzl.mcpcore.tools;

import com.google.gson.JsonObject;
import com.google.gson.JsonArray;
import com.google.gson.JsonParser;
import org.junit.jupiter.api.Test;

import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class SchemaValidatorTest {
	private static final JsonObject SCHEMA = Schema.object()
			.property("job_id", Schema.string().pattern("^job-[0-9]+$"))
			.property("seconds", Schema.number().minimum(0).maximum(60))
			.property("count", Schema.integer().minimum(1))
			.property("mode", Schema.string().enumValues("fast", "slow"))
			.property("tags", Schema.array(Schema.string().maxLength(3)).maxItems(2))
			.property("nested", Schema.object().property("x", Schema.number()).required("x"))
			.required("job_id")
			.build();

	private static List<String> validate(String json) {
		return SchemaValidator.validate(SCHEMA, JsonParser.parseString(json));
	}

	@Test
	void acceptsValidArguments() {
		assertTrue(validate("{\"job_id\":\"job-1\",\"seconds\":1.5,\"count\":2,\"mode\":\"fast\",\"tags\":[\"a\"],\"nested\":{\"x\":1}}").isEmpty());
		assertTrue(validate("{\"job_id\":\"job-1\",\"count\":3.0}").isEmpty(), "3.0 is an integer in JSON Schema");
	}

	@Test
	void reportsEachProblemWithPath() {
		List<String> errors = validate("""
				{"seconds": 61, "count": 1.5, "mode": "medium", "tags": ["abcd", "b", "c"], "nested": {}, "extra": true}
				""");
		assertTrue(errors.contains("arguments.job_id: is required"), errors::toString);
		assertTrue(errors.contains("arguments.seconds: must be <= 60"), errors::toString);
		assertTrue(errors.contains("arguments.count: expected integer, got number 1.5"), errors::toString);
		assertTrue(errors.stream().anyMatch(e -> e.startsWith("arguments.mode: must be one of")), errors::toString);
		assertTrue(errors.contains("arguments.tags: must contain at most 2 items"), errors::toString);
		assertTrue(errors.contains("arguments.tags[0]: must be at most 3 characters"), errors::toString);
		assertTrue(errors.contains("arguments.nested.x: is required"), errors::toString);
		assertTrue(errors.stream().anyMatch(e -> e.startsWith("arguments.extra: unknown field, valid fields:")), errors::toString);
	}

	@Test
	void typeMismatchAndPattern() {
		assertEquals(List.of("arguments.job_id: expected string, got number 5"), validate("{\"job_id\":5}"));
		assertEquals(List.of("arguments.job_id: must match pattern ^job-[0-9]+$"), validate("{\"job_id\":\"../etc\"}"));
		assertEquals(1, validate("{\"job_id\":\"job-1\n\"}").size(), "the whole value must match ($ alone allows a final newline)");
	}

	@Test
	void numbersThatOverflowToInfinityAreRefused() {
		JsonObject schema = Schema.object().property("x", Schema.number()).build();
		JsonObject arguments = com.google.gson.JsonParser.parseString("{\"x\":1e400}").getAsJsonObject();
		assertEquals(1, SchemaValidator.validate(schema, arguments).size());
	}

	@Test
	void numbersOutsideTheBoundsAreRefused() {
		JsonObject schema = Schema.object().property("x", Schema.number().minimum(-30_000_000).maximum(30_000_000)).build();
		assertTrue(SchemaValidator.validate(schema, JsonParser.parseString("{\"x\":29999999.5}")).isEmpty());
		assertEquals(1, SchemaValidator.validate(schema, JsonParser.parseString("{\"x\":1e12}")).size());
		assertEquals(1, SchemaValidator.validate(schema, JsonParser.parseString("{\"x\":-1e200}")).size());
		assertEquals(1, SchemaValidator.validate(schema, JsonParser.parseString("{\"x\":1e400}")).size(), "parses to infinity");
	}

	@Test
	void stripNullsTreatsOptionalNullsAsAbsentAndPreservesExplicitNullable() {
		JsonObject nullableProp = new JsonObject();
		JsonArray types = new JsonArray();
		types.add("string");
		types.add("null");
		nullableProp.add("type", types);

		JsonObject schema = Schema.object()
				.property("required_str", Schema.string())
				.property("opt_int", Schema.integer())
				.property("nested", Schema.object().property("a", Schema.string()).property("b", Schema.number()))
				.property("items", Schema.array(Schema.object().property("fov", Schema.integer())))
				.required("required_str")
				.build();
		schema.getAsJsonObject("properties").add("nullable", nullableProp);

		JsonObject input = JsonParser.parseString("""
				{"required_str":"ok","opt_int":null,"nullable":null,"nested":{"a":"x","b":null},"items":[{"fov":null},{"fov":70}]}
				""").getAsJsonObject();
		JsonObject stripped = SchemaValidator.stripNulls(schema, input);
		assertFalse(stripped.has("opt_int"));
		assertTrue(stripped.has("nullable") && stripped.get("nullable").isJsonNull());
		assertFalse(stripped.getAsJsonObject("nested").has("b"));
		assertFalse(stripped.getAsJsonArray("items").get(0).getAsJsonObject().has("fov"));
		assertEquals(70, stripped.getAsJsonArray("items").get(1).getAsJsonObject().get("fov").getAsInt());
		assertTrue(SchemaValidator.validate(schema, stripped).isEmpty());

		// Required field sent as null is stripped and rejected as missing.
		JsonObject missingRequired = SchemaValidator.stripNulls(schema, JsonParser.parseString("{\"required_str\":null}").getAsJsonObject());
		assertEquals(List.of("arguments.required_str: is required"), SchemaValidator.validate(schema, missingRequired));

		// Unknown null field on a closed object is still reported as unknown.
		JsonObject unknownNull = SchemaValidator.stripNulls(schema, JsonParser.parseString("{\"required_str\":\"ok\",\"bogus\":null}").getAsJsonObject());
		assertTrue(SchemaValidator.validate(schema, unknownNull).stream().anyMatch(e -> e.contains("arguments.bogus: unknown field")));
	}

	@Test
	void stripNullsKeepsNullsInOpenObjectsWithoutPropertySchema() {
		JsonObject openSchema = Schema.object()
				.property("declared", Schema.integer())
				.property("payload", Schema.object().allowAdditional())
				.allowAdditional()
				.build();

		JsonObject input = JsonParser.parseString("""
				{"declared":null,"extra_null":null,"payload":{"fixed_daytime":null,"nested":{"clear_me":null},"bogus":null}}
				""").getAsJsonObject();
		JsonObject stripped = SchemaValidator.stripNulls(openSchema, input);

		assertFalse(stripped.has("declared"), "declared non-nullable property should still be stripped");
		assertTrue(stripped.has("extra_null") && stripped.get("extra_null").isJsonNull(),
				"additional null property without property schema must be kept");
		JsonObject payload = stripped.getAsJsonObject("payload");
		assertTrue(payload.has("fixed_daytime") && payload.get("fixed_daytime").isJsonNull());
		assertTrue(payload.getAsJsonObject("nested").has("clear_me")
				&& payload.getAsJsonObject("nested").get("clear_me").isJsonNull());
		assertTrue(payload.has("bogus") && payload.get("bogus").isJsonNull());
		assertTrue(SchemaValidator.validate(openSchema, stripped).isEmpty());
	}
}
