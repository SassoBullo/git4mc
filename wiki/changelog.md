# Changelog

## 0.2.0 — per-repository dimension workspaces

- Added the persistent per-repository dimension pool: 64 pre-registered dimensions (`git4mc:workspace_00`…`workspace_63`) on one refreshed 26.3 dimension type with an explicit shared overworld clock, assigned deterministically (SHA-256 with probing) and persisted in `dimension-metadata.tsv`; the legacy `workspace-layout.tsv` slot assignments remain readable for the legacy shared-workspace path.
- Added per-repository display icons: an operator-gated workspace-menu prompt stores the repository's icon block in the list (metadata state format v2; v1 files remain readable, and only the normalized block registry ID is persisted).
- Added runtime per-player repository selection, synchronized with each player's dimension on join, respawn, dimension change/teleport, and disconnect: the repository containing a player is always the repository selected by that player, and overworld, legacy, unassigned, or unknown dimensions clear the selection.
- Added per-player select and teleport: `select`/`use` and the GUI repository list select and teleport only the requesting player into the repository's pool dimension, safely initializing its bedrock foundation on first use; a failed operation never leaves selection and location inconsistent, and the defined no-selection destination is the overworld.
- Routed player commands and GUIs through per-player repository resolution (explicit argument → current pool repository dimension → the player's selection → an explicit "no repository selected" error); bare `/git4mc` opens the GUI — the resolved repository's workspace menu inside a pool dimension, otherwise the main menu — and `/g4m` is a complete alias of `/git4mc`. Console commands never consume a player's selection and keep the explicit-argument/server-default behavior; help text and the wiki document the split.
- Changed chat prompts to display `-` as the cancel token (the hidden `cancel` token is still accepted) and to use `none` for a release without notes.
- Replaced the workspace block palette with `bedrock`, `grass_block`, `dirt`, `stone`, `smooth_stone`, and `glass`.
- Added an explicit content-operation guard: capture, restore, reset, and block placement refuse pool-assigned repositories instead of silently operating on the legacy shared workspace dimension; navigation and Git-only operations are unaffected. Pool-workspace content operations are the next work item.
- Breaking: this release does not support existing shared-workspace saves — there is no migration and no silent fallback. Use a fresh save; legacy console operations still work when explicitly targeted.
- Verification: 219 unit tests across 26 suites green on a clean Java 25 build; the pool lifecycle, all 64 bundled dimensions, clock behavior, chunk laziness, and restart persistence were runtime-verified on fresh isolated dedicated servers (console scope), and the selection-sync wiring was verified for clean startup and shutdown. Client-dependent GUI, chat-prompt, teleport, and sky/clock rendering is statically reviewed or unit-tested only and pending real-client verification.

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
