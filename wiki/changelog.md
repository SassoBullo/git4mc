# Changelog

## 0.1.1 — singleplayer compatibility

- Changed the Fabric metadata environment from `server` to `*` so Fabric Loader also initializes the mod on the integrated server used by singleplayer. The repository, command, chest-GUI, workspace, release, and export logic remains server-side.
- Added a task handoff and documentation for the packaging rule; the 0.1.1 artifact is built with the same Java 25 / Fabric 26.3 toolchain and full test suite as 0.1.0.

## 0.1.0 — initial release

- Implemented the `/git4mc` command tree and server-side chest GUI equivalents, including quoted-phrase syntax for slash-containing release names.
- Added save-backed JGit repositories, commits, checkouts, and local annotated-tag releases. Release export and loading resolve the exact `refs/tags/<name>` path, so a same-named branch cannot override a release.
- Added persistent workspaces in the shared `git4mc:workspace` dimension. Workspace initialization only lays its foundation when the region is truly empty — exact vanilla air at every position and no block entities — and releases the slot assignment when it refuses.
- Added sparse vanilla structure snapshots: only exact vanilla-air records are omitted, so cave air, void air, and modded air-like states survive capture and restore unchanged.
- Added a separate dense schematic-export path: an explicit record for every position of the exported volume, omitted positions filled with exact vanilla air only, with separate uncompressed (512 MiB) and compressed (128 MiB) quotas enforced after expansion.
- Gave exports deterministic `<repository>-<revision>-<hash>.nbt` filenames: a SHA-256 hash over the repository name, the revision key, and the exported bytes, so distinct revisions or content never reuse a filename.
- Hardened snapshot restore: every validation runs before the first destructive write; entity UUID preflight rejects duplicates and collisions with entities that clearing will not discard; incomplete cross-boundary rider trees are conservatively omitted; riders are restored recursively with verified registration. Players are excluded from snapshots and destructive operations relocate them before clearing.
- Made persistent-state writes atomic-only and release loading transactional between the workspace and `build.snapshot`.
- Added optional HTTP downloads and direct manual file delivery; loopback-only binding is enforced in configuration and at bind time, and an invalid persisted configuration leaves the listener disabled instead of binding.
- Added root `AGENTS.md` with compact agent operating instructions linked from the wiki and task queue.
- Verification: 117 unit tests green on a clean Java 25 build; the console-runnable command surface, export/download byte-fidelity, entity-only restore with riders, and restart persistence were runtime-verified on a fresh isolated server. Client-dependent GUI, chat-prompt, and teleport behavior is statically reviewed only and pending real-client verification (see the [subagent guide](agent-guide.md) verification status).

### Project setup

- Created the Fabric 26.3 server-side mod scaffold.
- Added the Gradle wrapper and workspace-local Java setup notes.
- Added and bundled JGit.
- Created the initial English wiki structure.
- Configured the GitHub remote `SassoBullo/git4mc`.
- Added a subagent guide and a focused markdown task queue under `tasks/` for the remaining implementation and verification work.
- Fixed Gradle configuration-cache resource expansion.
