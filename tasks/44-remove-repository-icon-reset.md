# 44 — Remove repository icon reset feature

**Status:** Ready for review — implemented 2026-12-31; full-suite rerun and real-client verification pending (tasks 41/42).

## Source

> Reset repository icon, unnecessary button.

The user subsequently chose to remove the reset feature entirely, not merely hide its button.

## Goal

Remove the reset-repository-icon operation and its exposed reset API while retaining the ability to set a custom repository icon and the default chest fallback.

## Current behavior

- The workspace menu has a `Reset repository icon` button in slot 18.
- The button calls `Git4McService.clearRepositoryIcon`, which calls `DimensionMetadata.clearIcon`.
- Setting an icon uses the separate `setRepositoryIcon`/`setIcon` path and persists the icon in dimension metadata.

## Desired behavior

- Remove the reset button and its action.
- Remove the now-unused reset/clear facade and metadata operation, including their reset-specific tests and documentation, rather than leaving a hidden duplicate reset path.
- Retain custom icon setting, persistence, validation, and the default chest representation for repositories without a custom icon.
- Existing saved metadata must remain readable; removing the reset operation must not discard custom icon values or require a destructive migration.

## Primary files

- `src/main/java/com/sassobullo/git4mc/Git4McGui.java`
- `src/main/java/com/sassobullo/git4mc/Git4McService.java`
- `src/main/java/com/sassobullo/git4mc/workspace/DimensionMetadata.java`
- Related GUI/metadata tests, `wiki/gui.md`, and `wiki/architecture.md` if API documentation mentions reset

## Work

1. Find all reset/clear callers before deleting the operations.
2. Remove the GUI action and the unused reset/clear API without removing the icon field or set-icon functionality.
3. Update tests for the remaining set-icon and default-fallback behavior and remove obsolete reset expectations.
4. Update documentation and coordinate with any GUI layout changes in tasks 47, 49, and 50.

## Acceptance criteria

- No Reset repository icon button or reset/clear service/metadata operation remains.
- Set repository icon still validates, persists, and displays correctly after restart.
- Repositories without a custom icon still use the default chest; existing custom icons remain intact.
- Focused tests and the full Gradle suite pass, with real-client GUI verification recorded separately if unavailable.

## Handoff notes

- Implemented 2026-12-31 (phase 1). Removed the workspace `Reset repository icon` button (slot 18), the `Git4McService.clearRepositoryIcon` facade, and `DimensionMetadata.clearIcon`; reset-specific tests were removed. Icon setting (`setIcon`), validation, persistence, the default chest fallback, and existing-metadata readability are unchanged — no destructive migration.
- Evidence: `Git4McGuiRepositoryIconTest` (updated; 5 tests green in the 2026-12-31 focused GUI re-run) and `DimensionMetadataTest` (updated; green in the implementation-time full run, whose only failure was the unrelated `g4mc` typo, since fixed).
- Pending: full-suite rerun after reconciliation; real-client GUI verification (task 41). Wiki (agent-guide/architecture/gui) reset-mention cleanup deferred to the final documentation reconciliation.
