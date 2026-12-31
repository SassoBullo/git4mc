# 37 — Consolidate history and log; keep `log` and rename GUI wording

**Status:** Complete (2026-12-31) — source: GitHub issue #9 "History e log fanno la stessa cosa".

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

- **Decision: `history` removed entirely** (no hidden alias). Rationale: mirrors the task 39 `menu` removal precedent; the source issue asks to keep `log` ("tieni log che è più carino"); the project is in a pre-release breaking-change window where removal is explicitly acceptable; a hidden alias would keep dead registration code, keep `history` in the parseable/tab-completion surface, and perpetuate the duplication the issue reports. Nothing functional is lost — `log` lists the same commits (newest first) through the unchanged `service.log` path, and both roots (`/git4mc`, `/g4m`) share one tree factory so the removal applies to both automatically.
- **What changed:**
  - `Git4McCommands.commandTree`: removed the `history` literal registration; `log` is now the single commit-listing command. The `historyCommand(name)` helper was renamed to `logCommand()` (no name parameter) with its body unchanged. Help text line is now `/git4mc commit [message...] | log`.
  - `Git4McGui`: user-facing wording renamed to log terminology — both **Commit history** buttons (main menu slot 14, workspace menu slot 12) now read **Commit log**; the paginated list title is now **Log: <repo>** (was **History: <repo>**); the empty-list tooltip now reads "Commit the workspace before checking out log entries"; the schematic-export tooltip now reads "Choose a commit from the log". The internal entry point was renamed `openHistory` → `openLog` (all call sites updated); the list behavior (newest-first commits, click-to-checkout, refresh after checkout) is unchanged.
  - `Git4McCommandsAliasTest`: added `historySubcommandIsRemovedFromBothRoots` — asserts `history` is unregistered under both roots, `log` remains registered and suggested under both, `git4mc history`/`g4m history` fail to parse, `history` is absent from root-level suggestions, and the help text lists `/git4mc commit [message...] | log` while mentioning `history` nowhere.
  - `wiki/commands.md`: the `log` row no longer advertises `history` as an alias (notes the task 37 removal); the historical runtime-verification sentence clarifies `history` was removed by task 37; the verification-status paragraph documents the new test.
  - `wiki/gui.md`: slot 14 row now reads "Commit log" with command equivalent `log`, `checkout`; "history browsing" → "log browsing"; pagination paragraph uses log wording and names `Git4McGui.openLog`; verification-status paragraph documents the task 37 wording change.
- **Task 39 work preserved:** the `menu` removal, its regression test, and the wiki notes from task 39 are untouched; this change stacks on top.
- **Note for task 34 (HEAD marker):** the methods it targets were renamed by this task — `Git4McCommands.historyCommand` is now `Git4McCommands.logCommand`, and `Git4McGui.openHistory` is now `Git4McGui.openLog`. The task 34 file still references the old names; grep for the new ones.
- **Tests (Java 25 toolchain, local Gradle):**
  - Focused: `./gradlew test --tests '...Git4McCommandsAliasTest' --tests '...Git4McCommandsRootTest' --tests '...Git4McGuiRepositoryIconTest'` → BUILD SUCCESSFUL, 0 failures.
  - Full: `./gradlew test` → BUILD SUCCESSFUL; 26 suites, 221 tests, 0 failures, 0 errors, 0 skipped (was 220; +1 new regression test).
- **Files touched:** `src/main/java/com/sassobullo/git4mc/Git4McCommands.java`, `src/main/java/com/sassobullo/git4mc/Git4McGui.java`, `src/test/java/com/sassobullo/git4mc/Git4McCommandsAliasTest.java`, `wiki/commands.md`, `wiki/gui.md`, `tasks/37-history-log-consolidation.md`, `tasks/README.md` (index row + test count).
- **Remaining risk:**
  - Breaking change for anyone who typed `/git4mc history` or `/g4m history`: it now fails to parse with Brigadier's unknown-argument error. Acceptable in the pre-release window per the task; the breaking note belongs to the next release's changelog entry.
  - GUI wording is statically reviewed/unit-locked only; actual chest rendering remains client-dependent (standing verification status in `wiki/commands.md`). The renamed `openLog`/`logCommand` internals have no external callers (verified by grep), so no hidden compile-time dependents.
  - Task 34 will touch `logCommand`/`openLog` next; the renames are documented above to avoid confusion.