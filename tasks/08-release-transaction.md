# 08 — Release-load transaction

**Status:** Complete

## Goal

Make loading a local release transactional between the live workspace and its working-tree `build.snapshot`.

## Primary files

- `src/main/java/com/sassobullo/git4mc/workspace/WorkspaceManager.java`
- `src/main/java/com/sassobullo/git4mc/Git4McService.java`
- `src/main/java/com/sassobullo/git4mc/repo/SnapshotStore.java`
- `src/test/java/com/sassobullo/git4mc/CheckoutTransactionTest.java`
- New focused transaction tests as needed.

## Work

- Current `restoreWorkspace` restores the world before writing `build.snapshot`; a snapshot-write failure can therefore leave a changed world with old file bytes.
- Choose and implement a consistent ordering: write the new snapshot first with atomic replacement and restore the previous file if world restoration fails, or use an equivalent world-plus-file transaction.
- Preserve live uncommitted edits and player relocation behavior. Capture enough previous state to roll back without losing entities or blocks.
- Attach rollback failures as suppressed exceptions to the original failure.

## Acceptance criteria

- A snapshot-write failure leaves the world untouched.
- A world-restoration failure restores the previous working snapshot bytes, or reports a visible rollback failure.
- Tests simulate write and restoration failures and verify both sides.

## Handoff notes

- Reuse the transaction pattern in `CheckoutTransaction` where it fits, but do not assume it handles the snapshot file automatically.
- 2026-12-29: task 07 is complete. All persistent-state writes now use atomic-only replacement (temp file in the target directory + `Files.move(ATOMIC_MOVE, REPLACE_EXISTING)`, failures propagate, no silent non-atomic fallback; see `tasks/07-atomic-writes.md` for the per-site map). Build the release-load transaction on that same pattern; no shared helper exists yet — extract one only if it stays simple.

### Task 08 subagent, 2026-12-29 — release-load transaction

**Chosen ordering (world-plus-file transaction, snapshot written first).**
`WorkspaceManager.restoreWorkspace` now runs the steps in this order:

1. `requireServerThread()` + repository-name validation + non-null `data` guard
   (all fail before any mutation, so an invalid call cannot half-apply).
2. Capture the previous working-snapshot bytes via the new
   `SnapshotStore.readWorkingSnapshot(repo)` (raw `Files.readAllBytes` of the
   working `build.snapshot`, no revision resolution). A capture failure aborts
   before the world or the file is touched.
3. Write the new snapshot first with the task-07 atomic-only replacement
   (`repositories.writeSnapshot`). A write failure propagates unchanged, so
   both the world and the previous file stay untouched.
4. Restore the world (`restoreRegion`, which still uses `withPlayersRelocated`
   and `BuildSnapshot.validateSnapshot`/`restore`, so player relocation and
   entity/block handling are unchanged).
5. If world restoration throws, write the captured previous bytes back
   (`rollbackSnapshotWrite`). Rollback is best effort: a rollback failure is
   attached to the original failure as a suppressed exception (matching
   `CheckoutTransaction`/`BuildSnapshot.restore` reporting), and the original
   failure is rethrown.

This is the file-side mirror of the existing world-side transaction: the
world restore already keeps an in-memory backup and rolls back on placement
failure, and `restoreRegion` is unchanged, so no entity/block data is lost or
duplicated by this change — the transaction only reorders the snapshot write
and adds the file rollback.

**What changed (only in-scope files).**

- `workspace/WorkspaceManager.java`: `restoreWorkspace` rewritten to the
  ordering above; added private `rollbackSnapshotWrite`. `restoreRegion` and
  the `restore`/`restoreSnapshot`/`restoreFromSnapshot`/`restoreActiveWorkspace`
  aliases are untouched and inherit the transaction.
- `repo/SnapshotStore.java`: added `readWorkingSnapshot(repo)` (the capture
  read the transaction needs). No existing write path changed.
