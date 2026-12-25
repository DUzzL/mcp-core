package io.github.duzzl.replaycore.brief;

import com.google.gson.Gson;
import com.google.gson.GsonBuilder;
import com.google.gson.JsonObject;
import com.google.gson.JsonParseException;
import com.google.gson.JsonParser;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;

/**
 * The brief of a project as given by the model ({@code <project>/brief.json}), with a revision that grows on
 * every change so approvals of older revisions no longer count.
 */
public final class BriefStore {
	private static final Gson GSON = new GsonBuilder().setPrettyPrinting().disableHtmlEscaping().serializeNulls().create();

	public record Stored(int revision, JsonObject brief) {
	}

	private BriefStore() {
	}

	public static Stored load(Path file) throws IOException {
		if (!Files.isRegularFile(file)) {
			return null;
		}
		try {
			JsonObject root = JsonParser.parseString(Files.readString(file, StandardCharsets.UTF_8)).getAsJsonObject();
			return new Stored(root.get("revision").getAsInt(), root.getAsJsonObject("brief"));
		} catch (JsonParseException | IllegalStateException | NullPointerException e) {
			throw new IOException("brief.json of this project is corrupt (" + e.getMessage() + "). Ask the user to fix or delete it "
					+ "in the project folder; approvals of the old brief no longer count after deleting.", e);
		}
	}

	public static Stored save(Path file, JsonObject brief) throws IOException {
		return save(file, brief, 1);
	}

	/**
	 * @param firstRevision revision of a brief saved when none exists yet (above any revision approved before, so a
	 *                      deleted brief.json never brings back an old revision number)
	 */
	public static Stored save(Path file, JsonObject brief, int firstRevision) throws IOException {
		Stored previous = load(file);
		int revision = previous == null ? Math.max(1, firstRevision) : previous.revision() + (previous.brief().equals(brief) ? 0 : 1);
		JsonObject root = new JsonObject();
		root.addProperty("revision", revision);
		root.add("brief", brief);
		Files.createDirectories(file.getParent());
		Path temp = file.resolveSibling(file.getFileName() + ".tmp");
		Files.writeString(temp, GSON.toJson(root) + "\n", StandardCharsets.UTF_8);
		Files.move(temp, file, StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE);
		return new Stored(revision, brief);
	}
}
