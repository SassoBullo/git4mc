# 28 — Player select and teleport

**Status:** Complete (2026-12-29) — per-player `selectAndTeleport`/`teleportToDefaultDestination` service API on `WorkspaceManager`/`Git4McService` over the task 26 dimension pool and task 27 selection store; 21 focused tests added; full suite green (24 suites / 209 tests / 0 failures). Command/GUI routing remains task 29.

## Goal

Add per-player repository selection and teleport service behavior before wiring commands and GUIs. Selecting a repository must affect only the requesting player, and a player with no selection must have a defined overworld/display destination.

## Primary files

- `src/main/java/com/sassobullo/git4mc/workspace/WorkspaceManager.java`
- `src/main/java/com/sassobullo/git4mc/Git4McService.java`
- `src/main/java/com/sassobullo/git4mc/workspace/DimensionMetadata.java`
- `src/main/java/com/sassobullo/git4mc/workspace/PlayerRepositorySelection.java`
- Focused tests

## Work

- Add a per-player select/teleport API using `DimensionMetadata` pool assignments and a safe spawn in the repository's persistent dimension.
- Selecting a repository sets only that player UUID's selection and teleports only that player. Preserve the existing safe initialization/foundation behavior without erasing an existing build.
- Add the no-selection destination behavior for the overworld/display dimension and handle missing assignments, missing levels, or unsafe destinations without leaving selection and location inconsistent.
- Keep the server-global `activeRepository` path for console compatibility until task 29; do not change command or GUI routing in this task.

## Acceptance criteria

- Selecting repository A for player 1 does not change player 2's selection or teleport player 2.
- The teleport destination dimension and safe position match the repository's metadata and current workspace state.
- No-selection, missing-level, missing-assignment, and unsafe-destination cases have tested, explicit behavior.
- Focused tests and the full Gradle test suite pass; command/GUI routing remains for task 29.

## Handoff notes

- **Status:** Complete (2026-12-29). Changed only the service API and tests: `WorkspaceManager` (new per-player API + constructor overload), `Git4McService` (metadata wiring + pass-throughs), new pure record `workspace/PoolDestination`, and the two new test classes. The legacy `activeRepository` path, `teleportToWorkspace(ServerPlayer, String)`, command/GUI routing, snapshot semantics, the `DimensionMetadata` storage format, and all shipped resources are untouched; the pool path never reads the legacy slot-based `workspace-layout.tsv`.
- **API signatures (task 29 entry points):**
  - `WorkspaceManager.selectAndTeleport(ServerPlayer player, String repository)` — validates the name, opens (never creates) the repository, assigns pool metadata on first use, resolves/validates/initializes the pool region, force-loads chunks, teleports to the deterministic centre-preferred safe spawn via `player.teleportTo(...)`, and only then writes the selection.
  - `WorkspaceManager.teleportToDefaultDestination(ServerPlayer player)` — the defined no-selection destination: border-adjusted overworld respawn (the same fallback as legacy player relocation, via the existing `overworldRespawn()`), centred, `resetFallDistance()`, selection cleared.
  - `WorkspaceManager.poolLevel(Identifier dimensionId)` — resolves one pool level by metadata identifier; explicit `IllegalStateException` when the data-pack dimension is missing.
  - New constructor `WorkspaceManager(MinecraftServer, RepoManager, DimensionMetadata)`; the legacy constructors are kept and the per-player API fails explicitly (`IllegalStateException`, "requires dimension metadata") when constructed without a store. `Git4McService` wires `DimensionMetadata.forStateDirectory(stateDirectory)` before constructing the manager and exposes `selectAndTeleport(ServerPlayer, String)` / `teleportToDefaultDestination(ServerPlayer)` pass-throughs. The constructor wiring itself is covered by the three existing `Git4McService` test suites (SchematicExportServiceTest, ReleaseLoadTransactionTest, AtomicWritePolicyTest), all green.
  - `PoolDestination(String repository, int poolIndex, Identifier dimensionId, DimensionMetadata.Bounds bounds, boolean initializeNeeded)` with `forEntry(Entry, boolean)`, `preferredSpawn()`, and `region()` — world/server/file-free decision record; the pool index occupies the legacy `Region` slot field so `contains`/`max`/`spawn` apply unchanged.
