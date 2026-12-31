# 33 — Checkout leaves stale entities and drops replaced blocks as entities

**Status:** Complete (2026-12-31) — source: GitHub issue #5 "checkout bug".

## Source (GitHub issue #5)

> Se torni ad un commit vecchio lascia le entità vecchie es redstone
>
> Quando viene ricaricato un commit diverso da quello esistente ed i blocchi vengono rimpiazzati (es. concreto viene rimpiazzata la redstone) certi blocchi cadono come entità

When returning to an old commit it leaves the old entities (e.g. redstone). When a commit different from the existing one is reloaded and blocks are replaced (e.g. concrete replacing redstone), certain blocks fall as entities.

## Goal

Fix checkout/restore so that (a) no stale entities remain from the previous state, and (b) block replacement during restore does not spawn unintended item or falling-block entities.

## Current behavior

- Checkout path: `Git4McService.checkoutRepository` → `CheckoutTransaction.run(previousWorld, data -> workspaces.restoreRegion(repo, data), postCheckout -> repositories.checkout(...))`.
- `WorkspaceManager.restoreRegion` → `BuildSnapshot.restore(level, region, data)`, which calls `clearRegion` then `place`.
- `clearRegion` discards non-player entities inside `bounds(origin, size)` (`AABB.encapsulatingFullBlocks(origin, origin.offset(size-1))`) and sets every non-vanilla-air block to AIR with `UPDATE_ALL`.

## Symptoms to reproduce

1. **Stale entities remain** after checkout (e.g. redstone-related item/falling entities). Candidate causes: the region AABB (`bounds`/`getEntities`) misses entities whose bounding box intersects but whose position is outside, entity discard is incomplete, or `place` re-introduces entities that should not be there.
2. **Blocks fall as entities** when replaced (e.g. concrete over redstone). Candidate causes: gravity blocks (sand, gravel, concrete powder, anvil, dragon egg, …) becoming `FallingBlockEntity`, or blocks dropping items, during the clear/place sequence or world physics.

## Primary files

- `src/main/java/com/sassobullo/git4mc/workspace/BuildSnapshot.java` (`restore`, `clearRegion`, `place`, `bounds`, entity capture/discard, gravity handling)
- `src/main/java/com/sassobullo/git4mc/workspace/WorkspaceManager.java` (`restoreRegion`, `withPlayersRelocated`)
- `src/main/java/com/sassobullo/git4mc/repo/CheckoutTransaction.java`
- Focused tests under `src/test/`

## Work

- Reproduce both symptoms on a fresh isolated save (per `AGENTS.md`, under `/tmp/opencode/`; never reuse `/workspace/git4mc/run/world`).
- Diagnose whether stale entities come from AABB coverage, incomplete discard, or re-placement; fix so the region ends with exactly the restored state's entities.
- Diagnose whether falling/dropping entities come from gravity blocks or physics during `clearRegion`/`place`; suppress drops/falling-block spawning for the duration of a restore (and restore normal behavior afterward).
- Preserve existing restore guarantees: player safety, cross-boundary entity-tree refusal, and in-memory backup rollback.
- Add regression tests (unit where feasible) and document the runtime reproduction.

## Acceptance criteria

- Checking out a different commit leaves no entities from the previous state inside the region.
- Block replacement during checkout/restore does not spawn item or falling-block entities.
- Player-safety, cross-boundary, and rollback guarantees are unchanged.
- Runtime reproduction is documented on an isolated fresh save; focused tests plus the full Gradle suite pass.

## Handoff notes

