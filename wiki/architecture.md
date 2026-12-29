# Architecture

## Runtime

- Minecraft Java Edition **26.3**
- Java **25**
- Fabric Loader **0.20.1** and mod ID `git4mc`
- The Fabric metadata environment is `*`, so the mod also initializes on the integrated server used by singleplayer. All repository and world logic remains server-side; a dedicated server needs no client mod, while singleplayer uses the same jar in the client's `mods` directory.
- No system Git installation is required

## Current modules

1. **Commands and chest GUIs**: `Git4McCommands` and `Git4McGui` expose repository, Git, workspace, release, export, HTTP, and block operations.
2. **Server service**: `Git4McService` connects those interfaces to state in the current server save.
3. **Repository manager**: `RepoManager` and `SnapshotStore` use embedded JGit for commits, history, tags, status, and checkouts.
4. **Workspaces**: `WorkspaceManager` and `WorkspaceLayout` assign persistent regions in one shared `git4mc:workspace` dimension.
5. **Snapshots**: `BuildSnapshot` captures and restores sparse vanilla structure-template NBT.
6. **Delivery**: exports are written as `.nbt` files and can optionally be served by the read-only HTTP listener.

The [subagent guide](agent-guide.md) contains the source-directory map and responsibility boundaries. The [task index](../tasks/README.md) tracks the separately assignable snapshot, transaction, HTTP, test, runtime, and publication work items; all tasks (01–15) are complete, and task 15 performed the final review and publication.

## Save-backed storage

The typical layout below `<world>/data/git4mc/` is:

```text
http.properties                 persisted HTTP configuration
repositories/
  .git4mc/
    active-repository          selected repository
    workspace-layout.tsv       stable repository-to-region assignments
  <repo>/
    .git/                      JGit metadata and local release tags
    build.snapshot             working-tree vanilla structure NBT
schematics/
  <repo>-<revision>-<hash>.nbt   exported structure templates
```

Optional files and directories are created on first use. Repository data, releases, snapshots, exports, and configuration survive restarts and are not stored in the mod jar or a client folder.

Each repository occupies a stable, non-overlapping **64 × 256 × 64** region in the shared workspace dimension; separate dimensions per repository are not used. The bundled dimension data requires `min_y=0` and `height=256`.

## Snapshots and security

Repository snapshots use sparse vanilla structure data rather than full chunk copies: only exact vanilla-air records are omitted, so cave air, void air, and modded air-like states are retained. Schematic exports use a separate dense format path with their own size quotas (see [Releases and schematics](releases-schematics.md)). Restore validates the incoming snapshot and preflights entity UUIDs and cross-boundary rider trees before any destructive write; players are excluded from snapshots and destructive operations relocate them before clearing. Commands and sensitive GUI actions require operator level 2. HTTP is disabled by default; the listener is loopback-only (`127.0.0.1`) and enforced in configuration and at bind time.
