# 40 — Wire workspace content to pool dimensions

**Status:** Complete (2026-12-31) — 0.3.0 prerequisite (ROADMAP order 6). This is the missing implementation task; it is not task 35 or any of the ROADMAP “Later” geometry/environment/showroom items.

## Goal

Make every live workspace content operation for a pool-assigned repository use that repository's assigned `DimensionMetadata.Entry` — its exact pool dimension and bounds — and retire the task-29 guard without ever reading or writing the legacy shared workspace for that repository.

## Current behavior and constraints

- Tasks 25–29 shipped the 64 pool dimensions, metadata assignment, selection/teleport, and routing, but task 29 deliberately guards content operations instead of implementing them for pool targets.
- `WorkspaceManager.captureRegion`, `restoreWorkspace`, `restoreRegion`, `resetWorkspace`, and `placeBlockBeneath` call `requireContentOperationsSupported`; after the guard they still use `existingRegion` and/or `workspaceLevel()`, which are legacy shared-dimension paths.
- `Git4McService.status`, `checkoutRepository`, `loadRelease`, and live `exportSchematic` reach those guarded methods. In particular, `status` currently recaptures only when `layout().isAssigned(repository)` is true, so a pool-only assignment can be skipped even after the guard is removed.
- `BuildSnapshot.capture(Level, WorkspaceLayout.Region, ...)` and `WorkspaceLayout.validateRegion` enforce the legacy `git4mc:workspace` dimension. Pool support must generalize region validation without weakening the existing dimension, Y-range, world-border, or server-thread checks.
- Repository initialization and player selection currently have different assignment paths: `initializeWorkspace` uses the legacy layout, while `selectAndTeleport` assigns `DimensionMetadata`. The implementation must define how a repository with both assignments is handled; it must not silently split one build between dimensions.
- Existing guarantees that must survive the rewiring: capture-only block-ignore filtering, entity normalization and debris sweeps, player relocation/safety, atomic snapshot writes, checkout/release rollback, exact-tag release reads, and the task-38 deletion behavior.
- The 0.2.0 release's incompatibility with old shared-workspace saves remains a published compatibility boundary. Do not migrate, copy, erase, or silently reinterpret old saves in this task. The 0.3.0 compatibility statement must be based on verification in task 42, not assumed here.

## Work

1. Introduce one repository destination resolver that returns the actual `ServerLevel` and region for a repository. A present metadata assignment must select its pool dimension and bounds; use the legacy layout only for an explicitly supported legacy-only repository. Missing levels, inconsistent assignments, and invalid bounds must fail explicitly.
2. Wire capture, restore, reset, block placement, status recapture, checkout, release loading, and live workspace export through that resolver. Keep committed-ref and exact-release exports reading their stored Git snapshots; they do not need a live level.
3. Generalize snapshot/region validation for the resolved level while preserving the existing safety checks. Ensure block-ignore capture, entity capture/restore, player relocation, and rollback all operate on the same pool level and bounds.
4. Reconcile initialization and assignment so a new repository cannot accidentally create a legacy build and a separate pool build. Preserve the documented legacy-only behavior where it is still supported, and record any deliberate behavior change in the wiki and release notes.
5. Audit dimension-sensitive helpers such as `isInWorkspace` and `regionAt`, plus command/GUI routing, so placement and repository context cannot use a legacy region for a pool-assigned repository.
6. Remove or replace the task-29 guard and update its tests/messages. Do not remove or bypass the other safety guards.
7. Add focused tests for pool capture/commit, clean status, checkout, release load, live export, reset, and block placement; cross-repository isolation; missing-level/invalid-bounds failures; legacy-only behavior; and transactional rollback. Run the full Gradle suite and a fresh isolated-server smoke test under `/tmp/opencode/` (never `/workspace/git4mc/run/world`).
8. Update `wiki/architecture.md`, `wiki/commands.md`, `wiki/gui.md`, and `wiki/agent-guide.md` where behavior changes. Leave real-client verification to task 41.

## Primary files