Completed 2026-12-31 (GitHub issue #5: checkout leaves stale entities and replaced blocks drop as entities).

### Pre-fix runtime reproduction (evidence)

Isolated server `/tmp/opencode/git4mc-task33-before` (port 25598, fresh save under `/tmp/opencode/`, never `run/world`), legacy shared-dimension path via plain `git4mc init repro33` / `select repro33` (pool-assigned repositories refuse content operations, per task 29). Repository `repro33` → origin (25088, 0, 14592), 64 × 256 × 64, dimension `git4mc:workspace`; the 16 covering chunks force-loaded (`forceload add 25088 14592 25151 14655`, logged as chunks [1568, 912]–[1571, 915]).

- State A (commit `322c0bfc89c2`): stone at (25090, 64, 14594), (25091, 64, 14594), (25093, 64, 14594); `redstone_wire` at (25090, 65, 14594), (25091, 65, 14594); sand at (25093, 65, 14594). Verified with six `execute in git4mc:workspace if block … run say HIT …` probes.
- State B (commit `586038f3cad3`, on `master`): `white_concrete` at (25090, 65, 14594) and (25091, 65, 14594); air at (25093, 65, 14594) (`AIR_CONFIRMED`).
- Probe positive control: a summoned armor stand was seen by the entity probe (`[Armor Stand] ENTITY_NEAR`), proving `execute in git4mc:workspace positioned 25091 65 14594 as @e[distance=..64] run say ENTITY_NEAR` observes the region.
- Checkout A → B (the bug trigger): the same probe reported **two `[Redstone Dust] ENTITY_NEAR`**; `data get entity` showed `Item.id = "minecraft:redstone"` for both, at (25090.614, 65.519, 14594.377) and (25091.462, 65.386, 14594.599) — exactly above the two wires State A held. Final block probes confirmed State B, so the debris persisted alongside the correct blocks. Checkout B → A was clean (wires need no support change when placed).

### Root cause (confirmed via vanilla 26.3 bytecode, dumps under `/tmp/opencode/mc/`)

The region's entity discard runs **before** the block writes, but the writes themselves spawn entities as synchronous vanilla side effects:

- `Level.setBlock` with `UPDATE_NEIGHBORS` (the clear and `placeInWorld` writes use `UPDATE_ALL` = 3) → `updateNeighborsAt` → neighbor `RedstoneWireBlock.neighborChanged` → the wire's `canSurvive` fails once its support block is gone → `dropResources` (drops a `minecraft:redstone` item) + `removeBlock`, all inside the restore's own block-write loop. One drop per replaced wire — matching the two observed items.
- Deferring the updates does not help: `affectNeighborsAfterRemoval` defaults to a no-op, and `UPDATE_SUPPRESS_DROPS` (32) is not consumed by the `neighborChanged` path, so flag-based drop suppression was rejected.
- Gravity blocks behave the same way: removing a support spawns a `FallingBlock` entity (which lands via `FallingBlock.onPlace`), another post-discard spawn.

### Fix (`BuildSnapshot.java` only)

Post-write sweep instead of suppression — the operation's own side-effect debris is discarded once the destination state is in place:

- New `discardSideEffectEntities(level, origin, size, expectedUuids)`: copies the non-player `getEntities(bounds)` result (removal mutates the lookup mid-iteration), skips already-removed entities and the expected UUIDs, discards the rest. Players are never touched.
- `clearRegion` sweeps with an empty expected set after its writes: the clear contract is "no non-player entity remains".
- `restore` sweeps after `place` with `expectedEntityUuids` = the snapshot's declared UUIDs **plus the UUIDs the insertion actually registered**. The refinement is required, not cosmetic: snapshot entity NBT without an explicit `UUID` draws a fresh random UUID on every `loadEntityRecursive` call, so the validation load's UUIDs differ from the inserted ones — the existing test `entityOnlyRestoreInsertsEntitiesWithoutBlockPlacement` caught the sweep discarding its own freshly inserted entity (surfacing as a `LivingEntity.onRemoval` waypoint NPE on the mocked level). `place` therefore gained a mutable output-set parameter and records each inserted tree member's UUID after the per-member verification.
- Rollback path: `validateBackupEntities` now returns the backup's root+passenger UUID set; `rollbackExpectedUuids` seeds from it and gains the rollback insertion's UUIDs the same way, then sweeps — a failed restore also ends debris-free.
- Safety argument: clear, placement, sweep, and rollback all run synchronously on the server thread inside one command execution — no tick elapses between the writes and the sweep, so the only entities that can appear are the operation's own side effects and its deliberate placements; nothing foreign can drift in or out.
- Preserved guarantees: player-safety check before the first clear write (players excluded from the sweep), cross-boundary ride-tree refusal (`validateDiscardedEntityTrees`, before any write), and the in-memory backup rollback (`CheckoutTransaction`/`restoreWorkspace` untouched).

### Tests

Harness (`RestoreTestWorld`): new `onBlockWrite` hook fires after each successful block write to emulate vanilla side-effect spawns; a successful entity insertion now registers the whole tree in `liveEntities`, exactly like a real level, so post-write sweeps observe it. Debris uses `ItemEntity` (public `(Level, x, y, z, ItemStack)` constructor; `LivingEntity.onRemoval` NPEs on the mocked level via waypoints) with `bindItemComponents(Items.REDSTONE)` before stack construction.

- `clearRegionSweepsSideEffectEntitiesSpawnedByBlockWrites`: an air write which removes a support spawns item debris via the hook; the clear sweeps it and leaves exact vanilla air.
- `restoreSweepsSideEffectDebrisAndKeepsSnapshotEntities`: the snapshot's zombie (explicit UUID) survives the post-restore sweep with its UUID intact; debris spawned by the placement write is discarded.
- `rollbackSweepKeepsBackupEntitiesAndDiscardsSideEffectDebris`: a rejected placement write fails the post-placement verification; the rollback re-places the backup zombie (survives) and sweeps the debris its dirt write spawned.
- Focused: `./gradlew test --tests 'com.sassobullo.git4mc.workspace.BuildSnapshotTest'` → 57 tests, 0 failures (was 54 at baseline; all pre-existing tests keep passing, including the UUID-mismatch one that drove the `place` refinement).
- Full: `./gradlew test` → **32 suites / 274 tests, 0 failures, 0 errors** (baseline 32 / 271; +3 new `BuildSnapshotTest` tests).

### Post-fix runtime verification (evidence)

Isolated server `/tmp/opencode/git4mc-task33-after` (port 25599, fresh save, final code compiled and started 11:52), same repository name/coordinates and the same force-loaded chunk range. State A rebuilt and committed as `85ad22541d23` (six HIT probes), State B as `a07377096365` (two concrete HITs + `AIR_CONFIRMED`).

- Positive controls re-run first: the probe saw a summoned armor stand **and** a real summoned `minecraft:item` entity (`[Redstone Dust] ENTITY_NEAR` — the exact debris type), and saw nothing after the kill. The item summon needs the capital-`Item` tag (`{Item:{id:"minecraft:redstone"}}`, verified against `ItemEntity`'s `ItemStack.CODEC` read of `"Item"` via javap).
- Checkout B → A (`85ad22541d23`): clean — wires and sand back (three HITs), zero entity-probe output.
- Checkout A → B (`a07377096365`) — the exact pre-fix bug trigger: **zero** entity-probe output five seconds later and again after 30+ more seconds; a wide probe (`positioned 25088 65 14592 as @e[distance=..128]`) also saw nothing; `FINAL_B1`/`FINAL_B2`/`FINAL_AIR` plus the three y64 stones confirm State B exactly; explicit `NO_STALE_WIRE_90`/`NO_STALE_WIRE_91` confirm no wire leftovers. The log shows no ERROR/Exception during either checkout.
- Contrast: the identical A → B checkout on the pre-fix server left the two `minecraft:redstone` item entities documented above.

### Files touched

- `src/main/java/com/sassobullo/git4mc/workspace/BuildSnapshot.java` (sweep + expected-UUID plumbing)
- `src/test/java/com/sassobullo/git4mc/workspace/BuildSnapshotTest.java` (3 new tests + harness)
- `tasks/33-checkout-entity-bug.md`, `tasks/README.md`

### Remaining risk

- Verification is server-side only (command probes and log lines). A client sitting in the workspace dimension would have rendered the debris pre-fix; the server is authoritative for entity presence/removal, but no client-render check was performed.
- The runtime repro exercised the legacy shared-dimension path (plain `init`/`select`); pool-assigned repositories refuse content operations (task 29 guard), so the pool path could not be reproduced at runtime. The fix lives entirely in `BuildSnapshot`, which every routing path shares.
- The sweep discards every non-player entity intersecting the region that the operation did not deliberately place. Within one synchronous server-thread operation that set is exactly the side-effect debris plus the placements (argued above); if a future change ever lets the clear/place yield to the tick loop mid-operation, this assumption would need revisiting.