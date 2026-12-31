# 39 — Consolidate menu and gui; keep `gui`

**Status:** Complete (2026-12-31) — source: GitHub issue #11 "Menu e gui fanno la stessa cosa".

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

- **Decision: `menu` removed entirely** (no hidden alias). Rationale: the task goal and the source issue both ask for a single GUI command ("tieni gui: è più carino"); the project is in a pre-release breaking-change window where removal is explicitly acceptable; a hidden alias would keep dead registration code, keep `menu` in tab-completion's parseable surface, and perpetuate the duplication the issue reports. Nothing functional is lost — the bare `/git4mc` and `/g4m` roots and `/git4mc gui` / `/g4m gui` all still open the GUI through the unchanged `openGui` → `Git4McGui.openRootMenu` path.
- **What changed:**
  - `Git4McCommands.commandTree`: removed the `menu` literal registration; `gui` is now the single GUI command. Because both roots come from the one `commandTree(rootName, ...)` factory, the removal applies to `/git4mc` and `/g4m` automatically; the bare root (`rootCommand`) and the task 29 player/console routing are untouched. Help text already listed only `help | gui`, so no help change was needed.
  - `Git4McGui.openRootMenu` javadoc updated to reflect that only the bare root and `gui` route through it.
  - `Git4McCommandsAliasTest`: added `menuSubcommandIsRemovedFromBothRoots` — asserts `menu` is unregistered under both roots, `gui` remains under both, `git4mc menu`/`g4m menu` fail to parse, and `menu` is absent from root-level tab-completion suggestions for both roots.
  - `wiki/commands.md`: the `gui` row no longer mentions `menu` (notes the task 39 removal); the verification-status paragraph drops the `gui`/`menu` pairing and documents the new test.
  - `wiki/gui.md`: intro no longer calls `menu` an alias and no longer says "both `gui`/`menu` spellings".
- **Task 29 behavior preserved:** bare `/git4mc` and `/g4m` still open the GUI for players (pool-dimension workspace menu, else main menu) and help for non-players — verified by the unchanged `Git4McCommandsRootTest`, `Git4McCommandsAliasTest`, and `Git4McPlayerRoutingTest` suites, all green.
- **Tests (Java 25 toolchain, local Gradle):**
  - Focused: `./gradlew test --tests '...Git4McCommandsAliasTest' --tests '...Git4McCommandsRootTest'` → BUILD SUCCESSFUL (alias 8 tests incl. the new one, root 4 tests, 0 failures).
  - Full: `./gradlew test` → BUILD SUCCESSFUL; 26 suites, 220 tests, 0 failures, 0 errors, 0 skipped (was 219; +1 new regression test).
- **Files touched:** `src/main/java/com/sassobullo/git4mc/Git4McCommands.java`, `src/main/java/com/sassobullo/git4mc/Git4McGui.java` (javadoc only), `src/test/java/com/sassobullo/git4mc/Git4McCommandsAliasTest.java`, `wiki/commands.md`, `wiki/gui.md`, `tasks/39-menu-gui-consolidation.md`, `tasks/README.md` (index row + test count).
- **Remaining risk:**
  - Breaking change for anyone who typed `/git4mc menu` or `/g4m menu`: it now fails to parse with Brigadier's unknown-argument error. Acceptable in the pre-release window per the task; the changelog has no "Unreleased" section yet, so the breaking note belongs to the next release's changelog entry (0.2.0 is already published and was left untouched).
  - Task 37 (history/log consolidation) touches `Git4McCommands.java` later; this change removed only the `menu` registration and touched no history/log code, so the overlap is clean.
  - GUI behavior itself is unchanged and remains client-dependent (statically reviewed/unit-tested only, per the standing verification status in `wiki/commands.md`).