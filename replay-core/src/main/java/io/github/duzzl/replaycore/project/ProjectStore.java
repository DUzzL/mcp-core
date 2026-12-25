package io.github.duzzl.replaycore.project;

import com.google.gson.FieldNamingPolicy;
import com.google.gson.Gson;
import com.google.gson.GsonBuilder;
import com.google.gson.JsonParseException;
import org.slf4j.Logger;

import java.io.IOException;
import java.nio.channels.FileChannel;
import java.nio.channels.FileLock;
import java.nio.channels.OverlappingFileLockException;
import java.nio.charset.StandardCharsets;
import java.nio.file.DirectoryStream;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.nio.file.StandardOpenOption;
import java.time.Clock;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.UUID;
import java.util.regex.Pattern;

/**
 * Projects on disk. Layout per project:
 * <pre>
 * &lt;root&gt;/&lt;name&gt;/project.json
 * &lt;root&gt;/&lt;name&gt;/replays/r1.zip    working copies (the only replay files the mod opens); the extension
 *                                  and what happens to a new copy depend on the {@link ReplayFormat}
 * &lt;root&gt;/&lt;name&gt;/output/           rendered videos and frames
 * &lt;root&gt;/&lt;name&gt;/tmp/              scratch space for edits
 * </pre>
 * Originals are only read (copied); every write goes below the project folder.
 */
public final class ProjectStore {
	public static final String PROJECT_FILE = "project.json";
	private static final String LOCK_FILE = ".lock";
	private static final Pattern WORKING_COPY_ID = Pattern.compile("^r[0-9]{1,6}$");
	private static final Gson GSON = new GsonBuilder()
			.setFieldNamingPolicy(FieldNamingPolicy.LOWER_CASE_WITH_UNDERSCORES)
			.setPrettyPrinting()
			.disableHtmlEscaping()
			.create();

	private final Path root;
	private final Clock clock;
	private final ReplayFormat format;
	private final Logger logger;
	/** Held until the game ends, see {@link #lockRoot()}. */
	private FileLock rootLock;

	/** @param logger receives warnings about damaged projects, under the mod's own name */
	public ProjectStore(Path root, Clock clock, ReplayFormat format, Logger logger) {
		this.root = root.toAbsolutePath().normalize();
		this.clock = clock;
		this.format = format;
		this.logger = logger;
	}

	public Path root() {
		return root;
	}

	public static final class Project {
		public String name;
		public String createdAt;
		public List<WorkingCopy> replays = new ArrayList<>();
	}

	public static final class WorkingCopy {
		/** e.g. "r1"; unique within the project, never reused. */
		public String id;
		/** ID of the original replay, e.g. its path below the replay folder (for display; untrusted). */
		public String source;
		public String sourceSha256;
		/** ID inside the original's file, null if the format has none; the working copy never uses it. */
		public String sourceUuid;
		/** ID inside this working copy (Flashback keeps its editor state under it), null if the format has none. */
		public String uuid;
		/** Working copy this one was derived from (trim), or null. */
		public String derivedFrom;
		public Long trimStartMs;
		public Long trimEndMs;
		public Integer durationMs;
		public String addedAt;
	}

	public synchronized Project create(String name) throws ProjectException {
		requireValidName(name);
		Path dir = projectDir(name);
		if (Files.exists(dir, LinkOption.NOFOLLOW_LINKS)) {
			throw new ProjectException("Project '" + name + "' already exists");
		}
		try {
			Files.createDirectories(dir.resolve("replays"));
			Files.createDirectories(dir.resolve("output"));
			Files.createDirectories(dir.resolve("tmp"));
			Project project = new Project();
			project.name = name;
			project.createdAt = clock.instant().toString();
			save(project);
			return project;
		} catch (IOException e) {
			throw new ProjectException("Could not create project '" + name + "': " + e.getMessage());
		}
	}

	/**
	 * All readable projects by name. A damaged project (unreadable {@code project.json}, or a folder renamed so it no
	 * longer matches the name inside) is logged and left out, so it never hides the others.
	 */
	public synchronized List<Project> list() throws ProjectException {
		List<Project> projects = new ArrayList<>();
		if (!Files.isDirectory(root)) {
			return projects;
		}
		try (DirectoryStream<Path> stream = Files.newDirectoryStream(root)) {
			for (Path dir : stream) {
				String name = dir.getFileName().toString();
				if (SafePaths.checkName("Project", name) == null && Files.isRegularFile(dir.resolve(PROJECT_FILE), LinkOption.NOFOLLOW_LINKS)) {
					try {
						projects.add(load(name));
					} catch (ProjectException e) {
						logger.warn("Skipping a damaged project: {}", e.getMessage());
					}
				}
			}
		} catch (IOException e) {
			throw new ProjectException("Could not list projects: " + e.getMessage());
		}
		projects.sort(Comparator.comparing(p -> p.name));
		return projects;
	}

