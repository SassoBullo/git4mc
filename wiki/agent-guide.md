# Subagent guide

This page is the entry point for future coding agents working on git4mc. It describes the current repository structure and the rules for safe handoffs. For player-facing behavior, start with the other wiki pages instead.

## Quick start

1. Read [`../AGENTS.md`](../AGENTS.md) for the compact operating contract.
2. Read [`../tasks/README.md`](../tasks/README.md) and choose one focused task file.
3. Run `git status --short`. The 0.3.0 post-feedback work (tasks 43–53) is uncommitted on top of the published history; preserve it and build on it.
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
    workspace/                          region layout, dimension metadata (bounds + foundation material), player selection, structure restore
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
| Workspace regions | `workspace/WorkspaceLayout`, `WorkspaceManager`, `DimensionMetadata`, `PlayerRepositorySelection`, `PoolDestination`, `WorkspaceDestination` | The runtime resolves one destination per repository (task 40): a pool-assigned repository uses its bounded, non-overlapping metadata region — default 64 × 256 × 64, but since task 35 configurable per repository (base size, platform Y level, foundation material) — in its assigned `git4mc:workspace_NN` pool dimension, and every live content operation (capture/restore/reset/placement/status recapture/checkout/release load/live export) routes there — the legacy shared region is never read or written for it; a legacy-only repository keeps the shared `git4mc:workspace` region (fixed size, always bedrock foundation). Dimension metadata and per-player selection exist; since task 27 `PlayerSelectionSync` keeps the runtime per-player selection aligned with each player's dimension (join/respawn/teleport/disconnect) via `PlayerSelectionSync.selection()`. Task 28 added the per-player pool service API (`WorkspaceManager.selectAndTeleport` / `teleportToDefaultDestination`, exposed via `Git4McService`): selection is written only after a successful teleport. Task 29 wired command/GUI routing into that model (player resolution: dimension → selection → error; console keeps the server default) and guarded content operations against pool-assigned repositories; task 40 retired that guard when the content machinery became pool-aware. Task 35 added the per-repository foundation/base configuration (material default `minecraft:bedrock`, platform Y level, base size) persisted in the metadata v3 material/bounds fields, the `git4mc:none` no-platform sentinel, and the creation prompts (`createRepositoryWithFoundation`). |
| Snapshot restore | `workspace/BuildSnapshot` | Validate before destructive writes; restore complete entities and block entities without silent loss. Capture accepts an ignore list (task 30) merged into the vanilla exclusion mechanism; restore is unaffected by it. |
| Schematic delivery | `schematic/`, `download/` | Exports are vanilla structure NBT; HTTP is optional and must remain loopback-only. |

## Storage and runtime invariants

