package io.github.duzzl.replaycore.project;

import org.slf4j.LoggerFactory;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Clock;
import java.util.UUID;

/** Replay files of an imaginary mod for tests: text files that start with "replay" and name an ID in the second line. */
final class TestReplays implements ReplayFormat {
	static final UUID ORIGINAL = UUID.fromString("0f8e3c3a-5d2b-4c1e-9a77-2b6c1d0e9f10");

	static ProjectStore store(Path root) {
		return new ProjectStore(root, Clock.systemUTC(), new TestReplays(), LoggerFactory.getLogger("test"));
	}

	static Path write(Path file, UUID uuid) throws IOException {
		return Files.writeString(file, "replay\n" + uuid);
	}

	@Override
	public String extension() {
		return ".test";
	}

	@Override
	public Identity adopt(Path copy) throws IOException {
		Identity identity = new Identity(uuidOf(copy), UUID.randomUUID());
		write(copy, identity.copy());
		return identity;
	}

	@Override
	public UUID uuidOf(Path replay) throws IOException {
		String[] lines = Files.readString(replay).split("\n");
		if (lines.length != 2 || !lines[0].equals("replay")) {
			throw new IOException("not a replay");
		}
		return UUID.fromString(lines[1]);
	}
}