	/**
	 * Empties the tmp folder of every project. Only jobs use it, so call this at startup, before any job runs:
	 * leftovers of a crash or a killed game (partial clips, trim copies) would otherwise stay forever.
	 * A folder that cannot be cleaned is logged and skipped. Nothing is deleted while another running game uses the same
	 * project folder, because its jobs may be working there. Returns the number of deleted entries.
	 */
	public synchronized int clearTemp() throws ProjectException {
		if (!lockRoot()) {
			logger.warn("Another running game uses the project folder {}. Its temporary files are left alone. Do not change the same "
					+ "project in both games at the same time.", root);
			return 0;
		}
		int deleted = 0;
		for (Project project : list()) {
			try {
				deleted += FileRetention.clear(projectPath(project.name, "tmp"));
			} catch (IOException e) {
				logger.warn("Could not clean the tmp folder of project '{}': {}", project.name, e.toString());
			}
		}
		return deleted;
	}

	/**
	 * Marks the project folder as in use until the game ends. The operating system releases the lock, also after a crash.
	 *
	 * @return false if another running game holds it
	 */
	private boolean lockRoot() {
		if (rootLock != null) {
			return true;
		}
		FileChannel channel = null;
		try {
			Files.createDirectories(root);
			channel = FileChannel.open(root.resolve(LOCK_FILE), StandardOpenOption.CREATE, StandardOpenOption.WRITE);
			FileLock lock = channel.tryLock();
			if (lock != null) {
				rootLock = lock;
				return true;
			}
		} catch (OverlappingFileLockException e) {
			// Held by another store in this game.
		} catch (IOException e) {
			// Read-only folder or a drive without file locks: behave as if no other game were running.
			logger.debug("Could not lock the project folder", e);
			closeQuietly(channel);
			return true;
		}
		closeQuietly(channel);
		return false;
	}

	private static void closeQuietly(FileChannel channel) {
		if (channel != null) {
			try {
				channel.close();
			} catch (IOException ignored) {
			}
		}
	}

	public synchronized Project get(String name) throws ProjectException {
		requireValidName(name);
		if (!Files.isRegularFile(projectDir(name).resolve(PROJECT_FILE), LinkOption.NOFOLLOW_LINKS)) {
			throw new ProjectException("Unknown project '" + name + "'. Use list_projects or create_project.");
		}
		return load(name);
	}

	/**
	 * Copies an original replay into the project; the {@link ReplayFormat} checks the copy and gives it a new ID. The
	 * original is only read.
	 *
	 * @param sourceId the replay's ID for the model (e.g. its path below the replay folder), recorded for display
	 */
	public synchronized WorkingCopy addReplay(String projectName, Path original, String sourceId, Integer durationMs) throws ProjectException {
		Project project = get(projectName);
		String id = nextId(project);
		try {
			Path target = projectPath(projectName, "replays/" + id + format.extension());
			Path temp = projectPath(projectName, "tmp/" + id + ".copying");
			Files.copy(original, temp, StandardCopyOption.REPLACE_EXISTING);
			String sourceSha256 = FileHash.sha256(temp);
			ReplayFormat.Identity identity;
			try {
				identity = format.adopt(temp);
			} catch (IOException e) {
				Files.deleteIfExists(temp);
				throw e;
			}
			AtomicFiles.replace(temp, target);
			WorkingCopy copy = new WorkingCopy();
			copy.id = id;
			copy.source = sourceId;
			copy.sourceSha256 = sourceSha256;
			copy.sourceUuid = identity == null ? null : identity.original().toString();
			copy.uuid = identity == null ? null : identity.copy().toString();
			copy.durationMs = durationMs;
			copy.addedAt = clock.instant().toString();
			project.replays.add(copy);
			save(project);
			return copy;
		} catch (IOException e) {
			throw new ProjectException("Could not copy replay into project '" + projectName + "': " + e.getMessage());
		}
	}