- **Consistency rule (selection vs. location):** the runtime selection is written **only after a successful teleport**. Every failure path (invalid inputs, non-server thread, missing level, failed assignment, unsafe destination, refused initialization, teleport rejection) leaves selection and location exactly as they were. On a first-use failure where no foundation landed, the refused assignment is rolled back with `metadata.clear(repository)` (mirrors the legacy release rollback); once the foundation landed it is never released, because a cleared assignment would make the next first-use attempt refuse the region as "not empty". On success the explicit `select` is the final word after task 27's `AFTER_PLAYER_CHANGE_LEVEL` sync (which re-resolves the selection from the destination dimension inside the teleport call); `teleportToDefaultDestination` clears after a successful teleport, agreeing with the sync's overworld resolution, and leaves the selection untouched on failure.
- **Initialization semantics (legacy safe behavior preserved):** bedrock foundation at the bounds origin level, never clearing blocks or entities; a complete foundation is never rewritten (idempotent re-select); first use requires the whole region empty (exact-vanilla-air check + no entities + no block entities) and refuses to initialize over somebody else's build; a pre-existing assignment whose foundation level holds foreign blocks is refused rather than overwritten.
- **Lookup/chunk findings:** pool levels are resolved exactly like the legacy dimension — `server.getLevel(ResourceKey.create(Registries.DIMENSION, dimensionId))` — and exist eagerly since task 26, so a null lookup means the data-pack dimension is missing or failed to load. `BuildSnapshot.loadRegionChunks(level, origin, size)` must run before any block check (the known gotcha: block reads silently no-op or lie on unloaded chunks); the select path loads before the foundation check, the safe-spawn scan, and the emptiness scan. `isFaceSturdy` was audited in the 26.3 jar (`SupportType.FULL.isSupporting` → `Block.isFaceFull(getBlockSupportShape)`): pure geometry, no world reads, so bedrock foundations satisfy the safe-spawn check deterministically. The resident player's own tickets keep destination chunks loaded after the teleport, exactly like the legacy path.
- **Tests:** new `PoolDestinationTest` (5 pure tests) and `PlayerSelectTeleportTest` (16 tests: player isolation, metadata-bound destinations, first-use persistence + idempotent re-select, missing level/pool full/corrupt state/unsafe destination/refused initialization/foreign foundation blocks, thread + input validation, missing-store failure, the no-selection destination, and the four-part selection-vs-teleport consistency rule). Totals: before 22 suites / 188 tests → after **24 suites / 209 tests / 0 failures / 0 errors**; `./gradlew test` green.
- **Test-mock gotcha (worth remembering):** plain Mockito mocks retain one stack-trace `LocationImpl` per invocation, and the first-use 64 × 256 × 64 emptiness scan performs ~2M block reads — enough to exhaust the test heap (OOM, empirically verified; 1M plain-mock calls already OOM). Pool-level mocks must use `mock(ServerLevel.class, withSettings().stubOnly())` (verified: 1M stubOnly calls ≈ 6 s, no OOM); stub-only mocks record no invocations, so world writes are tracked with explicit counters instead of `verify` on the level mocks, and only the dedicated first-use test pays for the full scan (the isolation/consistency cases use small pre-assigned bounds via a v2 metadata state row).
- **Verification scope:** no new isolated-server smoke was run for this task (none required by the assignment; the service constructor path is unit-covered as noted above). **Live player teleport is unverified**: no real Minecraft client exists in this environment, so client-scope teleport rendering, respawn packets, and sky on pool dimensions remain pending real-client verification; the teleport itself uses the same proven `ServerPlayer.teleportTo` path as the legacy relocation (task 25/27 static audit).
- **Dependency:** task 26 provides the pool dimensions, task 27 the selection store; task 29 wires commands/GUIs to the new API.
- **Remaining risk:** workspace initialization and safe-spawn behavior on real pool dimensions still need an in-game verification pass; if a future release changes `teleportTo` or dimension registration semantics, the pool lookup would need re-auditing.
