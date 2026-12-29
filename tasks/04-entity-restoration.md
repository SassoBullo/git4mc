# 04 — Entity restoration

**Status:** Complete

## Goal

Support entity-only snapshots and restore complete non-player rider trees without silent insertion failures.

## Primary files

- `src/main/java/com/sassobullo/git4mc/workspace/BuildSnapshot.java`
- `src/test/java/com/sassobullo/git4mc/workspace/BuildSnapshotTest.java`

## Work

- Skip `StructureTemplate.placeInWorld` when the snapshot has no block records but does have entities; entity-only restore must still insert entities.
- Use the server's recursive insertion API once per root, then verify every root and passenger was actually registered. Do not replace constructor-assigned entity IDs.
- Preserve UUIDs and complete nested passenger trees, including position translation and rider attachment.
- Ensure a failed insertion triggers the restore rollback rather than being ignored.

## Acceptance criteria

- An entities-only snapshot restores entities without requiring a block placement.
- A root with nested passengers is fully present after insertion.
- A failed or partial insertion is detected and tested.

## Handoff notes

- Real-server insertion remains unverified until task 12 or an equivalent isolated runtime smoke covers it.
- 2026-12-29: task completed. Audit verdict per acceptance criterion (production code in `BuildSnapshot.java` needed no changes; the gap was test coverage, now closed in `BuildSnapshotTest.java`):
  - (1) Entity-only snapshots restore entities without `StructureTemplate.placeInWorld`: already implemented — `place()` builds settings with `setIgnoreEntities(true)`/`setFinalizeEntities(false)` and calls `placeInWorld` only when block records exist; entity records are loaded and inserted independently. Covered by the new `entityOnlyRestoreInsertsEntitiesWithoutBlockPlacement` (zero block records → entity registered, `setBlock` never called on either overload, world maps stay empty).
  - (2) Recursive insertion once per root with full verification, constructor IDs untouched: already implemented — `place()` calls `level.tryAddFreshEntityWithPassengers(entity)` once per root record, then verifies every member of `getSelfAndPassengers()` (`isRemoved()` or `getEntity(id) != member` → throw); `loadEntity` deliberately never replaces constructor-assigned IDs. Vanilla 26.3 bytecode audit confirms `tryAddFreshEntityWithPassengers` pre-checks the whole tree's UUIDs against the persistent entity section manager (refuses the tree as a unit on collision) and `addFreshEntityWithPassengers` is a forEach which IGNORES individual add failures — so the per-member verification loop is the only sound partial-insertion detector. Covered: `nestedPassengerTreeSurvivesRestoreWithUuidsPositionsAndAttachmentOrder` asserts exactly one insertion call for a 3-member tree, and `failedEntityInsertionTriggersRollback` exercises the ignored-failure mode.
  - (3) UUIDs + complete nested passenger trees survive incl. region-origin translation and rider attachment: already implemented — `loadEntity` keeps the root UUID (unlike vanilla StructureTemplate placement), translates the whole passenger tree by the serialized-root delta, and re-attaches riders via `positionRider` in tree order; `serializedEntityCount`/`validateLoadedEntity` enforce tree completeness. The existing `recursiveEntityRoundTripRetainsUuidAndPassenger` covers one level at the `loadEntity` seam; the new nested test proves it end-to-end through `restore` with a two-level tree (zombie-on-zombie-on-boat): UUIDs preserved, root at destination origin + relative position (10,64,20)+(1.5,1,1.5)→(11.5,65,21.5), vehicle links and passenger-list order intact, source attachment offsets preserved per level, every member registered under its constructor-assigned id and resolvable via `getEntity(int)`.
  - (4) Failed/partial insertion triggers the existing rollback: already implemented — `place()` throws `IllegalStateException` on a refused tree ("UUID may already be present") and on partial insertion ("not completely restored: <uuid>"); `restore()` catches it, re-clears, re-places the in-memory backup, and rethrows (rollback failure surfaces suppressed). `failedEntityInsertionTriggersRollback` covers both modes: a `dropPassengerInsertions` world (root registers, passenger silently dropped — the vanilla ignored-failure shape) is detected and the pre-restore dirt block is restored from backup; a UUID collision refuses the tree before anything registers; both roll back cleanly with no suppressed exceptions.
  - Harness changes (`RestoreTestWorld`, test file only): entity-insertion emulation — unique `getNextEntityId` source, `getEntity(int)` backed by a `registeredEntities` id→entity map, `insertedRoots` call log, `loadedEntityUuids` whole-tree refusal set, and `dropPassengerInsertions` simulating vanilla's per-passenger-failure-ignoring forEach; added `ArrayList`/`assertFalse` imports.
  - New tests: `entityOnlyRestoreInsertsEntitiesWithoutBlockPlacement`, `nestedPassengerTreeSurvivesRestoreWithUuidsPositionsAndAttachmentOrder`, `failedEntityInsertionTriggersRollback`.
  - Verification: `./gradlew test --tests 'com.sassobullo.git4mc.workspace.BuildSnapshotTest'` → 37 tests, 0 failures, 0 errors (34 baseline + 3 new); full `./gradlew test` → 98 tests, 0 failures, 0 errors (95 baseline + 3 new).
  - Remaining risk: mock fidelity — the harness approximates the real `PersistentEntitySectionManager` UUID collision check with a synthetic set, and the exact live-server cause of an individual passenger-add failure (e.g. `canAddPassenger` rejecting a rider mid-insert) cannot be faithfully constructed with mocks; the tests prove the detection contract (an unregistered member is caught and rolled back) rather than a specific vanilla failure trigger. `EntityTypes.CHICKEN` cannot be constructed in unit tests (its synched data requires the datapack-populated `chicken_sound_variant` registry), so the nested tree uses a zombie rider — identical tree shape, unaffected insertion path. Real-server insertion and id stability remain deferred to tasks 12/14 by design.