	/**
	 * Moves a replay produced inside the project (e.g. a trim result) in as a new working copy. If the format has IDs, its
	 * ID must differ from those of every original and working copy of the project, so it never shares their editor state.
	 */
	public synchronized WorkingCopy addDerived(String projectName, String parentId, Path produced, long trimStartMs,
											   long trimEndMs, Integer durationMs) throws ProjectException {
		Project project = get(projectName);
		WorkingCopy parent = workingCopy(project, parentId);
		String id = nextId(project);
		try {
			Path target = projectPath(projectName, "replays/" + id + format.extension());
			if (!produced.toRealPath().startsWith(projectDir(projectName).toRealPath())) {
				throw new IOException("produced file is outside the project");
			}
			UUID uuid = format.uuidOf(produced);
			for (WorkingCopy other : uuid == null ? List.<WorkingCopy>of() : project.replays) {
				if (uuid.toString().equals(other.uuid) || uuid.toString().equals(other.sourceUuid)) {
					throw new IOException("the produced replay has the uuid of another replay in the project");
				}
			}
			Files.move(produced, target);
			WorkingCopy copy = new WorkingCopy();
			copy.id = id;
			copy.source = parent.source;
			copy.derivedFrom = parent.id;
			copy.sourceUuid = parent.sourceUuid;
			copy.uuid = uuid == null ? null : uuid.toString();
			copy.trimStartMs = trimStartMs;
			copy.trimEndMs = trimEndMs;
			copy.durationMs = durationMs;
			copy.addedAt = clock.instant().toString();
			project.replays.add(copy);
			save(project);
			return copy;
		} catch (IOException e) {
			throw new ProjectException("Could not store trimmed copy: " + e.getMessage());
		}
	}

	public synchronized WorkingCopy workingCopy(Project project, String id) throws ProjectException {
		if (id == null || !WORKING_COPY_ID.matcher(id).matches()) {
			throw new ProjectException("Invalid replay_id '" + id + "': working copies are named like r1, r2, ...");
		}
		for (WorkingCopy copy : project.replays) {
			if (copy.id.equals(id)) {
				return copy;
			}
		}
		throw new ProjectException("Project '" + project.name + "' has no working copy '" + id + "'. Known: "
				+ project.replays.stream().map(c -> c.id).toList());
	}

	/** Absolute path of a working copy file, verified to be inside the project. */
	public synchronized Path workingCopyPath(String projectName, String id) throws ProjectException {
		WorkingCopy copy = workingCopy(get(projectName), id);
		try {
			Path path = projectPath(projectName, "replays/" + copy.id + format.extension());
			if (!Files.isRegularFile(path, LinkOption.NOFOLLOW_LINKS)) {
				throw new ProjectException("Working copy file for '" + id + "' is missing from the project folder");
			}
			return path;
		} catch (IOException e) {
			throw new ProjectException(e.getMessage());
		}
	}

	/** A path below the project folder, e.g. "output/clip.mp4" or "tmp/x". */
	public Path projectPath(String projectName, String relative) throws IOException {
		Path dir = projectDir(projectName);
		Files.createDirectories(dir);
		return SafePaths.inside(dir, Path.of(relative));
	}

	/** Project name and working copy ID for a working copy path, if it lies in a project. */
	public java.util.Optional<String[]> locate(Path workingCopy) {
		Path file = workingCopy.toAbsolutePath().normalize();
		if (!SafePaths.sameRoot(root, file)) {
			// Another drive on Windows; relativize would throw.
			return java.util.Optional.empty();
		}
		Path relative = root.relativize(file);
		if (relative.getNameCount() != 3 || relative.startsWith("..") || !"replays".equals(relative.getName(1).toString())) {
			return java.util.Optional.empty();
		}
		String fileName = relative.getName(2).toString();
		String id = fileName.endsWith(format.extension()) ? fileName.substring(0, fileName.length() - format.extension().length()) : fileName;
		if (!WORKING_COPY_ID.matcher(id).matches() || SafePaths.checkName("Project", relative.getName(0).toString()) != null) {
			return java.util.Optional.empty();
		}
		return java.util.Optional.of(new String[]{relative.getName(0).toString(), id});
	}

	public Path projectDir(String projectName) {
		return root.resolve(projectName);
	}

	private static String nextId(Project project) {
		int max = 0;
		for (WorkingCopy copy : project.replays) {
			max = Math.max(max, Integer.parseInt(copy.id.substring(1)));
		}
		return "r" + (max + 1);
	}

	private static void requireValidName(String name) throws ProjectException {
		String problem = SafePaths.checkName("Project name", name);
		if (problem != null) {
			throw new ProjectException(problem);
		}
	}

	private Project load(String name) throws ProjectException {
		try {
			String json = Files.readString(projectDir(name).resolve(PROJECT_FILE), StandardCharsets.UTF_8);
			Project project = GSON.fromJson(json, Project.class);
			if (project == null || !name.equals(project.name)) {
				throw new ProjectException("project.json of '" + name + "' is invalid (its name must match the project folder)");
			}
			if (project.replays == null) {
				project.replays = new ArrayList<>();
			}
			project.replays.removeIf(copy -> copy == null || copy.id == null || !WORKING_COPY_ID.matcher(copy.id).matches());
			return project;
		} catch (IOException | JsonParseException e) {
			throw new ProjectException("Could not read project '" + name + "': " + e.getMessage());
		}
	}

	private void save(Project project) throws IOException {
		AtomicFiles.writeString(projectDir(project.name).resolve(PROJECT_FILE), GSON.toJson(project) + "\n");
	}
}
