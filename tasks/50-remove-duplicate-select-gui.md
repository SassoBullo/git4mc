# 50 — Remove duplicate Select repository GUI action

**Status:** Ready for review — implemented 2026-12-31; full-suite rerun and real-client verification pending (tasks 41/42).

## Source

> "select repository" and "repositories" (in the gui) do the same thing

The user chose to keep `Repositories` only.

## Goal

Remove the redundant `Select repository` GUI button while keeping `Repositories` as the single repository list/select/teleport interface.

## Current behavior

- Both the populated and empty main menus contain a `Select repository` compass item.
- Both it and the `Repositories` chest item call `openRepositories`.
- Repository entries in that list already select and teleport the clicking player.

## Desired behavior

- Remove the `Select repository` action from both main-menu variants.
- Keep `Repositories` as the single GUI entry for listing, creating, selecting, and teleporting repositories.
- Preserve the empty-state guidance and the ability to create/select a first repository through the remaining interface.
- Do not remove the canonical CLI `select` command; CLI consolidation is handled separately in task 52.

## Primary files

- `src/main/java/com/sassobullo/git4mc/Git4McGui.java`
- GUI tests and `wiki/gui.md`

## Work

1. Remove both duplicate actions and adjust menu layout if needed without disturbing unrelated actions.
2. Update tests for the remaining Repositories path, empty state, selection/teleport behavior, primary clicks, and permissions.
3. Update GUI documentation and coordinate layout changes with tasks 44, 47, and 49.

## Acceptance criteria

- No duplicate Select repository button remains in either main-menu variant.
- Repositories still lists repositories and selects/teleports only the clicking player.
- Existing primary-left-click and operator-permission behavior is unchanged.
- Focused tests and the full Gradle suite pass; real-client verification is recorded separately.

## Handoff notes

- Implemented 2026-12-31 (phase 1). Both `Select repository` compass items were removed; slots 12 (populated menu) / 13 (empty menu) are intentionally left empty so unrelated actions keep their slots. `Repositories` (slot 10 populated / 11 empty) remains the single list/select/teleport interface; empty-state guidance preserved. The canonical CLI `select` command is untouched (task 52 owns CLI naming).
- Evidence: `Git4McGuiReleaseStyleTest` (`mainMenuKeepsOnlyTheRepositoriesEntry`, `emptyMainMenuKeepsOnlyTheRepositoriesEntry` — assert the duplicate slots are empty and `Repositories` remains) — green in the 2026-12-31 focused GUI re-run.
- Pending: full-suite rerun after reconciliation; real-client verification (task 41); `wiki/gui.md` layout mention deferred to the final documentation reconciliation.
