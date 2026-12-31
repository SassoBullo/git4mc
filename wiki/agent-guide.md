# Subagent guide

This page is the entry point for future coding agents working on git4mc. It describes the current repository structure and the rules for safe handoffs. For player-facing behavior, start with the other wiki pages instead.

## Quick start

1. Read [`../AGENTS.md`](../AGENTS.md) for the compact operating contract.
2. Read [`../tasks/README.md`](../tasks/README.md) and choose one focused task file.
3. Run `git status --short`. The first feature batch (tasks 17–24) is implemented but uncommitted; preserve and build on it.
4. Read the relevant behavior page and source file before editing.
5. Make a focused change, add regression coverage, and record tests and remaining risks in the task file's **Handoff notes**.
6. Do not commit or push unless the task or user explicitly asks for publication. Final review is task 15.

## Repository map

```text
/workspace/git4mc/
  build.gradle, gradle.properties       Fabric/Loom, Java 25, tests, JGit bundling
  src/main/java/com/sassobullo/git4mc/
    Git4Mc.java                         Fabric entry point and service lifecycle
    Git4McCommands.java                 /git4mc and /g4m command tree and chat prompts
    Git4McGui.java                      chest-menu actions and text input handoff
    Git4McTextInput.java                one-shot chat prompts for commands and GUIs
    PlayerSelectionSync.java            runtime selection ↔ dimension lifecycle sync (task 27)
    Git4McService.java                  save-backed service, exports, HTTP configuration
    CheckoutTransaction.java            Git/world rollback coordination
    repo/                               JGit repositories, snapshots, refs, releases
    workspace/                          region layout, dimension metadata, player selection, structure restore
    schematic/                          live-region schematic capture/export
    download/                           HTTP configuration and read-only listener
    gui/                                vanilla chest menu primitives and items
  src/main/resources/
    fabric.mod.json                     mod metadata
    data/git4mc/                       shared workspace + 64 bundled pool dimension definitions (task 26)
  src/test/java/com/sassobullo/git4mc/  JUnit/Mockito regression tests
  wiki/                                 English behavior and development documentation
  tasks/                                one markdown handoff file per work item (status tracked in tasks/README.md)
```

### Responsibility boundaries

| Area | Primary classes | Important invariant |
| --- | --- | --- |
| Commands and GUI | `Git4McCommands`, `Git4McGui`, `gui/` | `/git4mc` and `/g4m` share one tree; operator-only actions; container clicks are cancelled and only primary left-clicks trigger actions. |
| Service and persistence | `Git4McService`, `RepoManager` | State belongs below the current server save's `data/git4mc/` directory. |
| Git and releases | `repo/SnapshotStore`, `CheckoutState` | Historical reads use committed trees; releases are local annotated tags, not GitHub Releases. |
| Workspace regions | `workspace/WorkspaceLayout`, `WorkspaceManager`, `DimensionMetadata`, `PlayerRepositorySelection`, `PoolDestination` | Current runtime still uses bounded, non-overlapping 64 × 256 × 64 regions in `git4mc:workspace`. Dimension metadata and per-player selection exist; since task 27 `PlayerSelectionSync` keeps the runtime per-player selection aligned with each player's dimension (join/respawn/teleport/disconnect) via `PlayerSelectionSync.selection()`. Task 28 added the per-player pool service API (`WorkspaceManager.selectAndTeleport` / `teleportToDefaultDestination`, exposed via `Git4McService`): selection is written only after a successful teleport. Task 29 wired command/GUI routing into that model (player resolution: dimension → selection → error; console keeps the server default) and guards content operations (capture/restore/reset/block placement) against pool-assigned repositories; making the content machinery itself pool-aware remains future work. |
| Snapshot restore | `workspace/BuildSnapshot` | Validate before destructive writes; restore complete entities and block entities without silent loss. Capture accepts an ignore list (task 30) merged into the vanilla exclusion mechanism; restore is unaffected by it. |
| Schematic delivery | `schematic/`, `download/` | Exports are vanilla structure NBT; HTTP is optional and must remain loopback-only. |

## Storage and runtime invariants

