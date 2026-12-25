package io.github.duzzl.replaycore.brief;

import com.google.gson.JsonObject;

import java.util.List;
import java.util.Set;

/** The output settings of an imaginary mod. */
public final class TestOutput implements OutputFields {
	public static final OutputFields FIELDS = new TestOutput();

	@Override
	public List<String> names() {
		return List.of("width", "height", "fps", "bitrate_kbps", "shine", "codec", "loud");
	}

	@Override
	public Set<String> hideValues() {
		return Set.of("hud", "chat", "nametags", "players", "sparks");
	}

	@Override
	public void check(JsonObject brief, List<String> errors) {
		String preset = FieldChecks.optionalString(brief, "render_preset", errors);
		if (preset != null && !"default".equals(preset)) {
			errors.add("Unknown render_preset '" + preset + "'. Valid values: default");
		}
		for (String key : List.of("width", "height", "fps")) {
			FieldChecks.optionalRange(brief, key, 1, 8000, true, errors);
		}
		FieldChecks.optionalInteger(brief, "bitrate_kbps", 100, 500_000, errors);
		FieldChecks.optionalRange(brief, "shine", 0, 1, false, errors);
		FieldChecks.optionalString(brief, "codec", errors);
		FieldChecks.optionalBoolean(brief, "loud", errors);
	}
}
