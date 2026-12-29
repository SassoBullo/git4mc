# Subagent guide

This page is the entry point for future coding agents working on git4mc. It describes the current repository structure and the rules for safe handoffs. For player-facing behavior, start with the other wiki pages instead.

## Quick start

1. Read [`../AGENTS.md`](../AGENTS.md) for the compact operating contract.
2. Read [`../tasks/README.md`](../tasks/README.md) and choose one focused task file.
3. Run `git status --short`. The working tree contained substantial uncommitted implementation when this guide was added; preserve and build on it.
4. Read the relevant behavior page and source file before editing.
5. Make a focused change, add regression coverage, and record tests and remaining risks in the task file's **Handoff notes**.
6. Do not commit or push unless the task or user explicitly asks for publication. Final review is task 15.

## Repository map

```text
/workspace/git4mc/
  build.gradle, gradle.properties       Fabric/Loom, Java 25, tests, JGit bundling
  src/main/java/com/sassobullo/git4mc/
    Git4Mc.java                         Fabric entry point and service lifecycle
    Git4McCommands.java                 /git4mc command tree and chat prompts
    Git4McGui.java                      chest-menu actions and text input handoff
    Git4McTextInput.java                one-shot chat prompts for commands and GUIs
    Git4McService.java                  save-backed service, exports, HTTP configuration
    CheckoutTransaction.java            Git/world rollback coordination
    repo/                               JGit repositories, snapshots, refs, releases
    workspace/                          region layout, player handling, structure restore
    schematic/                          live-region schematic capture/export
    download/                           HTTP configuration and read-only listener
    gui/                                vanilla chest menu primitives and items
  src/main/resources/
    fabric.mod.json                     mod metadata
    data/git4mc/                       shared workspace dimension definitions
  src/test/java/com/sassobullo/git4mc/  JUnit/Mockito regression tests
  wiki/                                 English behavior and development documentation
  tasks/                                one markdown handoff file per work item (status tracked in tasks/README.md)
```

### Responsibility boundaries

| Area | Primary classes | Important invariant |
| --- | --- | --- |
| Commands and GUI | `Git4McCommands`, `Git4McGui`, `gui/` | Operator-only actions; container clicks are cancelled and only primary left-clicks trigger actions. |
| Service and persistence | `Git4McService`, `RepoManager` | State belongs below the current server save's `data/git4mc/` directory. |
| Git and releases | `repo/SnapshotStore`, `CheckoutState` | Historical reads use committed trees; releases are local annotated tags, not GitHub Releases. |
| Workspace regions | `workspace/WorkspaceLayout`, `WorkspaceManager` | Each repository has a bounded, non-overlapping 64 × 256 × 64 region in `git4mc:workspace`. |
| Snapshot restore | `workspace/BuildSnapshot` | Validate before destructive writes; restore complete entities and block entities without silent loss. |
| Schematic delivery | `schematic/`, `download/` | Exports are vanilla structure NBT; HTTP is optional and must remain loopback-only. |

## Storage and runtime invariants

- The mod is server-side. No client mod is required for commands, chest GUIs, or manual file delivery on a dedicated server.
- Keep `fabric.mod.json` at `"environment": "*"`: the code has no client-only features, but a `"server"` value prevents Fabric Loader from initializing the mod inside the physical client's integrated singleplayer server, so `/git4mc` would be absent there.
- Repository data, working snapshots, releases, exports, and HTTP configuration survive restarts in the server save.
- Builds use the shared workspace dimension, not one dimension per repository.
- Repository snapshots are sparse gzip-compressed vanilla structure NBT: only exact vanilla-air records are omitted, while cave air, void air, and modded air-like records are retained. Schematic export uses a separate dense path — an explicit record for every position of the exported volume, omitted positions filled with exact vanilla air only — with separate compressed/uncompressed quotas enforced after expansion. Do not conflate the two format paths.
- Players are excluded from snapshots and must never be discarded by workspace clearing. Destructive operations relocate players safely.
- Entity restoration must preserve complete rider trees and UUIDs. Block entities must be validated before clearing and registered exactly once.
- HTTP is disabled by default. The listener is loopback-only and enforced in configuration and at bind time; remote delivery requires manual copying or a separately reachable setup.
- Use the server thread for level access. Keep generated `run/`, `logs/`, `.gradle/`, and `build/` content out of commits.

## Build and test

The repository uses Minecraft Java Edition **26.3**, Java **25**, Fabric Loader **0.20.1**, and the workspace-local Gradle cache.

```bash
cd /workspace/git4mc
export JAVA_HOME=/workspace/git4mc-tools/jdk25
export PATH="$JAVA_HOME/bin:$PATH"
export GRADLE_USER_HOME=/workspace/git4mc-tools/gradle-home
./gradlew clean test jar
```

For a quicker feedback loop, run `./gradlew test`. Do not treat a successful compile as proof of real-server GUI, entity, or player-relocation behavior; see task 12 and task 14.

## Smoke-test rule

Use a fresh isolated directory below `/tmp/opencode/` with its own `run/world`. Do not use `/workspace/git4mc/run/world` or an older smoke save. Record export/download results and clean shutdown in the task handoff notes.

## Verification status

Current state of the handoff (2026-12-29):

- **Unit tests:** 117 tests green on a clean Java 25 build (`./gradlew clean test jar`, BUILD SUCCESSFUL; task 14).
- **Runtime smoke (console scope):** the console-runnable `/git4mc` surface was verified on a real isolated server with a fresh save — help, repository list/init/select, capture/commit, log, release create/load (including quoted slash-containing names), checkout (including the dirty-tree refusal described below), schematic and release export, HTTP enable/status/disable, export/download byte comparison, and restart persistence (tasks 12 and 14).
- **Client-dependent behavior: statically reviewed only.** No real Minecraft client exists in this environment, so the following have never been runtime-verified and remain pending real-client verification: chest GUI clicks, pagination, and Back controls; consumption of non-primary container clicks; chat prompts including cancel and disconnect behavior; `/git4mc block` placing beneath the player; teleportation and player return during destructive operations. Entity-only restore with a full rider tree was verified at runtime via console-summoned entities (task 12).

Runtime gotchas worth knowing before re-running a smoke:

- A checkout whose live `build.snapshot` conflicts with the target revision is refused by JGit's conflict guard (`Checkout conflict with files: …`). This is the designed dirty-checkout guard, not a bug; commit or otherwise resolve the conflict first.
- Block checks under `execute in git4mc:workspace` silently no-op until the region chunks are force-loaded.
- `build.snapshot` is recaptured live on status/checkout/capture, so its bytes may drift across server restarts even when persistence is intact (file set, refs, releases, and entities identical). That drift is not a persistence failure.

## Documentation and publication

- Keep user behavior documentation in `wiki/` and agent handoff instructions in `tasks/`.
- Update `wiki/` when commands, storage formats, dependencies, GUI behavior, or security behavior changes.
- Before publication, inspect the full diff and exclude generated files and secrets. See [`../tasks/15-review-publish.md`](../tasks/15-review-publish.md).

## Related pages

- [Root agent instructions](../AGENTS.md)
- [Architecture](architecture.md)
- [Commands](commands.md)
- [Chest GUI](gui.md)
- [Releases and schematics](releases-schematics.md)
- [Development setup](development.md)
- [Task index](../tasks/README.md)
