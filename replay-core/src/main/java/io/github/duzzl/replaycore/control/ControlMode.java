package io.github.duzzl.replaycore.control;

import com.google.gson.annotations.SerializedName;

import java.util.Locale;
import java.util.Optional;

/**
 * How much user approval a render needs. Enforced by the mod, not by the model.
 */
public enum ControlMode {
	/** Plan and render without approval. */
	@SerializedName("autonomous")
	AUTONOMOUS("autonomous"),
	/** Render is refused until the brief is approved. */
	@SerializedName("confirm_brief")
	CONFIRM_BRIEF("confirm_brief"),
	/** Render is refused until every shot is approved. */
	@SerializedName("confirm_shots")
	CONFIRM_SHOTS("confirm_shots");

	private final String id;

	ControlMode(String id) {
		this.id = id;
	}

	public String id() {
		return id;
	}

	public static Optional<ControlMode> fromId(String id) {
		if (id == null) {
			return Optional.empty();
		}
		String normalized = id.trim().toLowerCase(Locale.ROOT);
		for (ControlMode mode : values()) {
			if (mode.id.equals(normalized)) {
				return Optional.of(mode);
			}
		}
		return Optional.empty();
	}
}
