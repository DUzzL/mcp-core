package io.github.duzzl.replaycore.brief;

import com.google.gson.JsonObject;

import java.util.List;
import java.util.Set;

/**
 * The output settings of a brief that depend on what the mod renders with (size, codec, brightness and so on). Every
 * preset accepts them; left out, the replay mod's own settings apply. {@link FieldChecks} has the checks for the usual
 * value types.
 */
public interface OutputFields {
	/** Names of the fields, without {@code fov}, {@code hide} and {@code render_preset}, which every mod has. */
	List<String> names();

	/** Valid entries of {@code hide}. */
	Set<String> hideValues();

	/**
	 * Checks these fields and {@code render_preset} in a brief that is already merged over its preset's defaults and adds
	 * one message per problem. null means "keep the replay mod's setting" and is always valid.
	 */
	void check(JsonObject brief, List<String> errors);
}
