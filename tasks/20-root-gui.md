# 20 — Bare command opens GUI

**Status:** Complete (2026-12-29) — implemented and dispatcher-tested; real-client verification remains.

## Goal

Make a player running bare `/git4mc` open the same GUI as `/git4mc gui`, while keeping console invocation safe.

## Primary files

- `src/main/java/com/sassobullo/git4mc/Git4McCommands.java`
- `src/main/java/com/sassobullo/git4mc/Git4McGui.java`
- `wiki/commands.md`
- Focused tests where the command registration can be tested without a client.

## Work

- Change the root command's player execution path to reuse the existing GUI opening method with the command build context.
- Preserve `/git4mc help` and the existing permission checks.
- For non-player command sources, retain help or return a clear player-required message; do not throw a player-only exception.
- Document the behavior and leave the `/g4m` alias to task 21.

## Acceptance criteria

- A player running `/git4mc` opens the same menu as `/git4mc gui`.
- `/git4mc help` remains unchanged, and console invocation does not crash.
- Operator permission requirements are unchanged.
- Focused tests or an explicitly recorded command-level smoke check pass; real-client GUI verification remains separately tracked.

## Handoff notes

- **Status:** Implemented (2026-12-29); dispatcher-level tests pass. Real-client menu verification remains separately tracked.
- **Implementation:** The root `git4mc` literal in `Git4McCommands.register` now executes a new `rootCommand(context, buildContext)`: when `CommandSourceStack.isPlayer()` it reuses the existing `openGui(context, buildContext)` — the same private path the `gui`/`menu` literals use, which calls `Git4McGui.openMainMenu(player, service, buildContext)` — and every other source (console, command blocks) receives `sendHelp(...)` and returns 1 instead of a `getPlayerOrException` error. `/git4mc help`, the root `LEVEL_GAMEMASTERS` requirement, and all subcommands are unchanged; no menu construction was duplicated. The `/g4m` alias is deliberately left to task 21.
- **Docs:** `wiki/commands.md` splits the former `/git4mc` or `/git4mc help` row: bare `/git4mc` opens the main GUI for players and falls back to command help for non-player sources; the verification-status paragraph records the new dispatch coverage.
- **Tests:** New `Git4McCommandsRootTest` registers the real command tree against a mocked `CommandBuildContext` and mocked sources (mocked-server/`@TempDir` pattern from `SchematicExportServiceTest`): player bare `/git4mc` calls `ServerPlayer.openMenu` exactly once, identically to `/git4mc gui`; console bare `/git4mc` returns help without touching `getPlayerOrException`; `/git4mc help` is unchanged for both source kinds; a non-operator source is rejected at the root and `Git4McCommands.canUse` is unchanged.
- **Verification commands:**
  ```bash
  export JAVA_HOME=/workspace/git4mc-tools/jdk25
  export PATH="$JAVA_HOME/bin:$PATH"
  export GRADLE_USER_HOME=/workspace/git4mc-tools/gradle-home
  cd /workspace/git4mc
  ./gradlew test --tests 'com.sassobullo.git4mc.Git4McCommandsRootTest'  # 4 tests, 0 failures
  ./gradlew test                                                          # 121 tests, 0 failures/errors
  ```
- **Dependency:** Task 21 will make the `/g4m` alias inherit this behavior by routing its root through the same `rootCommand` path.
- **Remaining risk:** The tests observe `openMenu` dispatch, not rendered menus; the actual chest GUI contents and interactions reached via the bare command still need real-client verification (no Minecraft client exists in this environment). The console bare-command output is the same help text as before this change, so console behavior is unchanged and unit-covered; it was not re-smoke-tested against a live server in this task.