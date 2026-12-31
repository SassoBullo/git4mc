# 34 — Mark HEAD in commit history/log

**Status:** Open (captured 2026-12-31) — source: GitHub issue #6 "commit head".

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

- _To be filled by the implementing agent: what changed, tests run, remaining risk._