# 29 — Player routing and console compatibility

**Status:** Complete (2026-12-29) — player commands/GUIs route through per-player repository resolution (dimension → selection → explicit error), `/g4m` parity preserved, console keeps the explicit-argument/server-default policy, and content operations refuse pool-assigned repositories explicitly. Full suite green: 26 suites / 219 tests / 0 failures / 0 errors (baseline after task 28: 24 / 209).

## Goal

Route player commands and GUIs through the per-player repository context, preserve the complete `/g4m` alias, and define console behavior for the next release's intentional incompatibility with old shared-workspace saves.

## Primary files

- `src/main/java/com/sassobullo/git4mc/Git4McCommands.java`
- `src/main/java/com/sassobullo/git4mc/Git4McGui.java`
- `src/main/java/com/sassobullo/git4mc/Git4McService.java`
- `src/main/java/com/sassobullo/git4mc/workspace/WorkspaceManager.java`
- `wiki/commands.md`, `wiki/gui.md`, and focused tests

## Work

- Resolve a player's repository using explicit repository argument → current repository dimension → that player's UUID selection → a clear “no repository selected” error.
- When a player is inside a repository dimension, bare `/git4mc` and `/g4m` and the GUI should open that repository's workspace menu; outside a repository, use the main/display menu behavior.
- Wire select and teleport actions to task 28 so only the requesting player is teleported. Preserve operator permission checks and `/g4m` parity.
- Keep console commands independent of player selection: require an explicit repository or document a deliberate server default, and update help/documentation accordingly.
- Document that the next release does not support existing shared-workspace saves. Do not silently migrate, erase, or present old builds as empty; use fresh saves for verification.

## Acceptance criteria

- Player command and GUI resolution follows the required order and keeps selection synchronized with physical location.
- `/git4mc` and `/g4m` have identical player behavior, including bare-root GUI routing and select/teleport actions.
- Console commands never consume a player's selection and follow the documented explicit-repository or server-default policy.
- Old shared-workspace saves have an explicit incompatibility path rather than silent data loss; focused tests and the full Gradle suite pass.

## Handoff notes

- **Status:** Complete (2026-12-29). Implementation: `Git4McCommands` (package-private static resolution helpers `resolveRepository`, `resolvePlayerRepository`, `repositoryInPoolDimension`, `playerOf`; every repository-scoped command rewired; `select`/`use` player→`selectAndTeleport`, non-player→`selectWorkspace`; bare root/`gui`/`menu` share `Git4McGui.openRootMenu`; help text documents the split; suggestion helpers and the `repositories` marker never fail on an unresolvable player), `Git4McGui` (per-player main-menu resolution with click-time re-resolution; repository-list clicks and **Teleport to workspace** use `selectAndTeleport`), `WorkspaceManager` (`requireContentOperationsSupported` guard on `captureRegion`, `restoreWorkspace` before the first snapshot read/write, `restoreRegion`, `resetWorkspace`, and the repository-variant `placeBlockBeneath`; the guard skips legacy-only constructions without a metadata store). Untouched by design: snapshot/checkout/release machinery, `init` semantics, legacy paths, the `DimensionMetadata` storage format, and all shipped resources.
- **Console policy decision:** the console (and every non-player source) never consumes a player's selection; `select`/`use` from a non-player source remains the writer of the server-global default via `selectWorkspace`, and repository-scoped console commands fall back to `requireActiveRepository`. Documented in help text, `wiki/commands.md`, and `wiki/gui.md`.
- **Guarded operations and message:** capture, restore, reset, and block placement refuse pool-assigned repositories with `Repository '<name>' is assigned to pool dimension <id>; workspace content operations (capture, restore, reset, and block placement) still target the legacy shared workspace dimension and refuse to run for pool-assigned repositories`. Navigation (task 28 select/teleport) and Git-only operations are unaffected. No silent migration of old shared-workspace saves exists; the wiki states the intentional incompatibility.
- **Verification:** `./gradlew test` green — 26 suites / 219 tests / 0 failures / 0 errors (baseline 24 / 209); a final `./gradlew clean test jar` on the task 29 code also passed (BUILD SUCCESSFUL, `git4mc-0.1.1.jar` built). New `Git4McPlayerRoutingTest` (4 tests: resolution order dimension→selection→error, console independence incl. repository-list markers and the explicit no-default failure, per-player select/teleport vs console server default with caller-only teleport evidence, bare-root menu parity for both command names) and `WorkspaceContentGuardTest` (6 tests: exact guard message per entry point, non-destructive restore refusal, unassigned/legacy-manager skip, navigation unaffected). Updated pre-existing routing tests: `Git4McCommandsRootTest`/`Git4McCommandsAliasTest` (player UUID stubs for the new selection read), `Git4McGuiRepositoryIconTest` (repository click now expects `selectAndTeleport`), `Git4McReleasePromptTest` (player selection fixture for the per-player prompt resolution).
- **Smoke test:** not run for this task — the changed surface is player-side routing and a server-thread guard, and the new dispatcher/unit tests drive the real command tree, real service state files, and the real `selectAndTeleport` path against mocked levels. No isolated fresh-save console run was performed; `/workspace/git4mc/run/world` was never touched.
- **Dependency:** task 28's per-player select/teleport service behavior, as required; consumed unmodified.
- **Remaining risk:** no real client exists, so menu rendering, chat prompts, and actual player teleports remain statically reviewed and unit-tested only; real-client verification is still pending. Pool content wiring is tracked separately in task 40; any save migration remains optional later work — the guard is an explicit boundary, not a migration.
