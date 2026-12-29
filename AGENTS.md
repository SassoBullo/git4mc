# AGENTS.md

## Operating rules

- Use `tasks/` as the only work queue: one `NN-*.md` file per independently assignable item. Update its **Handoff notes** with verification evidence and remaining risk.
- When using subagents, assign one task file per agent and reconcile overlapping source edits before another agent continues in the same area.
- Keep `wiki/` updated when commands, storage, GUI, release, export, or HTTP behavior changes. `wiki/agent-guide.md` is the longer map; this file is the compact operating contract.
- Run `git status --short` before editing and preserve existing work; the handoff contained substantial uncommitted implementation.
- Do not commit or push unless explicitly asked; `tasks/15-review-publish.md` owns final review and publication.

## Build and test

Use the workspace-local Java 25 toolchain and Gradle cache:

```bash
export JAVA_HOME=/workspace/git4mc-tools/jdk25
export PATH="$JAVA_HOME/bin:$PATH"
export GRADLE_USER_HOME=/workspace/git4mc-tools/gradle-home
./gradlew test
./gradlew clean test jar
```

- Focused JUnit class: `./gradlew test --tests 'com.sassobullo.git4mc.workspace.BuildSnapshotTest'`.
- There is no CI, lint, formatter, or task-runner configuration; local Gradle verification is the source of truth.
- Runtime smoke tests must use a fresh isolated save under `/tmp/opencode/`; never reuse `/workspace/git4mc/run/world`.

## Runtime and repository gotchas

- This is a server-side Fabric mod. `Git4Mc` only wires lifecycle; `Git4McCommands` and `Git4McGui` are the player-facing entry points; `Git4McService` is the save-backed façade.
- All world/level access must run on the server thread. Keep HTTP handler work filesystem-only.
- `GitChestMenu` consumes every container click; only a primary left-click may trigger an action.
- Persistent state lives below `<server-save>/data/git4mc/`. Repository workspaces are bounded 64 × 256 × 64 regions in the shared `git4mc:workspace` dimension.
- `build.snapshot` is the only tracked workspace file; historical reads use committed Git trees, not the working file.
- General ref resolution prefers a branch over a same-named tag. Release reads must use the exact `refs/tags/<name>` path.
- Players are excluded from snapshots; destructive operations relocate them before clearing.
- `build.snapshot` writes use atomic-only replacement (temp file + `ATOMIC_MOVE`, failures propagate). Release loading is transactional: `WorkspaceManager.restoreWorkspace` writes the new snapshot first and rolls back the previous bytes if world restoration fails; `CheckoutTransaction` covers checkout world/Git coordination.

## Build and format quirks

- JGit is bundled through the custom `jgitBundle` configuration because Loom `include` rejects its timestamped version. SLF4J is excluded because the Minecraft server supplies it.
- `processResources` expands `version` and `mod_id` into `fabric.mod.json`; be careful with `$` templates in resources.
- Repository snapshots are sparse gzip-compressed vanilla structure NBT (only exact vanilla-air records omitted; cave/void/modded air-like records retained); schematic export uses the separate dense path — an explicit record for every position of the exported volume, omitted positions filled with exact vanilla air only — with separate compressed/uncompressed quotas enforced after expansion. Do not conflate the two format paths.
- The HTTP listener is loopback-only and enforced in `SchematicHttpConfig` and again at bind time; a non-loopback persisted config disables the listener instead of binding.
- Keep `.gradle/`, `build/`, `run/`, `logs/`, and `.git4mc/` generated content out of commits.