- `src/main/java/com/sassobullo/git4mc/workspace/WorkspaceManager.java`
- `src/main/java/com/sassobullo/git4mc/workspace/WorkspaceLayout.java`
- `src/main/java/com/sassobullo/git4mc/workspace/BuildSnapshot.java`
- `src/main/java/com/sassobullo/git4mc/workspace/DimensionMetadata.java`
- `src/main/java/com/sassobullo/git4mc/workspace/PoolDestination.java`
- `src/main/java/com/sassobullo/git4mc/Git4McService.java`
- `src/main/java/com/sassobullo/git4mc/Git4McCommands.java`
- `src/main/java/com/sassobullo/git4mc/Git4McGui.java`
- Focused tests under `src/test/java/com/sassobullo/git4mc/`
- `wiki/architecture.md`, `wiki/commands.md`, `wiki/gui.md`, `wiki/agent-guide.md`

## Acceptance criteria

- For every pool-assigned repository, all live content operations target the exact dimension and bounds in `DimensionMetadata`; none read or write the legacy shared region.
- Capture/commit produces a clean status after an unchanged recapture; checkout and release load restore the correct pool world; live schematic export contains the pool build; committed-ref and release exports retain their exact Git semantics.
- Block placement works only in the repository's pool dimension and inside its bounds, and player selection/location invariants remain intact.
- Initialization and mixed legacy/pool assignments have explicit, tested behavior with no silent data loss or cross-dimension writes. No old-save migration is performed without a separate approved task.
- Existing safety, ignore-filter, entity, deletion, atomic-write, and rollback guarantees remain green.
- Focused tests, the full Gradle suite, and the isolated fresh-save smoke test pass; remaining client-dependent verification is explicitly delegated to task 41.

## Handoff notes

Implemented 2026-12-31 on top of the uncommitted task 25–39 tree (HEAD `904270b`); everything below remains uncommitted per the task-15 publication contract.

### Destination and assignment decisions

- **One resolver, one destination.** New `workspace/WorkspaceDestination` record `(ServerLevel level, Region region, PoolDestination pool)` with `legacy()`/`pool()` factories and a `poolAssigned()` discriminator; capture/restore are dimension-agnostic over it. `WorkspaceManager.resolveDestination` is the single entry point: a present `DimensionMetadata` assignment is authoritative and resolves the pool level plus the metadata bounds; only a repository without any metadata assignment takes the legacy `WorkspaceLayout` region. Missing levels, invalid bounds, and inconsistent assignments fail explicitly — there is no silent legacy fallback. All safety validation (server-thread rule, level existence, bounds sanity) runs inside `resolveDestination` before a destination is ever handed out.
- **No legacy writes for pool repositories.** Every live content operation — `captureRegion`, `restoreWorkspace`/`restoreInto`, `restoreRegion`, `resetWorkspace`, `placeBlockBeneath`, `teleportToWorkspace`, `isInWorkspace`, `regionAt`, status recapture, checkout, release load, live export — routes through the resolved destination. The pool path uses the `BuildSnapshot` origin/size overloads; the legacy path keeps its region overloads. A pool-assigned repository never reads or writes the legacy shared region, and never reads or writes the legacy slot-assignment file.
- **Initialization/assignment reconciliation (conservative choice).** With a metadata store present, the pool is the only assignment path for a new or unassigned repository in `initializeWorkspace`/`selectWorkspace` (`initializeOrAssignRepository`/`initializePoolRepository`), so a repository cannot end up with a legacy build and a separate pool build. A first-use pool assignment that fails before any foundation is laid rolls back with `metadata.clear` (no orphan assignment). The 2-argument legacy constructor (no metadata store) and repositories that already carry a legacy-only assignment keep the documented legacy behavior; the mixed case is an explicit error, never a split build.
- **`Git4McService.status` recapture fix.** Status now recaptures whenever the repository has a resolvable destination (pool assignment included), not only when `layout().isAssigned(repository)` — the old condition could skip a pool-only assignment even after the guard was removed.
- **Guard retired.** `requireContentOperationsSupported` and its messages are gone; `WorkspaceContentGuardTest` was deleted and replaced by pool-aware tests. No other safety guard was touched: capture-only ignore filtering, entity normalization/debris sweeps, player relocation/safety, exact-tag reads, atomic writes, transactional rollback, and the task-38 delete order are unchanged and still green.
- **Platform fix — pool dimension `features: false`.** The MC 26.3 `the_void` biome carries the hardcoded `minecraft:void_start_platform` feature, which places a 16×16 stone slab in every generated pool dimension's origin chunk and would contaminate builds, snapshots, and exports. All 64 pool dimension JSONs now set `"features": false`; the legacy `workspace.json` deliberately keeps its historical settings (its slot-0 origin quirk is pre-existing and out of scope). `DimensionPoolResourcesTest` was updated to pin the task-40 divergence instead of weakening drift prevention.
- **Wiki scope decision.** Only the four task-listed wiki files were updated (`commands.md`, `gui.md`, `architecture.md`, `agent-guide.md`). `wiki/changelog.md` was deliberately left untouched: task 42 owns the version bump/changelog, and the existing 0.2.0 section is a record of an already-released version.

