# MCP Core

Shared library of three Fabric mods that expose a Minecraft mod as a local MCP server:

- Flashback MCP (port 25596)
- Replay MCP (port 25595)
- Axiom MCP (port 25597)

Plain Java 25 without Minecraft classes, so the same jar works on every Minecraft version the mods target.

| Module | Package | Contents |
|---|---|---|
| `mcp-core` | `io.github.duzzl.mcpcore` | MCP server on 127.0.0.1 (Streamable HTTP, JSON-RPC, both protocol eras), tool registry and schema validation, async jobs, config file handling, path scrubbing |
| `replay-core` | `io.github.duzzl.replaycore` | For Flashback MCP and Replay MCP only: event timeline and scene analysis, briefs and planners, shot math and checks, approvals, projects with working copies, maps, camera framing, contact sheets |

## Build

JDK 25 required.

- Tests: `./gradlew test` (joining clips with a real ffmpeg is opt-in: `./gradlew :replay-core:test --tests '*ClipConcatTest' -Dreplaycore.ffmpeg=<path to ffmpeg>`)
- Make it available to the mods on this machine: `./gradlew publishToMavenLocal`

The mods resolve it from the local Maven repository (`~/.m2`) and ship it inside their jar (jar-in-jar). After changing
the library, publish it again before building a mod.

`replay-core` builds on `mcp-core`. What differs between the two replay mods is passed in by the mod: `ReplayFormat` (file
extension, checks and IDs of working copies) and `OutputFields` (output settings of a brief). Reading a recording stays in
the mods; their decoders feed `EventCollector`. A cached analysis carries `ReplayAnalysis.version(decoder version)`, so raise
`MODEL_VERSION` when the shared extraction or the format changes, and the mod's own decoder version for changes there.

## Rules for changes

- When several mods bring this library, Fabric Loader loads only the newest copy. Every 1.x version must therefore keep
  working with mods built against an older 1.x: add, do not remove or change. A breaking change needs version 2.0.0.
- No static state that a mod sets: all mods share the classes in one game. Settings belong to the `McpHttpServer`,
  `McpDispatcher`, `JobManager` or `McpRegistry` instance of a mod. (The only exception is `PathScrubber`: mods add the
  folders to hide from messages to one shared list, which only ever hides more.)
- No Minecraft, Fabric or mod API. Gson and SLF4J come from the game; compile against the lowest supported versions.

## License

GPL-3.0-or-later
