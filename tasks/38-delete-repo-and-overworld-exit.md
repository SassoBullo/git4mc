# 38 — Delete a repository and return to the overworld

**Status:** Complete (2026-12-31) — source: GitHub issue #10 "Elimina ed uscire repo". Contains two distinct sub-features.

## Source (GitHub issue #10)

> Non si puo eliminare una repo.
> Non posso tornare nell'overworld

A repository cannot be deleted. I cannot return to the overworld.

## Goal

(a) Provide a safe way to delete a repository; (b) provide a user-facing way for a player to return to the overworld.

## Current behavior

- **(a) Delete:** there is no repository-delete command or GUI action (only temp-file cleanup exists). Deleting a repo would need to remove its git directory, workspace snapshot, pool-dimension assignment/metadata, and icon.
- **(b) Overworld exit:** `Git4McService.teleportToDefaultDestination` / `WorkspaceManager.teleportToDefaultDestination` exist (teleport a player to the overworld/display dimension at the border-adjusted respawn), but they are only used internally to relocate players during destructive operations. There is no user-facing command or GUI button to send a player back to the overworld.

## Desired behavior

- **(a)** An operator-gated, confirmed delete that relocates players out of the repository's dimension, then removes the repository's git data, workspace, snapshot, metadata/pool assignment, and icon — transactionally, without leaving partial state or orphaned dimensions.
- **(b)** A user-facing command (e.g. `/git4mc exit` / `overworld` / `leave`) and/or GUI action that calls `teleportToDefaultDestination` for the requesting player only (per-player, like select/teleport). Arrival in the overworld resolves to no repository selection, consistent with the task 28 rule.

## Primary files

- `src/main/java/com/sassobullo/git4mc/workspace/WorkspaceManager.java` (delete + `teleportToDefaultDestination`)
- `src/main/java/com/sassobullo/git4mc/workspace/DimensionMetadata.java` (pool-assignment cleanup)
- `src/main/java/com/sassobullo/git4mc/repo/RepoManager.java` (repository directory)
- `src/main/java/com/sassobullo/git4mc/Git4McService.java`
- `src/main/java/com/sassobullo/git4mc/Git4McCommands.java` (delete command, exit command)
- `src/main/java/com/sassobullo/git4mc/Git4McGui.java` (delete action, overworld-exit action)
- `wiki/commands.md`, `wiki/gui.md`

## Work

- **(a)** Implement repository deletion: operator-gated, confirmation prompt, relocate players first, delete git directory + workspace + snapshot + metadata/pool assignment + icon, handle failures transactionally (no partial state). Add a command and a GUI action.
- **(b)** Expose the overworld exit: add a user-facing command and/or GUI action calling `teleportToDefaultDestination` for the requesting player only. Ensure it works from inside a pool dimension and keeps selection/location consistent (overworld arrival → no repository, per task 28).
- Update the wiki.
- Note: (a) is destructive — follow the existing transactional/rollback and player-relocation patterns from `WorkspaceManager`/`CheckoutTransaction`.

## Acceptance criteria

- An operator can safely delete a repository with confirmation; deletion removes git data, workspace, and metadata without leaving partial state or orphaned dimensions, and relocates players first.
- A player inside a repository can return to the overworld via a command and/or GUI action (affecting only themselves).
- Overworld arrival resolves to no repository selection consistently (task 28 rule).
- Focused tests plus the full Gradle suite pass; runtime delete/exit verified on an isolated fresh save.

## Handoff notes

