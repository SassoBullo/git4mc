# 07 — Atomic file writes

**Status:** Complete

## Goal

Eliminate silent non-atomic fallback writes for persistent git4mc state.

## Primary files

- `src/main/java/com/sassobullo/git4mc/Git4McService.java`
- `src/main/java/com/sassobullo/git4mc/repo/SnapshotStore.java`
- `src/main/java/com/sassobullo/git4mc/schematic/SchematicExporter.java`
- `src/main/java/com/sassobullo/git4mc/workspace/WorkspaceManager.java`
- `src/main/java/com/sassobullo/git4mc/workspace/WorkspaceLayout.java`

## Work

- Replace each `AtomicMoveNotSupportedException` fallback that performs a plain `Files.move` with an explicit policy. Prefer atomic-only replacement and propagate `IOException`, or introduce a shared, documented safe alternative.
- Remove obsolete imports and preserve temporary-file cleanup and original exception behavior.
- Check related rollback writes, especially release loading in task 08, so a failed atomic replacement does not falsely report success.
- Add a focused test or testable file utility where practical.

## Acceptance criteria

- No persistent-state write silently falls back to a non-atomic move.
- Existing state remains untouched when replacement cannot be completed.
- The full Java 25 test suite passes.

## Handoff notes

- Session: task 07 subagent, 2026-12-29.

### Chosen policy

Atomic-only replacement. Every persistent-state write still stages bytes into
a temporary file created in the target's own directory, then replaces the
target with `Files.move(..., ATOMIC_MOVE, REPLACE_EXISTING)`. The
`AtomicMoveNotSupportedException` fallback to a plain non-atomic move was
removed at all six sites. When atomic replacement is impossible the
exception (itself an `IOException`) propagates instead of silently degrading,
the existing `finally` blocks still delete the staged temporary file, and the
previous state file is never touched. On Linux this exception is only thrown
for cross-device renames (JDK 25 `UnixFileSystem.move`, `EXDEV`), and its
message already names both paths, so propagation stays actionable; the
existing wrappers at each site add operation context. No shared helper was
introduced because the task file scope forbids new main-source files; the
pattern is now uniform across all six sites if task 08 wants to extract one.

### Per-site changes (all six fallbacks removed, unused imports dropped)

- `Git4McService.writeSchematic` (schematic export): failure surfaces as
  `IllegalStateException("Could not write schematic export", cause)`.
- `Git4McService.saveHttpConfig`: failure surfaces as
  `IllegalStateException("Could not save git4mc HTTP configuration", cause)`;
  `configureHttp` closes the replacement listener and keeps the previous
  listener and on-disk configuration.
- `SnapshotStore.writeSnapshotFile` (working-tree `build.snapshot`): the
  `IOException` propagates through `withGit` as a `RepoException`; method
  javadoc updated to state the atomic-only contract.
- `SchematicExporter.writeAtomically`: declared `IOException` propagates to
  `exportStructure`/`exportSnbt` callers.
- `WorkspaceLayout.persist`: `UncheckedIOException`; `regionFor` and
  `releaseAssignment` already roll back their in-memory assignment when
  persistence fails.
- `WorkspaceManager.persistActiveRepository`:
  `IllegalStateException("Could not save active git4mc repository to ...")`;
  `activateRepository` keeps the previous in-memory selection.

### CheckoutState.FileState.restore decision

Rollback writes intentionally remain direct (non-atomic) `Files.write` calls.
The atomic-only policy targets deliberate state replacements where a silent
non-atomic fallback could masquerade as success; `CheckoutState.restore`
always rethrows the first failure with later failures suppressed, so a failed
rollback write can never report false success. The captured files (HEAD,
index, JGit lock files, and the pre-checkout snapshot bytes) are governed by
JGit's own lock-and-rename protocol, and rollback is best-effort recovery
after an already-failed operation — requiring atomic moves there could turn a
recoverable failure into an unrecoverable one without improving reporting.
Accepted residual risk: a write failing partway can leave a file truncated;
that failure is surfaced through the suppressed-failure machinery, not hidden.
Recorded as javadoc on `FileState.restore`; no behavioral change, and the
rollback machinery was not redesigned.

### Tests

New `src/test/java/com/sassobullo/git4mc/AtomicWritePolicyTest.java` (5
tests). Portable failure simulation: replacing a non-empty directory with a
regular temp file fails on every supported platform without depending on
file-system atomicity quirks. The tests prove that a replacement which cannot
complete leaves existing state untouched, reports an `IOException`-caused
failure, and cleans up temporary files (HTTP config and schematic export);
happy paths prove replacement of existing state files still works (enable/
disable HTTP cycle, hashed export re-export via `REPLACE_EXISTING`, layout
re-assignment) with no `.tmp` leftovers. No test depends on a file system
refusing atomic moves.

- `./gradlew test --tests 'com.sassobullo.git4mc.AtomicWritePolicyTest'`
  (JAVA_HOME=/workspace/git4mc-tools/jdk25, GRADLE_USER_HOME=/workspace/git4mc-tools/gradle-home)
  → 5 tests, 0 failures, 0 errors, 0 skipped.
- Full `./gradlew test` → BUILD SUCCESSFUL; 74 tests total (69 baseline + 5
  new), 0 failures, 0 errors, 0 skipped. The concurrently edited
  `BuildSnapshot.java`/`BuildSnapshotTest.java` (task 01) were not touched
  and were stable during both runs.

### Remaining risk

- On POSIX the removed fallback was reachable only for cross-device renames,
  which the same-directory temp files already exclude, so no reachable
  behavior changed there. On a file system or provider without atomic-rename
  support, writes that previously "succeeded" via copy+delete now fail
  loudly instead — this is the intended policy, but such an environment
  cannot persist state until it is fixed.
- `WorkspaceManager.persistActiveRepository` has no direct negative-path
  test (driving it needs a server-threaded workspace); its pattern is
  identical to the tested sites.
- A grep of `src/` confirms no other `AtomicMoveNotSupportedException`
  fallbacks remain anywhere (including `download/`), but task 09 still owns
  loopback-enforcement review of `SchematicHttpConfig`.
- The wiki was intentionally not updated (outside this task's file scope);
  task 13 owns the consistency pass.
