# 02 — Block-entity capture and restore

**Status:** Complete

## Goal

Make block-entity capture and restoration lossless and consistent with Minecraft's registration rules.

## Primary files

- `src/main/java/com/sassobullo/git4mc/workspace/BuildSnapshot.java`
- `src/test/java/com/sassobullo/git4mc/workspace/BuildSnapshotTest.java`

## Work

- Reconcile `addAirBlockEntities` with `validateBlockEntityRecords` and `restoreBlockEntities`. Vanilla cannot register an ordinary block entity on air; either fail capture explicitly with a clear error or implement a separately validated registration strategy. Do not emit a snapshot that every restore rejects.
- Preflight incoming and backup block-entity records before clearing the destination, including palette states that cannot host the serialized entity.
- Avoid loading the same NBT twice. Vanilla placement may already load it; alternatively strip NBT during placement and perform exactly one verified custom load.
- If replacing or reloading an existing block entity, verify the registered object and handle type mismatches without leaving a stale entity.

## Acceptance criteria

- Normal block entities survive capture/restore with their data intact.
- Unsupported air/block-entity combinations fail before data loss with an actionable error.
- No block-entity payload is silently dropped or loaded twice.
- Tests cover valid, invalid, and backup-preflight cases.

## Handoff notes

- Review the actual Minecraft 26.3 `LevelChunk.setBlockEntity` behavior before choosing a registration strategy.
- 2026-12-29: previous agent cancelled mid-work. Already in the tree: capture no longer calls `addAirBlockEntities` (removed); instead `validateCapturableBlockEntities` fails capture with an actionable error when a block entity sits on a state that cannot host it (`!state.hasBlockEntity()`), keeping the contradiction resolved. Remaining: regression tests (valid BE round trip, capture-failure case, backup preflight) and a restore-side consistency check.
- 2026-12-29: task completed. Vanilla 26.3 bytecode audit (StructureTemplate/LevelChunk/BlockEntity/BlockEntityType): capture serializes BE NBT via `saveWithId`; `placeInWorld` applies each record's NBT exactly once via `loadWithComponents` on the entity `LevelChunk.setBlockState` auto-creates; `BlockEntity.loadStatic` returns null (not throw) for invalid payloads; `LevelChunk.setBlockEntity` can silently refuse registration.
  - `BuildSnapshot.java` (BE paths only): capture now also rejects an entity whose `getType()` is not valid for its landed state (not just `!state.hasBlockEntity()`), so capture never emits a record restore would reject; `restoreBlockEntities` rewritten to single-load semantics — when the registered entity's type matches the payload type and is valid for the placed state, it verifies registration identity and does not reload (vanilla already loaded it once), otherwise it performs exactly one `loadStatic` load (validated before the stale entity is removed), removes a stale entity before registering, and verifies registration afterwards; added `payloadBlockEntityType` (resolves the payload type from the `id` string via `BuiltInRegistries.BLOCK_ENTITY_TYPE` without loading). `validateBlockEntityRecords` preflight stays ahead of all destructive work for incoming snapshots and backup.
  - `BuildSnapshotTest.java`: `RestoreTestWorld` gained an `autoCreateBlockEntities` mode emulating the `LevelChunk.setBlockState` entity lifecycle (spies created entities so `loadWithComponents` call counts are observable); added `bindItemComponents` — unit tests never bake data components, so item holders must be bound (with `MAX_STACK_SIZE=64`) before `ItemStack` construction/`Container.setItem`, else "Components not bound yet" NPEs and counts clamp to 1.
  - New tests (all passing): `chestRoundTripRetainsContentsWhenVanillaPlacementLoadedThePayload` (vanilla path loads the payload exactly once — `verify(times(1)).loadWithComponents`), `chestRoundTripRetainsContentsWhenRestorePerformsTheSingleLoad` (custom-load fallback retains contents), `captureRejectsBlockEntityOnStateThatCannotHostIt`, `captureRejectsBlockEntityWhoseTypeIsInvalidForItsState`, `malformedBlockEntityPayloadIsRejectedBeforeAnyDestinationWrite`, `restoreRefusesDestinationContainingUnhostableBlockEntity`, `backupWithUnsaveableBlockEntityIsRejectedBeforeAnyDestinationWrite` — the backup-preflight case IS simulatable with mocks: a spy BE whose `saveWithId` writes no id yields a backup record the preflight rejects ("backup ... incompatible block entity") before any destination write.
  - Verification: `./gradlew test --tests 'com.sassobullo.git4mc.workspace.BuildSnapshotTest'` → 29 tests, 0 failures; full `./gradlew test` → 90 tests, 0 failures, 0 errors (baseline 78 plus this task's 7 plus concurrent-agent additions).
  - Remaining risk: the "vanilla loaded it once" branch is only exercised against the mocked lifecycle emulation, not a real chunk; a runtime smoke test on a live server (fresh save under /tmp/opencode/) is still advisable before release. `BlockEntity.TYPE_CODEC` is private, so payload type resolution relies on the registry `id` lookup — an unknown id falls through to the custom-load path where `loadStatic` rejects it.
