# 39 — Consolidate menu and gui; keep `gui`

**Status:** Open (captured 2026-12-31) — source: GitHub issue #11 "Menu e gui fanno la stessa cosa".

## Source (GitHub issue #11)

> /git4mc menu e /git4mc gui fanno la stessa cosa.
> tieni gui: è più carino

`/git4mc menu` and `/git4mc gui` do the same thing. Keep `gui`: it is prettier.

## Goal

Remove the duplicated `menu`/`gui` commands — keep `gui`.

## Current behavior

- `Git4McCommands` registers both `gui` and `menu`, both executing `openGui` (identical).
- The bare root also calls `openGui` (task 29).
- Help text lists "/git4mc help | gui" (it does not mention `menu`).

## Desired behavior

- `gui` is the single user-facing command.
- `menu` is removed, or kept as a hidden compatibility alias (decide given the pre-release breaking window; removal or an undocumented alias is acceptable — record the decision).
- The bare root continues to open the GUI.
- Help text and wiki consistent.

## Primary files

- `src/main/java/com/sassobullo/git4mc/Git4McCommands.java` (command-tree `gui`/`menu` registration, help text)
- `wiki/commands.md`, `wiki/gui.md`

## Work

- Decide whether to remove `menu` entirely or keep it as a hidden alias; document the decision.
- Keep `gui` as canonical; the bare root continues to open the GUI.
- Update help text and the wiki.
- Coordinate with task 37 (history/log consolidation) — both touch the command tree; avoid overlapping edits.

## Acceptance criteria

- `gui` remains the command; `menu` no longer presents duplicated behavior (removed or hidden alias per the recorded decision).
- Bare `/git4mc` still opens the GUI for players.
- Help text and wiki are consistent.
- Focused tests plus the full Gradle suite pass.

## Handoff notes

- _To be filled by the implementing agent: what changed, tests run, remaining risk._