- `Git4McService.java`: `loadRelease` javadoc only — it already delegates to
  `restoreWorkspace`, which now carries the transaction. No logic change.
- `CheckoutTransaction.java` / `CheckoutTransactionTest.java`: **not changed.**
  The checkout path coordinates Git via `CheckoutState` and already restores
  the previous world through `CheckoutTransaction.run`; the snapshot-file
  ordering gap was specific to `restoreWorkspace`. The new test class covers
  the release-load path directly, so `CheckoutTransactionTest` needed no edit.
- New `src/test/java/com/sassobullo/git4mc/ReleaseLoadTransactionTest.java`
  (5 tests). Did **not** touch `BuildSnapshot.java`/`BuildSnapshotTest.java`
  (task 02 concurrent agent), `download/`, `repo/` tests, `schematic/`, or
  `wiki/`.

**Tests run + results** (JAVA_HOME=/workspace/git4mc-tools/jdk25,
GRADLE_USER_HOME=/workspace/git4mc-tools/gradle-home):

- `./gradlew test --tests 'com.sassobullo.git4mc.ReleaseLoadTransactionTest'`
  → 5 tests, 0 failures, 0 errors, 0 skipped. Coverage:
  - `snapshotWriteFailureLeavesWorldUntouched` — snapshot-write failure
    propagates, previous bytes were captured first, and the world is never
    read or written (acceptance criterion: write failure leaves world
    untouched).
  - `worldRestorationFailureRestoresPreviousSnapshotBytes` — a real
    `RepoManager` temp repo; world restoration fails at the relocation query,
    and the real working file is restored to the exact previous bytes with no
    suppressed failure.
  - `rollbackFailureStaysVisibleAsSuppressed` — rollback write failure is
    attached as a suppressed exception to the original failure; `InOrder`
    proves capture → new write → rollback.
  - `loadReleaseRestoresPreviousSnapshotBytesWhenWorldRestorationFails` —
    end-to-end `Git4McService.loadRelease` with garbage release bytes; the
    failed world restoration leaves the working file at the previous bytes.
  - `unavailableSnapshotFileAbortsBeforeTouchingWorld` — a non-empty directory
    at the snapshot path makes both the capture read and the atomic replace
    impossible, so the transaction aborts before touching the world and leaves
    the sabotaged state and no temp files behind.
- Full `./gradlew test` → BUILD SUCCESSFUL; **83 tests total (78 baseline + 5
  new), 0 failures, 0 errors, 0 skipped.** The concurrently edited
  `BuildSnapshot.java`/`BuildSnapshotTest.java` (task 02) were not touched and
  were stable during both runs.

**Remaining risk.**

- The transaction captures the previous file bytes but does not snapshot the
  *world* separately: world-side rollback still relies entirely on
  `BuildSnapshot.restore`'s existing in-memory backup. If a world restoration
  fails *and* `BuildSnapshot.restore`'s own backup restore also fails, the
  region can be partially restored; that failure is already surfaced as a
  suppressed exception by `BuildSnapshot.restore`, and this change adds the
  file rollback on top rather than replacing it. This matches the task's
  "world-plus-file transaction" option and keeps the change minimal.
- `readWorkingSnapshot` reads the working file directly (not a Git revision),
  which is correct for rollback because the transaction's own first write is
  what must be undone; it intentionally does not consult HEAD.
- The rollback write reuses the same atomic-only `writeSnapshot`, so a
  rollback on a file system that cannot move atomically would itself fail —
  reported as a suppressed failure rather than silently succeeding, consistent
  with the task-07 policy.
- No direct test drives a *successful* full world restore through
  `restoreWorkspace` (that needs a chunk-faithful `ServerLevel`); the world
  restore internals are covered by `BuildSnapshotTest`, and these tests focus
  on the file/world ordering and both failure directions per the acceptance
  criteria.