### Files changed

- `src/main/java/com/sassobullo/git4mc/workspace/WorkspaceDestination.java` (new)
- `src/main/java/com/sassobullo/git4mc/workspace/WorkspaceManager.java` (resolver + rewiring + assignment reconciliation)
- `src/main/java/com/sassobullo/git4mc/Git4McService.java` (status recapture condition)
- `src/main/resources/data/git4mc/dimension/workspace_00.json` … `workspace_63.json` (`features: false`)
- Tests: `workspace/WorkspacePoolContentOperationsTest.java` (new, 12 tests), `PoolWorkspaceFlowTest.java` (new, 4 tests), `workspace/DimensionPoolResourcesTest.java`, `workspace/WorkspaceManagerDeleteTest.java`, `Git4McPlayerRoutingTest.java` (updated); `workspace/WorkspaceContentGuardTest.java` (deleted)
- Wiki: `wiki/commands.md`, `wiki/gui.md`, `wiki/architecture.md`, `wiki/agent-guide.md`

### Test evidence

- `./gradlew test`: **36 suites / 305 tests / 0 failures / 0 errors** (baseline 35/295; the delta is the guard-test deletion net of the 16 new pool tests plus routing/delete updates). `./gradlew clean test jar` green; `build/libs/git4mc-0.2.0.jar` produced. Re-confirmed up-to-date green after the final documentation pass.
- `WorkspacePoolContentOperationsTest` covers: pool capture scanning only the pool region, pool restore writing the pool world and working snapshot, pool-targeted `restoreRegion`, reset relaying the foundation in the pool, placement restricted to pool dimension and bounds, missing-pool-level explicit failure without legacy fallback, invalid-bounds explicit failure, unassigned repositories keeping the legacy path, legacy-assigned repositories still using the shared region, dimension-aware `isInWorkspace`/`regionAt`, and `selectAndTeleport` laying the foundation in the pool dimension.
- `PoolWorkspaceFlowTest` covers the service-level cycles: capture/commit/status clean cycle, checkout restoring the pool world, release load restoring the pool world, and the live workspace export containing the pool build.

### Runtime smoke evidence (fresh isolated save)

Environment: `/tmp/opencode/git4mc-task40` (fresh save under `run/world`; `/workspace/git4mc/run/world` never touched). Console flow observed in `server.out.smoke1`/`server.out`:

