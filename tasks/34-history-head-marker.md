# 34 — Mark HEAD in commit history/log

**Status:** Complete (2026-12-31) — source: GitHub issue #6 "commit head".

## Source (GitHub issue #6)

> nella git history non posso vedere dov'è l'head

In the git history I cannot see where HEAD is.

## Goal

Show which commit is the current HEAD in the history listings (command and GUI).

## Current behavior

- `Git4McCommands.historyCommand` (used by both `log` and `history`) lists commits via `service.log(repository)` (newest first) with no HEAD marker.
- `Git4McGui.openHistory` lists commits via `service.log(repository)` with no HEAD marker.
- `SnapshotStore` has no public "current HEAD commit" accessor; `checkout` resolves `Constants.HEAD` internally.

## Desired behavior

- Clearly indicate the current HEAD commit in both the command `log`/`history` output and the GUI history list.
- Handle repositories with no commits (no HEAD) gracefully.

## Primary files

- `src/main/java/com/sassobullo/git4mc/repo/SnapshotStore.java` (add HEAD resolution, e.g. `headCommit(repo)`, handling `NoHeadException`; or flag HEAD within `log`)
- `src/main/java/com/sassobullo/git4mc/repo/CommitInfo.java` (optionally carry a `head` flag, or compare ids)
- `src/main/java/com/sassobullo/git4mc/Git4McCommands.java` (`historyCommand`)
- `src/main/java/com/sassobullo/git4mc/Git4McGui.java` (`openHistory`)
- `src/main/java/com/sassobullo/git4mc/Git4McService.java` (pass-through)
- `wiki/commands.md`, `wiki/gui.md`

## Work

- Add a way to resolve the current HEAD commit id (e.g. `SnapshotStore.headCommit` using `Constants.HEAD`, returning empty for a commit-less repo).
- In `log`/`history` command output, mark the HEAD commit (e.g. a `HEAD ->` prefix or `(HEAD)` suffix).
- In the GUI history, mark the HEAD entry visually (e.g. lore "(current HEAD)" and/or a distinct color/item).
- Update help text and the wiki.
- Coordinate with task 37 (history/log consolidation) since both touch `historyCommand`/`openHistory` — avoid overlapping edits.

## Acceptance criteria

- Command `log`/`history` and the GUI history clearly indicate the current HEAD commit.
- A repository with no commits does not error.
- Focused tests plus the full Gradle suite pass.

## Handoff notes

- **Note on names:** this task file was written before task 37 renamed the
  internals. The methods targeted here are now `Git4McCommands.logCommand()`
  (was `historyCommand`) and `Git4McGui.openLog(...)` (was `openHistory`);
  `history` was removed entirely by task 37, so only `log` remains. All edits
  below use the current names.
- **What changed:**
  - `SnapshotStore.headCommit(repo)` (new): resolves the current HEAD through
    `Constants.HEAD` inside `withGit` (same repository validation/locking as
    `log`/`checkout`) and returns `Optional<CommitInfo>`. An initialized
    repository with no commits has an unresolvable HEAD, so it returns
    `Optional.empty()` instead of throwing — a commit-less repo never errors.
    It reuses the existing private `commitInfo(RevCommit)` helper, so the
    returned id/message/author/timestamp match the `log` entries exactly.
  - `RepoManager.headCommit(repo)` and `Git4McService.headCommit(repository)`
    (new): thin pass-throughs so the command/GUI façade can resolve HEAD
    without touching `SnapshotStore` directly (mirrors the existing `log`
    wiring). Added the `java.util.Optional` import to both.
  - `Git4McCommands.logCommand()`: resolves the HEAD id once via
    `service.headCommit(repository)`, then marks the matching commit with a
    `HEAD -> ` prefix and `ChatFormatting.GREEN` (older commits stay gray).
    The id is compared explicitly (`commit.id().equals(headId)`) rather than
    trusting the newest-first list position, so the marker is robust even if
    the ordering ever changes. The empty-log path is unchanged and still
    reports "has no commits." with no marker.
  - `Git4McGui.openLog(...)`: resolves the HEAD id once, and for the matching
    entry renders the item name in `ChatFormatting.GREEN` (instead of yellow)
    and inserts a `(current HEAD)` lore line (green) between the author line
    and the checkout hint. Non-HEAD entries keep the previous yellow name and
    gray lore. The commit-less path still shows the `No commits` barrier with
    no marker and no error.
