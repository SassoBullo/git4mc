# 05 — Entity boundary and UUID safety

**Status:** Complete (2026-12-29) — `./gradlew test --tests 'com.sassobullo.git4mc.workspace.BuildSnapshotTest'`: 42 tests, 0 failures; full `./gradlew test`: 103 tests, 0 failures, 0 errors (baseline 98).

## Goal

Preflight entity identity and vehicle/passenger trees before any destructive world operation.

## Primary files

- `src/main/java/com/sassobullo/git4mc/workspace/BuildSnapshot.java`
- `src/test/java/com/sassobullo/git4mc/workspace/BuildSnapshotTest.java`

## Work

- Collect every root/passenger UUID during validation and reject duplicates within the incoming snapshot.
- Check UUID collisions with entities that will not be discarded before clearing the region, rather than discovering them during insertion.
- Make public `clearRegion` refuse to break a cross-boundary vehicle/passenger tree, or discard only complete trees. Restore's backup preflight alone does not protect reset/clear callers.
- Preserve the existing rule that players are never discarded by snapshot clearing.

## Acceptance criteria

- Duplicate and colliding UUIDs are rejected before world writes.
- A passenger inside and vehicle outside (or vice versa) cannot be silently broken by clearing.
- Tests cover these preflight cases where the available test world permits it.

## Handoff notes

- Coordinate with task 04 so capture filtering and insertion validation use the same tree model.
- 2026-12-29: task completed. Implementation in `BuildSnapshot.java`, regression tests in `BuildSnapshotTest.java`; no other source file needed changes.
  - (1) Duplicate UUIDs within the incoming snapshot: `validateEntities` now returns the UUIDs of every root and passenger across all entity records and rejects a duplicate with "duplicate entity UUID" during the pre-clear validation phase. Covered by `duplicateEntityUuidsInIncomingSnapshotRejectedBeforeAnyWorldWrite`: two root records sharing one UUID are refused before any write — destination dirt block intact, no insertion, `setBlock` never called on either overload.
  - (2) UUID collision with a non-discarded live entity: new `validateEntityUuidCollisions` runs in `restore` after entity validation and before `clearRegion`. A snapshot UUID matching a live entity the clear will not discard (a player, or an entity outside the region) is rejected with "will not discard" before any write. Covered by `uuidCollisionWithNonDiscardedLiveEntityRejectedBeforeClearing`: a live zombie at (1000,64,1000) keeps its UUID, the doomed restore is refused, the destination is untouched, and the live entity survives. A collision with an entity the clear DOES discard is deliberately allowed: the UUID is freed before insertion.
  - (3) `clearRegion` never breaks a cross-boundary tree: new `validateDiscardedEntityTrees` traces every queried entity to its ride root and refuses the whole clear with "boundary" before the first discard if any member of the root's tree lies outside the region or is a player (players are never discarded). Covered by `clearRegionRefusesToBreakTreeWithPassengerInsideAndVehicleOutside`, `clearRegionRefusesToBreakTreeWithVehicleInsideAndPassengerOutside`, and the positive path `clearRegionDiscardsCompleteEntityTreeEntirelyInsideRegion` (complete tree fully inside is discarded and the block becomes exact vanilla air). The player-never-discarded rule is preserved.
  - Caller audit: production callers of `clearRegion` are `BuildSnapshot.restore` (main and rollback paths) and `WorkspaceManager.resetRegion`, which wraps the call in `withPlayersRelocated`; a boundary rejection propagates cleanly there (relocated players are returned and `layFoundation` never runs). `initializeAssignedRepository` deliberately never calls `clearRegion`. `WorkspaceManager.java` required no edit.
  - Capture consistency with task 04: `filterCapturedEntities` is unchanged and the existing `captureFilterDropsInvalidEntitiesButRetainsBlocks` still passes — top-level passenger records (empty NBT) and roots whose bounding box extends outside the region are dropped, the same whole-tree boundary model the new clear validation applies via ride-tree tracing.
  - Verification: focused run → 42 tests, 0 failures, 0 errors (37 baseline + 5 new); full `./gradlew test` → 103 tests, 0 failures, 0 errors, 0 skipped (98 baseline + 5 new). Tasks 01–04 work (`verifyPlacedBlocks`, BE single-load, `isExactVanillaAir`, `isRegionEmpty` fix, entity tests) all still pass.
  - Remaining risk: the harness approximates vanilla's `getEntities` AABB scan and `getEntity(UUID)` lookup; the mapped-jar bytecode audit confirms both APIs exist with the expected semantics, but real-server behavior — notably a live entity in an unloaded chunk being invisible to the collision scan — remains deferred to task 12/14 runtime smoke. The collision preflight treats every non-player entity intersecting the clear bounds as discarded; if such an entity belongs to a cross-boundary tree, the later `clearRegion` boundary check still refuses the restore before any write, so the region stays safe.
