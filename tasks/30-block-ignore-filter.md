# 30 — Block ignore filter for commits

**Status:** Open (captured 2026-12-31) — source: GitHub issue #1 "gitignore".

## Source (GitHub issue #1)

> Aggiungere un filtro per non committare certi blocchi (come un .gitignore)

Add a filter so certain blocks are not committed (like a `.gitignore`).

## Goal

Let a repository configure an ignore filter so selected blocks (or positions) are excluded from capture — and therefore from commits, releases, and schematic exports — without removing them from the live world.

## Current behavior

- `BuildSnapshot.capture` / `captureTemplate` captures every non-vanilla-air block in the region through `StructureTemplate.fillFromWorld`, using the `AIR_BLOCKS` predicate as the only exclusion.
- There is no per-repository ignore configuration; whatever is in the region is captured.
- Captured bytes feed `SnapshotStore.commitSnapshot`, releases, and the schematic export paths.

## Desired behavior

- A per-repository ignore list that capture respects, so ignored blocks are omitted from snapshots but remain visible/editable in the live world (capture-only, not world-destroying).
- Persist the setting per repository and expose configuration through an operator-gated command and/or GUI prompt.
- Decide and document the granularity: block registry IDs, positions, and/or region patterns (the issue says "certain blocks … like a `.gitignore`", so block-type filtering is the baseline; position/region filtering is an optional extension).

## Primary files

- `src/main/java/com/sassobullo/git4mc/workspace/BuildSnapshot.java` (`capture`, `captureTemplate`, `AIR_BLOCKS` predicate, `writeTag`)
- `src/main/java/com/sassobullo/git4mc/workspace/WorkspaceManager.java` (`captureWorkspace`, `captureRegion`)
- Per-repository settings persistence: `workspace/DimensionMetadata.java` or a new store (bump state format if needed; keep older versions readable)
- `src/main/java/com/sassobullo/git4mc/Git4McCommands.java` and `Git4McGui.java` (configuration UX)
- `wiki/commands.md`, `wiki/gui.md`

## Work

- Decide ignore granularity and semantics (capture-only vs world-altering; block-type vs position/region patterns) and record the decision.
- Persist per-repository ignore settings in the existing metadata/settings store; keep backward-readable state.
- Apply the filter at capture time (extend the exclusion predicate or post-filter the template) so ignored blocks are omitted from committed/exported snapshots.
- Add operator-gated configuration UX (command + GUI prompt) to set/clear ignore entries.
- Ensure restoring/checking out older snapshots that still contain now-ignored blocks keeps working (ignore is capture-only and must not corrupt loads).
- Update the wiki.

## Acceptance criteria

- Configured blocks/positions are excluded from captured snapshots (commits, releases, exports) but remain in the live world.
- Ignore settings persist per repository across restarts.
- Older snapshots containing ignored blocks still load and restore.
- Configuration is operator-gated and reachable from both a command and the GUI.
- Focused tests plus the full Gradle suite pass.

## Handoff notes

- _To be filled by the implementing agent: what changed, tests run, remaining risk._