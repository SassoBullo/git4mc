# 37 — Consolidate history and log; keep `log` and rename GUI wording

**Status:** Open (captured 2026-12-31) — source: GitHub issue #9 "History e log fanno la stessa cosa".

## Source (GitHub issue #9)

> I comandi /git4mc history e /git4mc log fanno la stessa cosa.
> Tieni log che è più carino. Cambia history in log anche nella GUI

The commands `/git4mc history` and `/git4mc log` do the same thing. Keep `log` because it is prettier. Change `history` to `log` in the GUI too.

## Goal

Remove the duplicated `history`/`log` behavior — keep `log` as the command — and rename the GUI "history" wording to "log".

## Current behavior

- `Git4McCommands` registers both `log` and `history` through `historyCommand(name)` — identical behavior (both call `service.log` and print the same output).
- The GUI uses "Commit history" buttons and a "History: <repo>" title (`openHistory`).
- Help text lists "log | history" (`/git4mc commit [message...] | log | history`).

## Desired behavior

- `log` is the single user-facing command.
- `history` is removed, or kept as a hidden compatibility alias (decide given the pre-release breaking window; removal or an undocumented alias is acceptable — record the decision).
- GUI wording changes from "history" to "log" (e.g. "Commit log", "Log: <repo>").
- Help text and wiki updated.

## Primary files

- `src/main/java/com/sassobullo/git4mc/Git4McCommands.java` (`historyCommand`, command-tree registration, help text)
- `src/main/java/com/sassobullo/git4mc/Git4McGui.java` (`openHistory` title/labels, "Commit history" buttons)
- `wiki/commands.md`, `wiki/gui.md`

## Work

- Decide whether to remove `history` entirely or keep it as a hidden alias; document the decision.
- Keep `log` as the canonical command.
- Rename GUI "Commit history"/"History:" wording to "log" terminology.
- Update help text and the wiki.
- Coordinate with task 39 (menu/gui consolidation) and task 34 (HEAD marker) — all touch the command tree / history GUI; avoid overlapping edits.

## Acceptance criteria

- `log` remains the command; `history` no longer presents duplicated behavior (removed or hidden alias per the recorded decision).
- The GUI uses "log" wording instead of "history".
- Help text and wiki are consistent.
- Focused tests plus the full Gradle suite pass.

## Handoff notes

- _To be filled by the implementing agent: what changed, tests run, remaining risk._