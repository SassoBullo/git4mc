# 21 — `/g4m` command alias

**Status:** Complete (2026-12-29) — implemented and dispatcher-tested; real-client verification remains.

## Goal

Register `/g4m` as a complete alias of `/git4mc`, using one shared command implementation rather than duplicate command logic.

## Primary files

- `src/main/java/com/sassobullo/git4mc/Git4McCommands.java`
- `wiki/commands.md`
- Focused command-registration tests where practical.

## Work

- Refactor command-tree construction so both `git4mc` and `g4m` roots use the same suppliers and subcommands.
- Include bare-GUI behavior from task 20, all existing subcommands, suggestions, and permission requirements.
- Do not register `/g`; update help/documentation to mention both supported names.

## Acceptance criteria

- `/g4m help`, `/g4m block <block>`, and the other existing subcommands resolve to the same behavior as their `/git4mc` equivalents.
- Bare `/g4m` inherits the task 20 GUI behavior for players.
- Permission checks and tab completion are consistent between the two names.
- Focused tests or an explicitly recorded command-level smoke check pass.

## Handoff notes

- **Status:** Implemented (2026-12-29); dispatcher-level tests pass. Real-client verification of alias-driven menus/prompts remains separately tracked (same residual as task 20).
- **Dependency:** Built on task 20's bare-root behavior; nothing in task 20's `Git4McCommands.java` changes, `Git4McCommandsRootTest.java`, or `wiki/commands.md` rows was reverted or redone.
- **Implementation:** `Git4McCommands.register` now registers two roots from one factory: new package-private constants `COMMAND_NAME = "git4mc"` and `ALIAS_NAME = "g4m"`, and the former register body moved verbatim into `private static LiteralArgumentBuilder<CommandSourceStack> commandTree(String rootName, CommandBuildContext buildContext)`, which ends with `return root;` instead of `dispatcher.register(root)`. `register` calls `dispatcher.register(commandTree(COMMAND_NAME, buildContext))` and then the same factory with `ALIAS_NAME`, so each root gets a freshly built tree (Brigadier builders track their parent node and must never be attached twice) while every subcommand, suggestion supplier (`repositoryArgument`, `suggestReferences`, `suggestActiveReleases`, `suggestReleases`), the `LEVEL_GAMEMASTERS` requirement, and the task 20 `rootCommand` bare-GUI path are literally the same code for both names. No command logic was duplicated; `/g` is not registered. The parameter was renamed `rootName` because lambda bodies declare local `name` variables (release/load/export forms), which would otherwise shadow the enclosing parameter.
- **Help text:** `sendHelp` header is now `git4mc commands (operator level 2+); /g4m is a complete alias:` — it still contains the `git4mc commands` substring the task 20 tests assert, and mentions both supported names. `rootCommand` javadoc covers both roots.
- **Docs:** `wiki/commands.md` intro now states both roots are built from one shared tree and `/g` is deliberately not registered; a sentence above the repository-names paragraph notes every `/git4mc` row also applies to `/g4m`; the verification-status paragraph records the `Git4McCommandsAliasTest` coverage.
- **Tests:** New `Git4McCommandsAliasTest` (7 tests, same mocked-server/`@TempDir` pattern as `Git4McCommandsRootTest`): both roots registered with identical subtree shape at every depth and no `g` child; bare `/g4m` from a player source calls `ServerPlayer.openMenu` exactly once like `/g4m gui` and never sends help; bare `/g4m` from console returns help mentioning both names without `getPlayerOrException`; `/g4m help` stays help-only for console and players; `g4m repositories`/`g4m repos`/`git4mc repositories` all dispatch through the shared service logic (empty-repository message three times); a `NO_PERMISSIONS` source is rejected at `g4m`, `g4m gui`, and `g4m help`; root-level and nested (`http`) tab-completion suggestion sets are equal for both names.
- **Verification commands:**
  ```bash
  export JAVA_HOME=/workspace/git4mc-tools/jdk25
  export PATH="$JAVA_HOME/bin:$PATH"
  export GRADLE_USER_HOME=/workspace/git4mc-tools/gradle-home
  cd /workspace/git4mc
  ./gradlew test --tests 'com.sassobullo.git4mc.Git4McCommandsAliasTest' --tests 'com.sassobullo.git4mc.Git4McCommandsRootTest'  # 11 tests, 0 failures
  ./gradlew test                                                          # 128 tests, 0 failures/errors
  ```
- **Remaining risk:** The tests observe dispatcher-level parity and `openMenu` dispatch, not rendered menus or chat prompts reached through `/g4m`; those still need real-client verification (no Minecraft client exists in this environment, per the task 20 note). In-game tab completion was verified only through the Brigadier suggestion API, not the client's completion UI. The runtime smoke tests were not re-run for this task; per AGENTS.md they must use a fresh isolated save under `/tmp/opencode/`, never `run/world`.