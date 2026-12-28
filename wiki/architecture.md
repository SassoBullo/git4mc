# Architecture

## Target

- Minecraft Java Edition **26.3**
- Fabric Loader **0.20.1**
- Java **25**
- Server-side mod with mod ID `git4mc`

## Planned modules

1. **Repository manager**: creates and stores repositories inside the Minecraft server save.
2. **Git engine**: uses JGit for commits, history, tags, and checkouts without requiring a system Git installation.
3. **Build workspace**: presents the active repository as an isolated void build area.
4. **Commands and chest GUIs**: exposes the same operations through server commands and vanilla inventory screens.
5. **Local releases**: immutable named snapshots with tags, notes, loading, and schematic export.
6. **Schematic delivery**: optional HTTP download and an optional small client downloader.

## Storage decision

Repository data will be stored under the server save, not in the mod jar or in a client folder. The exact on-disk layout will be documented here when implemented.

## Isolation decision

The preferred result is a separate void workspace for each repository. A single active void workspace with repository switching is an acceptable first implementation; a dedicated dimension per repository can follow.

## Security

SSH private keys and GitHub credentials must never be committed or included in the wiki. The development SSH key is stored outside the repository in `/workspace/git4mc-secrets`.
