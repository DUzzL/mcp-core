package io.github.duzzl.replaycore.shots;

import com.google.gson.FieldNamingPolicy;
import com.google.gson.Gson;
import com.google.gson.GsonBuilder;
import com.google.gson.JsonObject;
import com.google.gson.JsonParseException;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;

/**
 * A shot list in video order. The project plan holds the shots of every working copy of a project (each shot names
 * its replay) and is stored as {@code <project>/plans/plan.json}; {@link #forReplay} gives the shots of one working
 * copy, as briefs plan and render them clip by clip. Shot IDs come from one counter per project.
 * Before M11 each working copy had its own file {@code plans/<replay_id>.json} with its own counter; {@link #migrate}
 * merges those (shot IDs that two replays share stay as they are, new IDs are unique).
 */
public final class Plan {
	private static final Gson GSON = new GsonBuilder()
			.setFieldNamingPolicy(FieldNamingPolicy.LOWER_CASE_WITH_UNDERSCORES)
			.setPrettyPrinting()
			.disableHtmlEscaping()
			.create();

	/** Next numeric shot ID; never decreases, so removed IDs are not reused. */
	public int nextId = 1;
	public List<Shot> shots = new ArrayList<>();

	public Optional<Shot> shot(String id) {
		return shots.stream().filter(s -> s.id.equals(id)).findFirst();
	}

	/** Replays with shots, in the order of their first shot. */
	public List<String> replays() {
		List<String> ids = new ArrayList<>();
		for (Shot shot : shots) {
			if (shot.replayId != null && !ids.contains(shot.replayId)) {
				ids.add(shot.replayId);
			}
		}
		return ids;
	}

	/** The shots of one working copy in plan order (the same shot objects) and the project's ID counter. */
	public Plan forReplay(String replayId) {
		Plan view = new Plan();
		view.nextId = nextId;
		for (Shot shot : shots) {
			if (replayId.equals(shot.replayId)) {
				view.shots.add(shot);
			}
		}
		return view;
	}

	/**
	 * Puts the shots of {@code view} in place of the replay's current shots: they take the places of the old ones in
	 * order; extra shots follow the last of them (or the end of the plan if the replay had none), and places left
	 * over are dropped. Shots of other replays keep their order.
	 */
	public void replaceReplay(String replayId, Plan view) {
		List<Shot> incoming = new ArrayList<>(view.shots);
		incoming.forEach(s -> s.replayId = replayId);
		List<Shot> merged = new ArrayList<>();
		int lastSlot = -1;
		for (Shot shot : shots) {
			if (replayId.equals(shot.replayId)) {
				if (!incoming.isEmpty()) {
					merged.add(incoming.removeFirst());
				}
				lastSlot = merged.size();
			} else {
				merged.add(shot);
			}
		}
		merged.addAll(lastSlot < 0 ? merged.size() : lastSlot, incoming);
		shots = merged;
		nextId = Math.max(nextId, view.nextId);
	}

	/**
	 * Replaces all shots of the given replays with {@code replacement}, placed where the first removed shot was (or
	 * at the end).
	 */
	public void replaceReplays(java.util.Collection<String> replayIds, List<Shot> replacement) {
		int at = -1;
		List<Shot> kept = new ArrayList<>();
		for (Shot shot : shots) {
			if (replayIds.contains(shot.replayId)) {
				at = at < 0 ? kept.size() : at;
			} else {
				kept.add(shot);
			}
		}
		kept.addAll(at < 0 ? kept.size() : at, replacement);
		shots = kept;
	}