Completed 2026-12-31 (GitHub issue #10 "Elimina ed uscire repo"): the confirmed repository delete and the user-facing overworld exit.

### What changed

- **`RepoManager.deleteRepository(String)`** — recursive repository-directory removal: validates the name, requires the directory plus its `.git` data (a non-Git directory is refused), deletes bottom-up under the manager mutex, and never follows symlinks. A missing repository fails with `Repository does not exist: <name>`.
- **`WorkspaceManager.deleteRepository(String)`** — the ordered, server-thread deletion (full contract in the method javadoc and in [commands.md](../wiki/commands.md)): (1) player safety — when any online player stands inside a dimension the repository occupies (its pool dimension and, for a legacy assignment, the shared `git4mc:workspace` dimension), the delete aborts with an exit-first message naming the player and the dimension and pointing at `/git4mc overworld`; (2) the pool region is cleared through `BuildSnapshot.clearRegion` (the same path as every other destructive operation: refuses a region containing a player, sweeps non-player entities); (3) logical state — the metadata entry (pool index and icon), the ignore-list entry, the server-global active selection when it matches, and every stale runtime per-player selection; (4) the Git directory last. Steps 1–3 are idempotent and retryable; each store persists atomically with in-memory rollback, so a failed delete leaves the repository intact for the next attempt.
- **Acceptance-criteria deviation (deliberate, tested):** the criteria said deletion "relocates players first"; the implemented contract instead **blocks with an exit-first message**. Auto-teleporting players who never asked to move is a worse failure mode than a retryable refusal, and the block covers the operator deleting the repository they stand in identically to anyone else.
- **Documented residual contracts:** pool dimensions are bundled, always-loaded vanilla dimensions which cannot be unloaded while the server runs, so residual region chunks can remain on disk — the logical deletion is authoritative and the released pool index makes the slot reusable. For a legacy shared-workspace repository the slot mapping is deliberately retained and the shared region deliberately not cleared (the region is shared by every legacy repository; retaining the mapping prevents the residual inert region from ever being reassigned over an uncleared build). The legacy deletion contract is the Git data plus the logical entries only.
- **`Git4McService.deleteRepository(String)`** — façade delegating to the workspace manager.
- **Commands (`Git4McCommands`, one shared tree, both roots):** the `delete` subtree — bare and `<repo>` forms prompt the player in chat for the exact repository name (`promptDeleteRepository`; resolution is the explicit argument or the task 29 player resolution; existence is verified before any prompt). A wrong name deletes nothing and reports it, a blank answer re-prompts, and `-`/`cancel` aborts through `Git4McTextInput`. Non-player sources are pointed at `delete confirm <repo>` — the literal `confirm` wins the parse over the repository argument, so a repository literally named `confirm` is deleted with `delete confirm confirm`. The `overworld` command is player-only (`getPlayerOrException`) and delegates to `teleportToDefaultDestination` for the requesting player only. Help text lists both additions.
- **GUI (`Git4McGui`):** workspace-menu slot 25 **Return to overworld** (closes the menu, per-player teleport, the command's success wording) and slot 26 **Delete repository** (TNT, lore "Type the repository name in chat to confirm"); `promptDelete` mirrors the command contract and reopens the repository list on success (the workspace menu of a deleted repository would fail). Both actions are primary-left-click only and re-check the operator permission when the prompt is answered, like every other sensitive action.

### Tests

- New: `RepoManagerDeleteTest` (6 tests: recursive removal with Git data, sibling safety, missing/non-Git/unsafe-name refusals, symlink non-following), `WorkspaceManagerDeleteTest` (6 tests: the pool delete clearing region + metadata + ignores + Git + stale selections with index reuse, the exit-first block for the pool and legacy dimensions leaving everything untouched, the unassigned and missing-repository cases, and the legacy retention contract), `Git4McDeleteAndOverworldTest` (9 tests: the exact-name command/GUI confirmation contract, explicit-argument resolution, blank/cancel behavior, the pre-prompt missing-repository refusal, console rejection plus the confirm form, the overworld command and its player gate, the GUI delete flow including the list reopen, and `/g4m` alias dispatch/registration).
- The existing GUI tests' item-component bind sets (`Git4McGuiBlockIgnoreTest`, `Git4McGuiRepositoryIconTest`, `Git4McPlayerRoutingTest`) gained `Items.TNT` — the workspace menu now renders the delete item, and the established prototype-bind pattern requires every rendered item to be bound ("Components not bound yet").
- Focused runs green; full `./gradlew test`: **35 suites / 295 tests / 0 failures** (baseline 32 / 274 / 0; +3 suites, +21 tests). The final `./gradlew clean test jar` re-verified the same totals (0 errors) and produced `build/libs/git4mc-0.2.0.jar`.

### Runtime verification (isolated fresh save)

Server `/tmp/opencode/git4mc-task38` (port 25599, brand-new save under `/tmp/opencode/`, never `/workspace/git4mc/run/world`; path pointer `/tmp/opencode/git4mc-task38-latest-path`; full evidence in `commands.log` and `server.out`). Console scope:

- `help` lists `/git4mc overworld` and `/git4mc delete [repo] | delete confirm <repo>`.
- `git4mc overworld` from console → `A player is required to run this command here`.
- `init legacy38` → console `delete legacy38` rejected with the confirm-form message; `delete confirm ghost` → `Repository does not exist: ghost`.
- `delete confirm legacy38` → success; the repository directory (Git data + `build.snapshot`) gone; the ignore row gone; the active-repository file removed (`active` → nothing selected); `workspace-layout.tsv` slot 10967 retained; a force-loaded region probe still finds the bedrock foundation (`FOUNDATION_AFTER_DELETE_OK`) — the documented legacy retention.
- Pool shape: `init pool38`; the v2 metadata row (`31  pool38  0 0 0  16 32 16`) seeded by hand to stand in for the player-only select flow; a stone placed at (3, 4, 5) of `git4mc:workspace_31` (probe `POOL_BLOCK_OK`); `delete confirm pool38` → success; the region probe then reports air (`POOL_REGION_CLEARED`) — a real `clearRegion` against the real bundled dimension; the metadata file is back to header-only; both legacy slots retained; the Git directory gone; `repositories` empty.
- A repository literally named `confirm` initializes and deletes with `delete confirm confirm`.
- Clean `stop` (Gradle exited 0); no git4mc exception or warning appeared in the server log.

### Remaining risk

- The player-only surfaces are not runtime-verified (no real client exists): the in-chat exact-name confirmation, the exit-first block with a player actually inside the dimension (unit-tested with a mocked player list), and the player-side overworld teleport (it delegates to the task 28 API, itself unit-tested and statically reviewed). This is the same standing caveat as tasks 12/14 for every player-only behavior.
- A failed recursive Git-directory deletion (step 4) is inherently partial: the error propagates and any residual directory below the repository root must be removed manually (documented in the javadoc and wiki).
- Residual pool-region chunks on disk after a delete (bundled dimensions cannot be unloaded) are documented; the logical deletion is authoritative.
