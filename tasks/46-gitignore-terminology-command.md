# 46 — Rename the ignore feature to `.gitignore` / `gitignore`

**Status:** Open — client-test feedback received 2026-12-31.

## Source

> instead of "ignored blocks" call it ".gitignore"

The user clarified that `.gitignore` is the display name, while the command typed by the user is `gitignore` (without a leading dot).

## Goal

Use `.gitignore` consistently as the user-facing feature name and expose the command subtree as `/git4mc gitignore` (and the identical `/g4m gitignore` alias), replacing the old `ignore` command surface.

## Current behavior

- The command subtree is `/git4mc ignore ...` and `/g4m ignore ...`.
- The workspace GUI uses `Block ignore filter` and `Ignored blocks` wording.
- Help, command documentation, and GUI documentation use the old terminology.

## Desired behavior

- Rename the typed command subtree to `gitignore`; remove the old `ignore` command entirely, with no hidden alias, as confirmed with the user and coordinated with the duplicate-command cleanup in task 52.
- Use `.gitignore` in menu titles, button names, lore, help, and documentation where the feature is described.
- Preserve all existing list/add/remove/clear behavior, per-repository routing, stale-ID handling, and operator permission level 2.
- Keep `/g4m` a complete alias: every renamed subcommand and suggestion must be available under both roots.

## Primary files

- `src/main/java/com/sassobullo/git4mc/Git4McCommands.java`
- `src/main/java/com/sassobullo/git4mc/Git4McGui.java`
- Command/GUI tests and `wiki/commands.md`, `wiki/gui.md`, `wiki/agent-guide.md` as applicable

## Work

1. Rename the command literals and update all user-facing strings and help text.
2. Update tests that assert old command names, old GUI titles, and old documentation terminology.
3. Coordinate with task 47's container redesign, task 48's entity presets, task 49's anvil inputs, and task 52's command consolidation so overlapping edits are reconciled.
4. Record the old-command removal in the changelog when the next release is prepared.

## Acceptance criteria

- `/git4mc gitignore ...` and `/g4m gitignore ...` provide the complete existing ignore functionality with operator level 2 enforcement.
- The old `ignore` command is removed entirely with no hidden alias: `/git4mc ignore` and `/g4m ignore` no longer parse, and `gitignore` is the only ignore command surface.
- The GUI and documentation consistently call the feature `.gitignore`.
- Focused tests and the full Gradle suite pass; no client-dependent claim is made without client evidence.

## Handoff notes

**Status (this agent):** command side was already completed earlier; this agent completed the GUI-side wording and documentation. Real-client rendering check pending (task 41 owns client verification).

### Command side (already done before this agent; `Git4McCommands.java` not edited here)
- `Git4McCommands.java` registers `Commands.literal("gitignore")` with no leftover `literal("ignore")`; both roots (`/git4mc` and `/g4m`) are built from the same tree, so `gitignore` is available under both with no hidden alias. Subcommands: `add`, `remove`, `clear` (plus `entities`, owned by task 48). Display name is `.gitignore`; typed command is `gitignore` (no leading dot), as the user confirmed.

### GUI side (completed by this agent)
- `Git4McGui.java`: workspace menu slot 24 changed from `Items.BARRIER` "Block ignore filter" to `Items.PAPER` ".gitignore"; the ignore menu is titled `.gitignore: <repo>`; add/remove/clear buttons, prompts, and all success/error messages use `.gitignore` (e.g. "Added <id> to the .gitignore of '<repo>'", "Cleared the .gitignore of '<repo>'"). The container-first list itself is task 47 (see its handoff notes).
- `wiki/gui.md`: section renamed to ".gitignore (ignore list)", workspace-menu summary line and the verification paragraph updated to the task 46/47 wording.
- `Git4McGuiRepositoryIconTest.java` (matches the owned glob `Git4McGui*Test.java`): added `Items.PAPER` to `bindIconGuiItemComponents` so the workspace menu (now rendering paper at slot 24) materializes in unit tests.

### Verification evidence
- Same toolchain as task 47 (`JAVA_HOME=/workspace/git4mc-tools/jdk25`, `GRADLE_USER_HOME=/workspace/git4mc-tools/gradle-home`) from `/workspace/git4mc`.
- `./gradlew test --tests 'com.sassobullo.git4mc.Git4McGuiBlockIgnoreTest'` — PASS (22 tests); asserts the new `.gitignore` wording across the menu title, buttons, prompts, and messages.
- Focused GUI set (`Git4McGuiRepositoryIconTest`, `Git4McGuiPaletteTest`, `Git4McLogHeadMarkerTest`, `Git4McPlayerRoutingTest`, `Git4McReleaseStyleTest`, `Git4McIgnoreCommandTest`, `Git4McDeleteAndOverworldTest`) — all PASS.
- `Git4McIgnoreCommandTest` (command side, not edited by this agent) already asserts the `.gitignore` display name and the removed `ignore` command, consistent with the completed command work.

### Remaining risk / pending
- Real-client rendering of the renamed labels and the new menu is not verified (no real client); statically reviewed only. Client verification is owned by task 41.
- Full Gradle suite was not run by this agent (focused classes only); the main agent should run the full suite after reconciliation.
- The changelog entry for the old `ignore` removal (work item 4) is deferred to the next release preparation. Do not commit/push.
