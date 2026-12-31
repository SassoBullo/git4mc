# 38 — Delete a repository and return to the overworld

**Status:** Open (captured 2026-12-31) — source: GitHub issue #10 "Elimina ed uscire repo". Contains two distinct sub-features.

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

- _To be filled by the implementing agent: what changed, tests run, remaining risk._