- The mod is server-side. No client mod is required for commands, chest GUIs, or manual file delivery on a dedicated server.
- Keep `fabric.mod.json` at `"environment": "*"`: the code has no client-only features, but a `"server"` value prevents Fabric Loader from initializing the mod inside the physical client's integrated singleplayer server, so `/git4mc` would be absent there.
- Repository data, working snapshots, releases, exports, and HTTP configuration survive restarts in the server save.
- Since task 40, content operations for pool-assigned repositories run in their assigned pool dimension; the shared `git4mc:workspace` dimension remains the legacy-only path. Tasks 17–18 added the pre-registered-pool design and `dimension-metadata.tsv` model; task 26 shipped the 64 pool dimension resources (`workspace_00`…`workspace_63`, flat void, shared `git4mc:workspace` type with `default_clock: minecraft:overworld`) — task 40 additionally set `features: false` on the pool JSONs because the 26.3 `the_void` biome carries the hardcoded `minecraft:void_start_platform` feature, which would otherwise place a stone slab platform in every generated pool dimension's origin chunk (the legacy `workspace.json` is deliberately untouched); task 51 switched every dimension JSON — legacy and pool — to the bundled `git4mc:workspace` biome, an exact `the_void` mirror with `has_precipitation: true` (same sky/water colors, carvers, empty natural-mob-spawn overlay, and the same feature list including `void_start_platform`), so MC 26.3's client rain renderer draws the vanilla global weather inside repository dimensions (biomes bake at generation time: pre-task-51 regions stay dry); task 27 keeps the runtime per-player repository selection synchronized with each player's current dimension (a player in an assigned pool dimension has that repository selected; the overworld, legacy workspace, unassigned, or unknown dimensions clear it; disconnect and server stop remove the entry); task 28 added the per-player select+teleport service API (`Git4McService.selectAndTeleport(player, repository)` selects and teleports only that player into the repository's pool dimension, `teleportToDefaultDestination(player)` sends a player to the overworld with the selection cleared, and the selection is written only after a successful teleport); task 29 routed player commands and GUIs through the per-player resolution (explicit argument → pool dimension → selection → explicit error; console keeps the explicit-argument/server-default policy and never consumes a player's selection); task 40 retired the content guard — capture, restore, reset, placement, status recapture, checkout, release load, and live export resolve one `WorkspaceDestination` per repository and never read or write the legacy shared region for a pool-assigned repository. Save migration into the pool remains future work, and this release line does not support existing shared-workspace saves — use fresh saves for verification. `DimensionPoolResourcesTest` pins the resource set to `DimensionMetadata.dimensionId` and the task-40 `features: false` divergence from the legacy file.
- Repository snapshots are sparse gzip-compressed vanilla structure NBT: only exact vanilla-air records are omitted, while cave air, void air, and modded air-like records are retained. Schematic export uses a separate dense path — an explicit record for every position of the exported volume, omitted positions filled with exact vanilla air only — with separate compressed/uncompressed quotas enforced after expansion. Do not conflate the two format paths.
- Task 30 added the per-repository block ignore filter: `workspace/BlockIgnoreStore` persists block registry IDs in `data/git4mc/block-ignores.tsv` (v1: header plus one `;`-joined sorted-ids row per repository), and `WorkspaceManager.captureRegion` merges them into the capture exclusion list so new snapshots — and therefore commits, releases, and live-workspace exports — omit them. The filter is capture-only: the live world and older snapshots keep ignored blocks, and an unresolvable stored ID is skipped with a warning instead of failing the capture. Command/GUI `add` boundaries validate against the block registry and store the normalized ID; `remove` skips the registry check so stale entries stay removable. Task 46 renamed the user-facing feature to `.gitignore` (GUI wording and help) and the typed command to `gitignore` (the old `ignore` command was removed without an alias); task 47 turned the GUI list into a container of virtual block entries whose move-out gesture (primary left-click picks an entry up, primary left-click on a player-inventory slot removes exactly that rule, inventory-full keeps the rule) replaces chat removal prompts; task 48 added the per-repository entity capture presets: `workspace/EntityPresetStore` persists `none`/`items`/`all` in `data/git4mc/entity-presets.tsv` (v1 header, tab-separated `repo<TAB>preset` rows; `none` never round-trips), the preset filter runs after the safety filtering and before normalization in the capture path, players are never captured under any preset, presets are capture-only (live entities and older snapshots untouched), repository deletion clears the stored preset, and both the `gitignore entities` command subtree and the ignore GUI's slot-30 cycling control expose them with click-time operator re-checks.
- Task 35 (GitHub issue #7) made the foundation/base configurable per repository: the foundation **material** (default `minecraft:bedrock`; the reserved `git4mc:none` sentinel — UX token `none` — means no platform: nothing is laid, the region bottom stays natural, and safe-spawn falls back to the region centre), the **platform Y level** (the bounds origin Y, default 0), and the **base size** (the bounds size, default 64 × 256 × 64) persist in `dimension-metadata.tsv` v3 (the material field appended; v1/v2 rows stay readable). The platform is saved content — captured into commits/releases/exports and restored from them; ROADMAP item 7 (foundation exclusion) was rejected/withdrawn 2027-01-01 and no exclusion logic exists. Material/bounds changes never rewrite an existing foundation or move/resize an existing build: they take effect on the next explicit reset/re-init or workspace operation; the legacy shared-workspace path always lays bedrock. The material is registry-validated at the command/GUI boundary (unresolvable at operation time → bedrock fallback with warning); the bounds ceilings live in the metadata store (`DimensionMetadata.validateBounds` + `BuildSnapshot.MAX_FOOTPRINT`/`MAX_BLOCK_VOLUME`), and restore places snapshots at their recorded size. Key files: `Git4McCommands` (the `foundation` branch, `NO_PLATFORM_TOKEN`, the `init` creation chain, `createRepositoryWithFoundation`), `Git4McGui` (`openBaseConfig`, the **No platform** item, `promptRepository`), `WorkspaceManager` (no-platform laying, `resolveFoundationBlock`, `requireSafeSpawn` centre fallback), `DimensionMetadata` (`NO_PLATFORM_MATERIAL`, v3), and the `Git4McService` facade setters.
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

Current state of the handoff (2027-01-01, post-feedback reconciliation of tasks 43–53 for the 0.3.0 release):

- **Unit tests:** 450 tests across 47 suites green (`./gradlew clean test jar`, 2027-01-01, task 35 foundation reconciliation; BUILD SUCCESSFUL, `build/libs/git4mc-0.3.0.jar` rebuilt). Growth path: 219/26 (task 29) → 271/32 (task 30) → 295/35 (task 38) → 305/36 (task 40) → 410/45 (tasks 43–53: the container ignore menu + move-out, anvil prompt state machine, entity presets (store/snapshot filter/command/GUI), the inline commit `|` parser, the canonical-CLI consolidation, the `git4mc:workspace` biome pinning, and their regression suites) → 450/47 (task 35: the configurable foundation/base — core persistence + world geometry, the command/GUI configuration UX, and the no-platform sentinel + creation-flow design change; `Git4McFoundationCommandTest` and `Git4McGuiBaseConfigTest` are the new suites, with the metadata/snapshot/pool/teleport suites extended).
- **Runtime smoke (console scope, real built jar):** the 0.3.0 release jar was verified on a fresh isolated dedicated server (task 42, `/tmp/opencode/git4mc-task42`, Fabric server launcher with the plain built jar — not the dev classpath): init → select/use → status → commit → status → release → load-release → log → checkout → schematic/release export → repositories → releases, ending in a clean shutdown with zero exceptions. Disk forensics (MC 26.3 region files use 4-byte header entries) confirmed every mod write — the bedrock foundation and nothing else — stayed inside the repository's 64 × 256 × 64 pool region; the surrounding air-only chunks are vanilla chunk generation and appear identically in pre-0.3.0 saves.
- **Post-fix runtime smoke (console scope, rebuilt jar, 2027-01-01):** the rebuilt 0.3.0 jar was re-verified on a fresh isolated dedicated-server save (`/tmp/opencode/git4mc-smoke-030`, project copy + `runServer` — a fresh `run/world`, never `/workspace/git4mc/run/world`), across two sessions with a restart. Session 1 (fresh save): the canonical command surface with no `create`/`use`/`repos`/`status`/`history`/`menu`/`ignore` (the removed `status` alias is correctly rejected on the real server), the empty fresh-save state, `init`/`select`/`repositories`/`active` (dirty "uncommitted changes: build.snapshot"), `.gitignore` add/list, the entities preset cycle (none → items → items "already" → all), an inline `commit <subject> | <description>` storing subject + blank line + description (verified via `git log --format`) with the console/server author, the green HEAD-marker `log`, and `delete confirm` of a second repository removing both its ignore rule and its preset row. Session 2 (restart): the `all` preset and the `stone` ignore rule persist and `active` reports the clean "nothing to commit". Both sessions ended with "git4mc service stopped" and zero Exception/ERROR lines.
- **0.2.0 → 0.3.0 save compatibility (empirical):** a save created with the v0.2.0 jar (repository `compatrepo`, one commit) was reloaded, listed, status-checked, logged, and committed on top of with the 0.3.0 jar on an isolated dedicated server (`/tmp/opencode/git4mc-compat`), with no errors and intact history. The published 0.2.0 boundary stands: pre-0.2.0 shared-workspace saves remain unsupported (no migration, no silent fallback).
- **Task 35 foundation work: unit-verified + console runtime-smoke-verified** — the console-runnable foundation commands, the `none` no-platform token, and the persisted base configuration were runtime-smoke-verified on a fresh isolated dedicated server (console scope, two sessions across a restart, no git4mc-related exceptions). The player-only bare setter forms, the anvil creation chain, and the Base configuration menus remain statically reviewed; the client-dependent foundation surface joins the pending real-client verification list below.
- **Client-dependent behavior: statically reviewed or unit-tested only.** No real Minecraft client exists in this environment, so the following have never been runtime-verified and remain pending real-client verification (task 41 is the release gate): chest GUI clicks, pagination, and Back controls; consumption of non-primary container clicks; bare `/git4mc` and `/g4m` menu opening; prompt flows — since task 49 the single-line prompts (repository name, commit subject, release name, ignore add/remove IDs) open a server-side anvil GUI (take the result to submit, close without taking to cancel, an empty-name take submits the empty optional value), while chat prompts remain for the multiline commit description, `none` release notes, delete confirmation, `-`/`cancel`, and disconnect behavior; the six-block palette; the repository icon set and list rendering (task 44 removed the reset button); the `.gitignore` container menu with its move-out gesture and the entity-preset cycling control; the task 35 foundation surface — the bare `foundation` anvil prompts, the Base configuration sub-menu with its **No platform** item, and the repository creation chain; the release-firework tooltip fix and the `DELETE REPOSITORY` TNT button styling; `/git4mc block` placing beneath the player; teleportation and player return during destructive operations; pool-dimension sky/clock rendering and dimension-change visuals; actual player teleportation into and out of pool dimensions. Entity-only restore with a full rider tree was verified at runtime via console-summoned entities (task 12).

Runtime gotchas worth knowing before re-running a smoke:

- A checkout whose live `build.snapshot` conflicts with the target revision is refused by JGit's conflict guard (`Checkout conflict with files: …`). This is the designed dirty-checkout guard, not a bug; commit or otherwise resolve the conflict first.
- Block checks under `execute in git4mc:workspace` silently no-op until the region chunks are force-loaded (the same applies to pool dimensions).
- Before task 36, live `build.snapshot` recapture could drift across restarts because entity NBT carries volatile per-tick state; task 36 normalizes those keys at capture, so repeated captures of an unchanged world are byte-identical and a dirty `status` is now a real signal.
- MC 26.3 Anvil region headers use 4-byte entries (`[offset:3][sectors:1]`, 2048 slots per 8 KiB header), not the standard 8-byte layout; external region-parsing tooling must match (the mod itself never parses region files).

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