	/**
	 * The project plan made from the per-replay plan files of before M11: their shots one replay after another (in the
	 * order of the map), the ID counter above every counter so far. A shot whose ID an earlier replay already uses gets
	 * a new ID (and so needs a new approval in confirm_shots); a replay's first shot becomes a cut (it rendered as one).
	 *
	 * @return the plan and, per replay, old ID to new ID of the renumbered shots
	 */
	public static Migrated migrate(java.util.Map<String, Plan> perReplay) {
		Plan plan = new Plan();
		perReplay.values().forEach(old -> plan.nextId = Math.max(plan.nextId, old.nextId));
		java.util.Set<String> used = new java.util.HashSet<>();
		java.util.Map<String, java.util.Map<String, String>> renamed = new java.util.LinkedHashMap<>();
		perReplay.forEach((replayId, old) -> {
			if (!old.shots.isEmpty() && !plan.shots.isEmpty() && "smooth".equals(old.shots.getFirst().transition)) {
				// The first shot of a plan rendered as a cut; behind another replay's shot "smooth" would not compile.
				old.shots.getFirst().transition = "cut";
			}
			for (Shot shot : old.shots) {
				shot.replayId = replayId;
				if (!used.add(shot.id)) {
					String fresh = plan.newId();
					renamed.computeIfAbsent(replayId, k -> new java.util.LinkedHashMap<>()).put(shot.id, fresh);
					shot.id = fresh;
					used.add(fresh);
				}
				plan.shots.add(shot);
			}
		});
		return new Migrated(plan, renamed);
	}

	public record Migrated(Plan plan, java.util.Map<String, java.util.Map<String, String>> renamed) {
	}

	public String newId() {
		return "sh" + nextId++;
	}

	/** The parts of a shot that decide what renders: everything but its revision, warnings and collision problems. */
	public static JsonObject content(Shot shot) {
		JsonObject json = GSON.toJsonTree(shot).getAsJsonObject();
		json.remove("revision");
		// The approval key names the replay already; leaving it out keeps approvals given before M11 valid.
		json.remove("replay_id");
		json.remove("warnings");
		json.remove("problems");
		return json;
	}

	/**
	 * What an approval of {@code shots.get(index)} covers: its {@link #content} and, if smooth transitions link it to
	 * neighbours, the content of every shot in that chain. Inside a chain the shots render as one camera move: a smooth
	 * shot continues from the previous shot's replay end, its first camera key replaces the previous shot's last one, and
	 * the spline through the joins bends with the keys on both sides. A cut ends a chain (its 1 ms linear segment keeps
	 * the splines apart, see {@link PlanCompiler}). So removing, inserting or changing a shot of a chain changes how every
	 * shot in it renders. Equal to {@link #content} for a shot without smooth neighbours, so such approvals keep their hash.
	 */
	public static JsonObject approvalContent(List<Shot> shots, int index) {
		int first = index;
		while (first > 0 && "smooth".equals(shots.get(first).transition)) {
			first--;
		}
		int last = index;
		while (last + 1 < shots.size() && "smooth".equals(shots.get(last + 1).transition)) {
			last++;
		}
		JsonObject content = content(shots.get(index));
		if (first == last) {
			return content;
		}
		com.google.gson.JsonArray chain = new com.google.gson.JsonArray();
		for (int i = first; i <= last; i++) {
			chain.add(i == index ? content : content(shots.get(i)));
		}
		JsonObject wrapped = new JsonObject();
		wrapped.add("chain", chain);
		wrapped.addProperty("position", index - first);
		return wrapped;
	}

	/** The plan as it is stored, to notice changes by other tool calls. */
	public String snapshot() {
		return GSON.toJson(this);
	}

	public static Plan load(Path file) throws IOException {
		if (!Files.isRegularFile(file)) {
			return new Plan();
		}
		try {
			Plan plan = GSON.fromJson(Files.readString(file, StandardCharsets.UTF_8), Plan.class);
			if (plan == null) {
				return new Plan();
			}
			if (plan.shots == null) {
				plan.shots = new ArrayList<>();
			}
			return plan;
		} catch (JsonParseException e) {
			throw new IOException("The plan file " + file.getFileName() + " is corrupt (" + e.getMessage() + "). Ask the user to fix or delete it "
					+ "in the project folder (plans/).", e);
		}
	}

	public void save(Path file) throws IOException {
		Files.createDirectories(file.getParent());
		Path temp = file.resolveSibling(file.getFileName() + ".tmp");
		Files.writeString(temp, GSON.toJson(this) + "\n", StandardCharsets.UTF_8);
		Files.move(temp, file, StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE);
	}
}
