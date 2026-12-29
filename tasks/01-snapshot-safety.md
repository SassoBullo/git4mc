# 01 — Snapshot placement safety

**Status:** Complete

## Goal

Finish the destructive restore path in `BuildSnapshot` so malformed input or a failed world write cannot silently leave a partial build.

## Primary files

- `src/main/java/com/sassobullo/git4mc/workspace/BuildSnapshot.java`
- `src/test/java/com/sassobullo/git4mc/workspace/BuildSnapshotTest.java`

## Work

- Keep compressed-NBT, dimension, palette, entity, and block-entity validation ahead of the first clear/place operation.
- Check the boolean result of every clear and block write. Do not rely only on `StructureTemplate.placeInWorld` returning `true`, because individual placements can fail while the aggregate result succeeds.
- Verify serialized block records after placement, including records without block-entity NBT, and throw so the existing rollback path runs.
- Preserve the in-memory backup and suppressed rollback failure behavior. Do not replace best-effort rollback with a silently successful partial restore.
- Coordinate with tasks 02–06 when changing palette, block-entity, air, or entity handling.

## Acceptance criteria

- Invalid input is rejected before the destination is cleared.
- A failed block write is detected and triggers rollback.
- Rollback failures remain visible as suppressed exceptions.
- Focused tests cover the new failure paths.

## Handoff notes

- The latest restore edits still need a full compile/test pass after related tasks are reconciled.
- 2026-12-29: previous agent cancelled mid-work. Already in the tree: the clear loop verifies each `setBlock` result (a `false` result is tolerated only when the position holds air). Baseline suite is green (69 tests). Remaining: post-`placeInWorld` verification of serialized block records, preflight-ordering audit, failure-path tests.
- 2026-12-29 (task 01 completed):
  - **Ordering audit:** `restore` already completes every enumerated validation before the first destructive operation — `parse` (compressed NBT, `validateStructure`, `validatePalettes`, template load), `validateEntities`, `validateBlockEntityRecords` for the incoming snapshot, the backup capture's own checks, `validateBackupEntities`, `validateBackupBlockEntities`, and `backup.load` all run before the `try { clearRegion; place }` block. No reordering was needed. Checks inside `place` (entity load/bounds, block-entity registration, block-record verification) are placement-time verifications by design; they throw into the existing rollback path.
  - **Change in `BuildSnapshot.java`:** added `verifyPlacedBlocks`, called from `place` after `placeInWorld` and before `restoreBlockEntities`. It reproduces vanilla's palette selection (`settings.getRandom(origin).nextInt(count)` over `placementPalettes`, which mirrors `StructureTemplate.load`: modern `palettes` when present, else legacy `palette`), decodes each record's expected state (with the settings' mirror/rotation applied for exactness), and compares it against `level.getBlockState` for **every** serialized record — including records without block-entity NBT. Any mismatch throws `IllegalStateException` ("does not match its serialized record after placement") so the existing in-memory-backup rollback runs and rollback failures stay visible as suppressed exceptions. The aggregate `placeInWorld` result check is retained (it still catches the empty-palette/degenerate-size early returns); bytecode inspection of 26.3 confirmed vanilla discards each individual `setBlock` result and always returns `true`, so the aggregate alone cannot detect partial placement.
  - **Other block writes:** audit found no unverified writes remaining — the clear loop checks each `setBlock` result (predecessor's work), `restoreBlockEntities` verifies chunk registration after `setBlockEntity`/`loadWithComponents`, and entity additions check `tryAddFreshEntityWithPassengers` plus per-member lookup.
  - **Tests (`BuildSnapshotTest`):** new `RestoreTestWorld` harness — a Mockito-backed `ServerLevel` over in-memory block/block-entity maps, with synthetic chunk/section mocks for the section-based capture scan and configurable `rejectedWrites` (setBlock → false, no change) / `silentWrites` (setBlock → true, no change). Note: the inline mock maker intercepts inherited default interface methods with type defaults unless stubbed, so the harness stubs `findBlocksIn`, the 3-arg `setBlock`, section-index translation, and the section range bounds explicitly. New tests: `validationFailureLeavesDestinationUntouched` (out-of-range palette index, dimension mismatch, and block entity on a non-host state each reject with the destination map unchanged and zero `setBlock` calls), `failedPlacementWriteTriggersRollback` (rejected and silently-dropped placement writes both throw the record-mismatch error, world left empty, no suppressed exceptions because rollback succeeded), `clearFailureKeepsRollbackFailureVisible` (clear and rollback both fail → original error plus one suppressed rollback failure, destination untouched), `restorePlacesEverySerializedRecordIncludingBlockEntities` (happy-path round trip through the full mock harness, including a chest block-entity record).
  - **Tests run:** `./gradlew test --tests 'com.sassobullo.git4mc.workspace.BuildSnapshotTest'` → 22 tests, 0 failures. Full `./gradlew test` → 78 tests, 0 failures, 0 errors (69 baseline + 4 new here + 5 from the concurrent task-07 agent's `AtomicWritePolicyTest`, which was mid-tree during my run and passed).
  - **Remaining risk:** (1) `verifyPlacedBlocks` mirrors vanilla's palette-selection mechanics (fresh seeded `RandomSource`, `templatePos == origin`, no explicit settings random); if `place` ever changes those, verification must change with them — the code comments say so. (2) Failure modes not simulated: a `setBlock` that *throws* mid-write (propagates through `placeInWorld` into the same rollback, but untested here) and a block-entity registration refusal (the mock accepts every `setBlockEntity`; the registration check in `restoreBlockEntities` is pre-existing and untested against a refusing world). (3) The harness is a mock, not a real `ServerLevel`; the isolated runtime smoke test (task 14) still has value for the real chunk/section path. (4) Tasks 02/03 territory (air handling, `isExactVanillaAir` usage in clear/compaction) was deliberately left untouched.
