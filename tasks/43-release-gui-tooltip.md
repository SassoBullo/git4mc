# 43 — Remove the firework tooltip from Releases GUI

**Status:** Ready for review — implemented 2026-12-31; full-suite rerun and real-client verification pending (tasks 41/42).

## Source

> "Releases" object in the GUI has the original description "flight duration: 1" before the custom one, should be removed.

## Goal

Remove the automatic vanilla firework-rocket tooltip (`Flight duration: 1`) from git4mc's Releases GUI without removing the custom release name, notes, commit ID, or action lore.

## Current behavior

- `Git4McGui` uses `Items.FIREWORK_ROCKET` for Releases buttons and release entries.
- `GuiItems` adds custom names and lore, but a firework rocket can also expose its vanilla flight-duration tooltip to the client.
- The reported line appears before the custom description, making the entry look as though there are two descriptions.

## Desired behavior

- Audit every firework-rocket stack used by the Releases, release-list, and release-export GUI paths.
- Ensure no automatic `Flight duration: 1` line is displayed before custom lore. Use a non-firework icon or an explicit tooltip-safe item construction if necessary.
- Preserve the release name, custom notes (including the no-notes text), commit ID, and click-to-load action.
- Preserve primary-left-click action gating and operator permission checks.

## Primary files

- `src/main/java/com/sassobullo/git4mc/Git4McGui.java`
- `src/main/java/com/sassobullo/git4mc/gui/GuiItems.java`
- Focused GUI tests and `wiki/gui.md`

## Work

1. Reproduce or inspect the item tooltip path and identify where the vanilla line is introduced.
2. Change the affected item construction without changing release data or loading behavior.
3. Add regression coverage for the custom name/lore and the absence of the automatic flight-duration line where the test environment can inspect it.
4. Update the GUI documentation and record any real-client verification still required.

## Acceptance criteria

- No Releases GUI entry displays `Flight duration: 1` before or after its custom lore.
- Custom release notes and the other existing lore remain visible and accurate.
- Release loading still works only through the approved primary-left-click/operator-gated action.
- Focused tests and the full Gradle suite pass; any client-only tooltip check is recorded explicitly rather than inferred from unit tests.

## Handoff notes

- Implemented 2026-12-31 (phase 1). The fix strips the default `minecraft:fireworks` data component instead of changing the icon: `GuiItems.fireworkRocket(...)` builds the tooltip-safe stack and `Git4McGui`'s release-item helper applies it at all four firework GUI sites (workspace Releases button, schematic-menu release-export button, release entries). Custom name, notes (including the explicit no-notes text), commit id, and click-to-load lore are unchanged; primary-left-click gating and operator checks are unchanged.
- Evidence: `Git4McGuiReleaseStyleTest` (new; asserts the component is absent at every driven GUI site and the custom lore is preserved) — 6 tests green in the 2026-12-31 focused GUI re-run (8 classes, 57 tests, 0 failures); the implementation-time full run (321 tests) had only the unrelated `g4mc` typo failure, since fixed.
- Pending: full-suite rerun after the tasks 46–51 reconciliation; actual client tooltip rendering is real-client verification (task 41) — unit tests prove the offending component is absent from the stacks, not how the client renders it. `wiki/gui.md` mention deferred to the final documentation reconciliation.
