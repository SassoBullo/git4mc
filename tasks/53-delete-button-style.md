# 53 — Style the DELETE REPOSITORY button

**Status:** Ready for review — implemented 2026-12-31; full-suite rerun and real-client verification pending (tasks 41/42).

## Source

> make the name of the DELETE tnt block bold UPPERCASE and red

The user chose the exact label `DELETE REPOSITORY`.

## Goal

Make the TNT delete button's display name exactly `DELETE REPOSITORY`, rendered in bold uppercase red text, without changing deletion safety behavior.

## Current behavior

- The workspace menu uses `Items.TNT` with the display name `Delete repository` through the generic yellow item-name helper.
- Activation opens the exact-name chat confirmation flow.

## Desired behavior

- Set the TNT item's custom display name to `DELETE REPOSITORY` with `ChatFormatting.RED` and `ChatFormatting.BOLD` (the text is already uppercase).
- Preserve the existing explanatory lore, primary-left-click gating, operator level 2 check, exact-name chat confirmation, and exit-first deletion safeguards.
- Do not change the confirmation into an anvil flow; task 49 explicitly leaves delete confirmation in chat.

## Primary files

- `src/main/java/com/sassobullo/git4mc/Git4McGui.java`
- `src/main/java/com/sassobullo/git4mc/gui/GuiItems.java` only if a reusable styled-item helper is useful
- Focused GUI tests and `wiki/gui.md`

## Work

1. Apply the exact styled component to the TNT button without altering the item icon or action callback.
2. Add assertions for the exact text and red/bold style, plus existing non-primary-click and permission/confirmation tests.
3. Update GUI documentation and record real-client visual verification if available.

## Acceptance criteria

- The button displays exactly `DELETE REPOSITORY` in bold red uppercase text on the TNT item.
- No deletion occurs without the existing exact-name confirmation and all safety checks.
- Focused tests and the full Gradle suite pass; visual styling is not claimed verified without client evidence.

## Handoff notes

- Implemented 2026-12-31 (phase 1). The workspace TNT button (slot 26) now carries the exact display name `DELETE REPOSITORY` via `GuiItems.text("DELETE REPOSITORY", ChatFormatting.RED, ChatFormatting.BOLD)`; the explanatory lore, primary-left-click gating, operator level 2 check, exact-name chat confirmation, and exit-first safeguards are unchanged (delete confirmation stays in chat per task 49).
- Evidence: `Git4McGuiReleaseStyleTest.deleteButtonDisplaysBoldRedUpperCaseLabel` (asserts exact text, bold, red legacy color, preserved lore) — green in the 2026-12-31 focused GUI re-run; `Git4McDeleteAndOverworldTest` (9 tests, confirmation/safety flows) also green in that run.
- Pending: full-suite rerun after reconciliation; visual styling verification is real-client only (task 41) — the unit test proves the component, not the rendered glyphs; `wiki/gui.md` mention deferred to the final documentation reconciliation.