- **How HEAD is resolved and marked:** HEAD is resolved Git/filesystem-only
  (`Constants.HEAD` via JGit) — no world access, so the server-thread rule is
  not triggered. Both surfaces compare the resolved HEAD commit id against
  each listed commit id explicitly; the marker is a display-only prefix/lore
  + color change and does not alter checkout behavior or the click rules
  (primary left-click only, unchanged).
- **Tests (Java 25 toolchain, local Gradle):**
  - New `Git4McLogHeadMarkerTest` (4 tests): `logCommandMarksTheHeadCommitInBothRootsAndFollowsCheckout`
    (real dispatcher + real service below a `@TempDir` save; asserts the green
    `HEAD ->` marker on the HEAD commit and the plain gray older line under
    both `/git4mc` and `/g4m`, and that moving HEAD to the older commit with a
    direct JGit checkout moves the marker with it),
    `logCommandWithoutCommitsReportsNoCommitsWithoutError`,
    `guiLogMarksTheHeadEntryWithCurrentHeadLore` (drives the real
    `Git4McGui.openLog` with a mocked service and materializes the real
    `GitChestMenu`; asserts the green name + `(current HEAD)` lore on the HEAD
    entry and the plain yellow name on the older one), and
    `guiLogWithoutCommitsShowsTheBarrierEntryWithoutError`.
  - `SnapshotStoreTest.headCommitResolvesCurrentHeadAndIsEmptyWithoutCommits`
    (new): empty for a commit-less repo, resolves the newest commit, and
    follows checkout.
  - Focused: `./gradlew test --tests '...Git4McLogHeadMarkerTest' --tests
    '...repo.SnapshotStoreTest'` → BUILD SUCCESSFUL (4 + 15 tests, 0 failures).
  - Full: `./gradlew test` → BUILD SUCCESSFUL; **27 suites, 226 tests, 0
    failures, 0 errors, 0 skipped** (baseline was 26 suites / 221 tests; +1
    suite, +5 tests).
- **Files touched:**
  - `src/main/java/com/sassobullo/git4mc/repo/SnapshotStore.java`
  - `src/main/java/com/sassobullo/git4mc/repo/RepoManager.java`
  - `src/main/java/com/sassobullo/git4mc/Git4McService.java`
  - `src/main/java/com/sassobullo/git4mc/Git4McCommands.java`
  - `src/main/java/com/sassobullo/git4mc/Git4McGui.java`
  - `src/test/java/com/sassobullo/git4mc/repo/SnapshotStoreTest.java`
  - `src/test/java/com/sassobullo/git4mc/Git4McLogHeadMarkerTest.java` (new)
  - `wiki/commands.md`, `wiki/gui.md`
  - `tasks/34-history-head-marker.md`, `tasks/README.md` (index row + test count)
- **Preserved prior work:** the task 37 (`history` removal, `logCommand`/
  `openLog` renames) and task 39 (`menu` removal) uncommitted changes in
  `Git4McCommands.java`, `Git4McGui.java`, `Git4McCommandsAliasTest.java`,
  `tasks/37-*`, `tasks/39-*`, and the wikis were left intact; this change
  stacks on top of them.
- **Remaining risk:**
  - GUI color/lore is asserted at the unit level (real `ItemStack` name style
    and `ItemLore` lines via the materialized `GitChestMenu`), but actual
    client-side chest rendering of the green name and lore line remains
    client-dependent and unverified (no real Minecraft client exists here),
    consistent with the standing verification status in `wiki/gui.md`.
  - The command marker text/style is verified through the real dispatcher and
    captured `sendSystemMessage` components; console `log` output was not
    re-run against a live isolated server for this task (the underlying
    `service.log`/`service.headCommit` paths are the same ones already
    runtime-verified for task 12/14).
  - `headCommit` adds one extra `Constants.HEAD` resolution per `log` call.
    This is negligible (a single ref read under the existing repository lock)
    and keeps the marker logic free of any dependence on list ordering.