- The mod is server-side. No client mod is required for commands, chest GUIs, or manual file delivery on a dedicated server.
- Keep `fabric.mod.json` at `"environment": "*"`: the code has no client-only features, but a `"server"` value prevents Fabric Loader from initializing the mod inside the physical client's integrated singleplayer server, so `/git4mc` would be absent there.
- Repository data, working snapshots, releases, exports, and HTTP configuration survive restarts in the server save.
- Current builds still use the shared workspace dimension for workspace content, not one dimension per repository. Tasks 17–18 added the pre-registered-pool design and `dimension-metadata.tsv` model; task 26 shipped the 64 pool dimension resources (`workspace_00`…`workspace_63`, flat void, shared `git4mc:workspace` type with `default_clock: minecraft:overworld`); task 27 keeps the runtime per-player repository selection synchronized with each player's current dimension (a player in an assigned pool dimension has that repository selected; the overworld, legacy workspace, unassigned, or unknown dimensions clear it; disconnect and server stop remove the entry); task 28 added the per-player select+teleport service API (`Git4McService.selectAndTeleport(player, repository)` selects and teleports only that player into the repository's pool dimension, `teleportToDefaultDestination(player)` sends a player to the overworld with the selection cleared, and the selection is written only after a successful teleport); task 29 routed player commands and GUIs through the per-player resolution (explicit argument → pool dimension → selection → explicit error; console keeps the explicit-argument/server-default policy and never consumes a player's selection) and refuses content operations for pool-assigned repositories with an explicit error instead of touching the legacy shared region. Save migration into the pool remains future work, and this release does not support existing shared-workspace saves — use fresh saves for verification. `DimensionPoolResourcesTest` pins the resource set to `DimensionMetadata.dimensionId`.
- Repository snapshots are sparse gzip-compressed vanilla structure NBT: only exact vanilla-air records are omitted, while cave air, void air, and modded air-like records are retained. Schematic export uses a separate dense path — an explicit record for every position of the exported volume, omitted positions filled with exact vanilla air only — with separate compressed/uncompressed quotas enforced after expansion. Do not conflate the two format paths.
- Task 30 added the per-repository block ignore filter: `workspace/BlockIgnoreStore` persists block registry IDs in `data/git4mc/block-ignores.tsv` (v1: header plus one `;`-joined sorted-ids row per repository), and `WorkspaceManager.captureRegion` merges them into the capture exclusion list so new snapshots — and therefore commits, releases, and live-workspace exports — omit them. The filter is capture-only: the live world and older snapshots keep ignored blocks, and an unresolvable stored ID is skipped with a warning instead of failing the capture. Command/GUI `add` boundaries validate against the block registry and store the normalized ID; `remove` skips the registry check so stale entries stay removable.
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

- **Unit tests:** 219 tests across 26 suites green (`./gradlew test`, 2026-12-29, task 29); the 0.2.0 release verification re-ran `./gradlew clean test jar` on the version bump (BUILD SUCCESSFUL, `git4mc-0.2.0.jar` built). Task 29 added `Git4McPlayerRoutingTest` (player resolution order, console independence, per-player select/teleport vs console default, bare-root menu parity) and `WorkspaceContentGuardTest` (content-operation guard messages, non-destructive refusal, navigation unaffected).
- **Runtime smoke (console scope):** the console-runnable `/git4mc` surface was verified on a real isolated server with a fresh save — help, repository list/init/select, capture/commit, log, release create/load (including quoted slash-containing names), checkout (including the dirty-tree refusal described below), schematic and release export, HTTP enable/status/disable, export/download byte comparison, and restart persistence (tasks 12 and 14). No new runtime smoke was run for tasks 17–24. Tasks 25–27 verified the dimension pool on fresh isolated dedicated servers (console scope): all 64 pool levels created eagerly with lazy chunks, on-demand forceloading and block edits, block/clock/ticket persistence across a clean restart, and clean startup/shutdown with the selection-sync wiring (no players present).
- **Client-dependent behavior: statically reviewed or unit-tested only.** No real Minecraft client exists in this environment, so the following have never been runtime-verified and remain pending real-client verification: chest GUI clicks, pagination, and Back controls; consumption of non-primary container clicks; bare `/git4mc` and `/g4m` menu opening; chat prompts including `-`/`cancel`, `none` release notes, and disconnect behavior; the six-block palette; repository icon set/reset and list rendering; `/git4mc block` placing beneath the player; teleportation and player return during destructive operations; pool-dimension sky/clock rendering and dimension-change visuals; actual player teleportation into and out of pool dimensions. Entity-only restore with a full rider tree was verified at runtime via console-summoned entities (task 12).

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
