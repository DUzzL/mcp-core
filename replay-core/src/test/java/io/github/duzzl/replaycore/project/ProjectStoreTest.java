package io.github.duzzl.replaycore.project;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.slf4j.LoggerFactory;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Clock;
import java.util.List;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class ProjectStoreTest {
	@TempDir
	Path dir;

	// ---- names and paths ----

	@ParameterizedTest
	@ValueSource(strings = {"base", "my-base_2", "a", "0day"})
	void validNames(String name) {
		assertNull(SafePaths.checkName("Project", name));
	}

	@ParameterizedTest
	@ValueSource(strings = {"", "Base", "../x", "a/b", "a\\b", "a b", ".hidden", "-x", "con", "NUL", "com1", "lpt9", "aux",
			"xxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxx", "name.zip", "a:b"})
	void invalidNames(String name) {
		assertNotNull(SafePaths.checkName("Project", name));
	}

	@Test
	void insideRejectsTraversal() throws IOException {
		Path root = Files.createDirectories(dir.resolve("root"));
		assertTrue(SafePaths.inside(root, Path.of("output/clip")).startsWith(root.toRealPath()));
		assertThrows(IOException.class, () -> SafePaths.inside(root, Path.of("../escape")));
		assertThrows(IOException.class, () -> SafePaths.inside(root, Path.of("output/../../escape")));
		assertThrows(IOException.class, () -> SafePaths.inside(root, dir.resolve("elsewhere").toAbsolutePath()));
	}

	// ---- projects ----

	@Test
	void createListAndGetProjects() throws Exception {
		ProjectStore store = TestReplays.store(dir.resolve("projects"));
		store.create("base");
		store.create("arena");
		assertEquals(List.of("arena", "base"), store.list().stream().map(p -> p.name).toList());
		assertTrue(Files.isDirectory(dir.resolve("projects/base/replays")));
		assertTrue(Files.isDirectory(dir.resolve("projects/base/output")));
		ProjectException duplicate = assertThrows(ProjectException.class, () -> store.create("base"));
		assertTrue(duplicate.getMessage().contains("already exists"));
		assertThrows(ProjectException.class, () -> store.create("../evil"));
		assertThrows(ProjectException.class, () -> store.create("con"));
		ProjectException unknown = assertThrows(ProjectException.class, () -> store.get("nope"));
		assertTrue(unknown.getMessage().contains("Unknown project"));
	}

	// ---- working copies ----

	@Test
	void workingCopiesGetANewIdAndTheOriginalNeverChanges() throws Exception {
		Path original = TestReplays.write(dir.resolve("orig.test"), TestReplays.ORIGINAL);
		String before = FileHash.sha256(original);
		long modified = Files.getLastModifiedTime(original).toMillis();
		ProjectStore store = TestReplays.store(dir.resolve("projects"));
		store.create("base");

		ProjectStore.WorkingCopy first = store.addReplay("base", original, "pvp/orig.test", 660_000);
		ProjectStore.WorkingCopy second = store.addReplay("base", original, "pvp/orig.test", 660_000);
		assertEquals("r1", first.id);
		assertEquals("r2", second.id);
		assertEquals("pvp/orig.test", first.source);
		assertEquals(before, first.sourceSha256, "the hash is the original's, taken before the format changes the copy");
		assertEquals(before, FileHash.sha256(original), "original unchanged");
		assertEquals(modified, Files.getLastModifiedTime(original).toMillis());
		assertEquals(TestReplays.ORIGINAL.toString(), first.sourceUuid);
		assertNotEquals(first.sourceUuid, first.uuid);
		assertNotEquals(first.uuid, second.uuid);

		Path copy = store.workingCopyPath("base", "r1");
		assertEquals(dir.resolve("projects/base/replays/r1.test").toRealPath(), copy.toRealPath());
		assertEquals(first.uuid, new TestReplays().uuidOf(copy).toString());
		assertThrows(ProjectException.class, () -> store.workingCopyPath("base", "r3"));
		assertThrows(ProjectException.class, () -> store.workingCopyPath("base", "../r1"));
		assertThrows(ProjectException.class, () -> store.workingCopyPath("base", "orig"));
		assertEquals(first.uuid, TestReplays.store(dir.resolve("projects")).get("base").replays.getFirst().uuid, "survives a restart");
	}

	@Test
	void rejectedReplaysLeaveNothingBehind() throws Exception {
		ProjectStore store = TestReplays.store(dir.resolve("projects"));
		store.create("base");
		Path bad = Files.writeString(dir.resolve("bad.test"), "something else");
		ProjectException e = assertThrows(ProjectException.class, () -> store.addReplay("base", bad, "bad.test", 1000));
		assertTrue(e.getMessage().contains("not a replay"), e.getMessage());
		assertEquals(0, store.get("base").replays.size());
		for (String folder : List.of("tmp", "replays")) {
			try (var files = Files.list(store.projectDir("base").resolve(folder))) {
				assertEquals(0, files.count(), folder);
			}
		}
		assertTrue(Files.exists(bad));
	}

	@Test
	void addDerivedOnlyAcceptsFilesInsideTheProjectWithTheirOwnId() throws Exception {
		ProjectStore store = TestReplays.store(dir.resolve("projects"));
		store.create("base");
		ProjectStore.WorkingCopy parent = store.addReplay("base", TestReplays.write(dir.resolve("orig.test"), TestReplays.ORIGINAL),
				"orig.test", 660_000);
		UUID uuid = UUID.randomUUID();
		Path produced = TestReplays.write(store.projectPath("base", "tmp/trimmed.test"), uuid);
		ProjectStore.WorkingCopy derived = store.addDerived("base", "r1", produced, 300_000, 600_000, 300_000);
		assertEquals("r2", derived.id);
		assertEquals("r1", derived.derivedFrom);
		assertEquals(uuid.toString(), derived.uuid);
		assertEquals(parent.sourceUuid, derived.sourceUuid);
		assertFalse(Files.exists(produced));
		assertTrue(Files.exists(store.workingCopyPath("base", "r2")));

		Path outside = TestReplays.write(dir.resolve("outside.test"), UUID.randomUUID());
		assertThrows(ProjectException.class, () -> store.addDerived("base", "r1", outside, 0, 5000, 5000));
		assertTrue(Files.exists(outside));
		for (String taken : List.of(parent.sourceUuid, parent.uuid, derived.uuid)) {
			Path same = TestReplays.write(store.projectPath("base", "tmp/same.test"), UUID.fromString(taken));
			ProjectException e = assertThrows(ProjectException.class, () -> store.addDerived("base", "r1", same, 0, 5000, 5000));
			assertTrue(e.getMessage().contains("uuid"), e.getMessage());
			Files.delete(same);
		}
		Path notReplay = Files.writeString(store.projectPath("base", "tmp/x.test"), "data");
		assertThrows(ProjectException.class, () -> store.addDerived("base", "r1", notReplay, 0, 5000, 5000));
		assertEquals(2, store.get("base").replays.size());
	}

	@Test
	void formatsWithoutIdsStoreNone() throws Exception {
		ReplayFormat plain = new ReplayFormat() {
			@Override
			public String extension() {
				return ".mcpr";
			}

			@Override
			public Identity adopt(Path copy) {
				return null;
			}

			@Override
			public UUID uuidOf(Path replay) {
				return null;
			}
		};
		ProjectStore store = new ProjectStore(dir.resolve("projects"), Clock.systemUTC(), plain, LoggerFactory.getLogger("test"));
		store.create("base");
		Path original = Files.writeString(dir.resolve("a.mcpr"), "x");
		assertNull(store.addReplay("base", original, "a.mcpr", 1000).uuid);
		Path produced = Files.writeString(store.projectPath("base", "tmp/trimmed.mcpr"), "y");
		ProjectStore.WorkingCopy derived = store.addDerived("base", "r1", produced, 0, 500, 500);
		assertNull(derived.uuid);
		assertNull(derived.sourceUuid);
		assertFalse(Files.readString(store.projectDir("base").resolve(ProjectStore.PROJECT_FILE)).contains("uuid"));
		assertEquals("x", Files.readString(store.workingCopyPath("base", "r1")));
	}

	@Test
	void temporaryFilesAreLeftAloneWhileAnotherGameUsesTheFolder() throws Exception {
		ProjectStore first = TestReplays.store(dir.resolve("projects"));
		first.create("base");
		Path leftover = Files.writeString(first.projectPath("base", "tmp/old.part"), "x");
		assertEquals(1, first.clearTemp());
		assertFalse(Files.exists(leftover));

		Path working = Files.writeString(first.projectPath("base", "tmp/render.part"), "x");
		assertEquals(0, TestReplays.store(dir.resolve("projects")).clearTemp());
		assertTrue(Files.exists(working), "the first game still works on it");
		assertEquals(List.of("base"), first.list().stream().map(p -> p.name).toList(), "the lock file is not a project");
		assertEquals(1, first.clearTemp(), "the owner may clean again");
	}

	@Test
	void filesAreReplacedWithoutLeavingTemporaryOnes() throws Exception {
		Path file = dir.resolve("new/folder/data.json");
		AtomicFiles.writeString(file, "one");
		AtomicFiles.writeString(file, "two \u00e4");
		assertEquals("two \u00e4", Files.readString(file));
		try (var files = Files.list(file.getParent())) {
			assertEquals(List.of(file), files.toList());
		}
	}

	@Test
	void locateMapsWorkingCopiesBackToProjects() {
		ProjectStore store = TestReplays.store(dir.resolve("projects"));
		Path copy = dir.resolve("projects/base/replays/r12.test");
		assertEquals(List.of("base", "r12"), List.of(store.locate(copy).orElseThrow()));
		assertTrue(store.locate(dir.resolve("projects/base/output/r1.test")).isEmpty());
		assertTrue(store.locate(dir.resolve("elsewhere/base/replays/r1.test")).isEmpty());
		assertTrue(store.locate(dir.resolve("projects/Base/replays/r1.test")).isEmpty());
	}
}
