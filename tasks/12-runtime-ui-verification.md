# 12 — Runtime UI verification

**Status:** Complete (2026-12-29) — console-runnable scope verified on a real isolated server; no client exists in this environment, so all client-dependent steps are statically reviewed only and are listed as remaining risk below.

## Goal

Exercise the player-facing behavior that unit tests cannot prove without a real Minecraft server/client.

## Primary files

- `src/main/java/com/sassobullo/git4mc/Git4McCommands.java`
- `src/main/java/com/sassobullo/git4mc/Git4McGui.java`
- `src/main/java/com/sassobullo/git4mc/Git4McTextInput.java`
- `src/main/java/com/sassobullo/git4mc/workspace/WorkspaceManager.java`

## Work

- In a fresh isolated server save, verify `/git4mc` help and operator permission checks.
- Open chest menus and test primary left-clicks, pagination, Back controls, and consumption of non-action container clicks. Other click types must not trigger actions.
- Verify chat prompts for commit messages, refs, release names/notes, custom block states, and HTTP ports, including cancel and disconnect behavior.
- Verify `/git4mc block <block>` places beneath the player only inside the active bounded workspace.
- Verify teleportation and player return/restoration during destructive operations, including a player whose original position is no longer safe.
- Verify entity-only restore and a complete rider tree on a real server, if the test environment permits.

## Acceptance criteria

- Record the commands/clicks performed and observed results in the handoff notes.
- No real-client verification is claimed from unit tests alone.
- Any unavailable client-dependent step is explicitly listed as remaining risk.

## Handoff notes

- Use a fresh `run/world` outside `/workspace/git4mc/run/world`; do not reuse the older smoke save.

### Handoff notes (task 12 runtime verification, 2026-12-29)

- Environment: fresh isolated server save at `/tmp/opencode/git4mc-runtime.aQ9bnn/project/run/world` (project copy launched with `./gradlew runServer --no-daemon`, FIFO-driven console, offline mode, port 25597). Evidence preserved in that directory: `server-console-session1.log`, `server-console.log` (session 2), `commands.log`, `run-latest-session1.log`, `pre/post-restart-files.txt`, `http-headers.txt`.
- Console-runnable `/git4mc` surface exercised (all on the real server, all observed):
  - `git4mc help` lists the command set; `git4mc repositories` on a fresh save reports none; `git4mc init smoke` + `git4mc active` create/select the first repository.
  - Capture/commit: `git4mc commit foundation` → `2606bc5cb603`; later `commit upgrade` → `16908981aba9`; `commit dirty-sync` → `d8d3f851ab25`; `git4mc log` shows the history.
  - Release load: after destructive edits, `git4mc load-release v1` restored stone (`V1_STONE_RESTORED`) and removed planks (`PLANKS_GONE`).
  - Checkout: `git4mc checkout HEAD~1` on a dirty tree failed with `Git operation failed for repository 'smoke': Checkout conflict with files:` — this is the designed JGit dirty-checkout guard (matches existing unit tests), not a bug. After committing the dirty state, `checkout HEAD~1` succeeded (`Checked out 16908981aba9 and restored the active workspace.`, `UPGRADE_RESTORED_VIA_CHECKOUT`) and `checkout master` returned to `d8d3f851ab25` (`BACK_TO_FOUNDATION`).
  - Multi-repo: `git4mc init beta` created a second repository; `git4mc repositories` listed both; `git4mc select smoke`/`select beta`/`active` worked; layout TSV confirmed slots `1237 smoke` and `62542 beta`.
  - Slash-containing release names: `git4mc release "release/1.0" slash named release` created the tag; unquoted `git4mc load-release release/1.0` was rejected by the command parser (`Incorrect argument for command ...` — expected for a slash-containing single argument); quoted `git4mc load-release "release/1.0"` succeeded and HEAD stayed on `refs/heads/master`.
  - Player-only commands (`git4mc commit`, `git4mc gui`, `git4mc block stone`, `git4mc release`) run from console all returned `A player is required to run this command here`.
- Entity-only restore and rider-tree restore on the real server: permitted and verified. Summoned a cow and a chicken carrying a zombie passenger, committed (`entities`), created release `ents`, killed all entities (`COW_GONE`, `ZOMBIE_GONE`), then `git4mc load-release ents` restored cow, chicken, and zombie (`COW_RESTORED`, `CHICKEN_RESTORED`, `ZOMBIE_RESTORED`); `data get entity @e[type=minecraft:chicken,limit=1] Passengers` confirmed the full zombie passenger NBT. All three entities also survived a full server restart (`COW_PERSISTED`, `RIDER_PERSISTED`).
- Workspace-dimension gotcha worth recording: `execute in git4mc:workspace` block checks silently no-op until the region chunks are force-loaded (`execute in git4mc:workspace run forceload add 27264 512 27327 575` made them reliable). An accidental overworld forceload during probing was removed.
- Noise vs failure distinction: JGit logged `/usr/bin/git config --system` exit 128 (`fatal: unable to read config file '/etc/gitconfig'`) and `Can't keep up!` tick warnings appeared during heavy operations; both are non-fatal environment noise, no mod failure followed.
- No production files were edited in this phase: no genuine runtime bug was found, so no `src/main/java/` changes were needed.
- Remaining risk — NOT verified at runtime because no real Minecraft client exists in this environment (static review of `Git4McGui`, `GitChestMenu`, `Git4McTextInput`, and `Git4Mc` wiring found consistent behavior, but this is not verification):
  - Chest GUI clicks: primary left-click actions, pagination, Back controls, and consumption of non-action container clicks.
  - Chat prompts for commit messages, refs, release names/notes, custom block states, HTTP ports, including cancel and disconnect behavior.
  - `/git4mc block <block>` placing beneath the player inside the active bounded workspace.
  - Teleportation and player return/restoration during destructive operations, including a player whose original position is no longer safe.
  - The empty-beta `git4mc log` branch: the command was sent after `select smoke` had already returned, so the empty-history response was not cleanly observed; do not claim it.
- The 0.3.0 release-specific real-client gate is tracked in task 41.