- `init smoke40` → “Initialized repository 'smoke40' and its workspace”; metadata row `44	smoke40	0	0	0	64	256	64` (pool index 44 → `git4mc:workspace_44`); **legacy isolation verified on disk**: the shared `git4mc:workspace` dimension has no `region/` directory and no layout/slot file exists — the pool is the only assignment state.
- `status` → dirty (`build.snapshot`) → `commit` → `610e77501fa2` → `status` → “nothing to commit” (clean recapture of the pool world).
- `release v1` at `610e77501fa2`; `load-release v1` → status clean again (transactional pool restore).
- `checkout master` and `checkout 610e77501fa2` (commit-id/detached form) → “Checked out … and restored the 'smoke40' workspace”; an uncommitted edit made before checkout survived the checkout by design and was committed as `9cb532d62aea` (“preserve uncommitted edit”).
- Live workspace export, committed-ref export (`610e77501fa2`), and release export (`v1`) all produced `.nbt` files; `releases` listed `v1`.
- **Restart persistence:** after a full server stop/start, `forceload` + `execute if block` probes confirmed the bedrock foundation at (8,8), (20,20), (32,32), (40,40) in `git4mc:workspace_44`, and `git4mc status` reported “nothing to commit” — the post-restart capture matched the committed 4096-block foundation. (Earlier corner-probe silences were unloaded-chunk artifacts; `execute` on an unloaded chunk fails silently and needs `forceload` first.)
- **Disk forensics (resolved).** The pool world's region files were decoded directly. MC 26.3 region-header entries are **4 bytes** (`[offset:3][sectors:1]`; 2048 slots per 8 KiB header, standard `(z&31)*32+(x&31)` index for entries 0–1023; the header timestamp was replaced by the chunk-NBT `LastUpdate` field). Under that reader: all 16 foundation chunks (x 0..3, z 0..3 → entries 0–3/32–35/64–67/96–99) hold bedrock at y=0 — 4096 blocks, exactly the snapshot count; and all three redstone markers placed during the run persist at exact positions — (20,20) in chunk (1,1) entry 33, (40,40) in chunk (2,2) entry 66, (48,48) in chunk (3,3) entry 99. The vanilla overworld reads as a symmetric 23×23 chunk grid under the same reader, confirming the format, not mod behavior. The earlier “odd-x chunks missing / stride-16 rows” readings (`poolscan.txt`, `poolcoords.txt`) were artifacts of reading the header as 8-byte entries; the corrected readers are `/tmp/opencode/Map4.java` and `SectorDecode.java`. Evidence hierarchy used: live post-restart status + snapshot record count + committed-ref exports outrank raw region scans; per-entry chunk reads are only trustworthy after header-format validation.

### Compatibility observations

- The published 0.2.0 incompatibility boundary with old shared-workspace saves is unchanged; no migration, copy, erase, or reinterpretation was performed. The 0.3.0 compatibility statement remains a task-42 release-gate decision.
- Legacy-only behavior is preserved and tested: a repository without a metadata assignment (and a manager built without a metadata store) still uses the shared `git4mc:workspace` region with the historical semantics.

### Deviations

- The live smoke used vanilla `execute in git4mc:workspace_44 run setblock` (with `forceload`) for block-placement probes because the mod's `placeBlockBeneath` is player-only; the mod's own pool placement path is covered by unit tests. Real-client placement verification is delegated to task 41.
- The smoke world carries forensic residue: three `minecraft:redstone_block` markers at (20,20), (40,40), (48,48) in `workspace_44`, placed after the clean-status evidence was captured. The world is a disposable `/tmp/opencode` artifact and is retained as evidence.
- `wiki/changelog.md` intentionally untouched (task 42 owns it; see decisions above).

### Remaining risk

- Player-side placement, teleport, GUI prompts, and menu flows in the pool dimension are not runtime-verified (no real client in this environment) — delegated to task 41.
- The legacy `workspace.json` keeps `features: true` and its pre-existing slot-0 origin quirk; pool dimensions are clean, but the legacy dimension can still generate the void-start platform in its origin chunk. Pre-existing and out of scope.
- Any external tooling that parses MC 26.3 region files must use 4-byte header entries (see forensics above). The mod itself never parses region files — it uses the server level API — so there is no mod-side exposure.
- Version/changelog/release publication for 0.3.0 remains owned by task 42; no commit, tag, or push was made.

- Dependencies: tasks 25–30, 33, 36, and 38. Coordinate with task 35 only as a deferred whole task; do not split or partially implement task 35 here.
