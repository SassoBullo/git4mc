# 36 — Fix status reporting and clarify clean/dirty messages

**Status:** Open (captured 2026-12-31) — source: GitHub issue #8 "Status".

## Source (GitHub issue #8)

> git4mc status non funziona: dice sempre uncommitted.
> Io voglio che se lo stato è uguale all'ultimo commit dica "nothing to commit".
> Se non è uguale dica qualcosa per indicarmi di fare un commit.

`git4mc status` does not work: it always says uncommitted. I want it to say "nothing to commit" when the state equals the last commit, and otherwise say something that indicates I should make a commit.

## Goal

(a) Fix `status` so an unchanged workspace reports clean; (b) use clear wording — "nothing to commit" when clean, and a prompt to commit when dirty.

## Current behavior

- `Git4McService.status(repo)` re-captures the world into `build.snapshot` (the working file) via `captureWorkspace`, then runs JGit `git.status()`.
- Wording: `Git4McCommands.statusText` → clean: "working tree clean", dirty: "uncommitted changes: <paths>"; `Git4McGui.statusText` → clean: "Working tree clean", dirty: "Uncommitted: <paths>".
- The user reports it always shows uncommitted even when nothing changed.

## Investigation lead (verified)

- The snapshot gzip encoding is **byte-deterministic**: Java's `GZIPOutputStream` embeds `MTIME = 0` (no timestamp), so identical input produces identical bytes. Gzip timestamps are therefore **not** the cause.
- Check further: (1) whether `BuildSnapshot.capture` / `StructureTemplate.save` produces stable bytes for an unchanged world (NBT ordering, entity UUID/timestamp fields, `DataVersion`, block-state properties); (2) whether JGit `Status` reports the rewritten working file as modified via stat-vs-content comparison; (3) whether the status-path `captureWorkspace` produces bytes identical to the committed blob. Reproduce, then fix so an unchanged workspace compares clean.

## Desired wording

- Clean → "nothing to commit" (or equivalent).
- Dirty → a message that changes exist and prompts a commit (e.g. "uncommitted changes: <paths> — use /git4mc commit to save them").

## Primary files

- `src/main/java/com/sassobullo/git4mc/Git4McService.java` (`status`)
- `src/main/java/com/sassobullo/git4mc/workspace/WorkspaceManager.java` (`captureWorkspace`)
- `src/main/java/com/sassobullo/git4mc/workspace/BuildSnapshot.java` (`capture`/`captureTemplate`/`writeTag` determinism)
- `src/main/java/com/sassobullo/git4mc/repo/SnapshotStore.java` (`status`)
- `src/main/java/com/sassobullo/git4mc/Git4McCommands.java` (`statusText`)
- `src/main/java/com/sassobullo/git4mc/Git4McGui.java` (`statusText`, `sendStatus`)
- Focused tests under `src/test/`; `wiki/`

## Work

- Reproduce "always uncommitted" (isolated save or a unit test that captures twice and compares bytes).
- Identify and fix the non-determinism/comparison bug so an unchanged workspace reports clean.
- Update `statusText` wording in both the command and GUI paths to the requested "nothing to commit" / "prompt to commit" messages.
- Ensure the fix does not break dirty detection (real edits must still show as uncommitted).
- Update the wiki.

## Acceptance criteria

- An unchanged workspace since the last commit reports clean ("nothing to commit").
- A workspace with real edits reports dirty with a prompt to commit.
- Both the command and GUI status use the clear wording.
- Focused tests (including a capture-determinism test) plus the full Gradle suite pass.

## Handoff notes

- _To be filled by the implementing agent: what changed, tests run, remaining risk._