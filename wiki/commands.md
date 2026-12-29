# Commands

The implemented command roots are `/git4mc` and its complete alias `/g4m` (task 21): both roots are built from one shared command tree, so every subcommand, suggestion, permission requirement, and the player/console resolution split below are identical for either name. `/g` is deliberately not registered. Every command requires operator permission level 2. The GUI, chat-prompt forms, and `/git4mc block` require a player.

## Repository resolution (task 29)

Repository-scoped commands resolve the repository they act on per source:

- **Players:** an explicit repository argument (forms that take one, such as `load-release <repo> <name>`) → the player's current pool repository dimension → that player's runtime selection (`/git4mc select`) → a clear `No repository selected: stand inside a repository workspace or select one with /git4mc select <repo>` error. A player inside an assigned pool dimension always resolves to that dimension's repository, even if their stored selection differs.
- **Console and other non-player sources:** the explicit repository argument, otherwise the server-global default written by `select`/`use` from a non-player source. The console never consumes any player's selection.
- **Content operations** — capture, restore, reset, and block placement — refuse repositories with a dimension-pool assignment explicitly (`… is assigned to pool dimension …; workspace content operations … refuse to run for pool-assigned repositories`) instead of silently operating on the legacy shared-workspace region. Navigation (select/teleport) and Git-only operations (log, release listing, committed-ref exports, release creation) are unaffected. This release does not support existing shared-workspace saves: there is no silent migration, and verification uses fresh saves.

| Command | Purpose |
| --- | --- |
| `/git4mc` | Open the GUI for players (same as `/git4mc gui`): inside an assigned pool repository dimension that repository's workspace menu, otherwise the main menu (task 29). Non-player sources such as the console receive the command help instead. |
| `/git4mc help` | Show command help. |
| `/git4mc gui` or `/git4mc menu` | Open the GUI with the same player routing as the bare root. |
| `/git4mc init <repo>` | Create or open a repository and initialize/select its workspace without erasing an existing build. Alias: `/git4mc create <repo>`. |
| `/git4mc repositories` | List repositories and mark the repository resolved for this source (players: their own; others: the server default). A player without a resolvable repository simply gets no marker. Alias: `/git4mc repos`. |
| `/git4mc select <repo>` | Players: select the repository for the requesting player only and teleport only them into its workspace (task 28 API); the server-global default is untouched. Console and other non-player sources: the repository becomes the new server default. Alias: `/git4mc use <repo>`. |
| `/git4mc active` | Show the repository resolved for this source and its working-tree status. Alias: `/git4mc status`. |
| `/git4mc commit [message...]` | Capture and commit the resolved workspace. Without a message, prompt the player in chat. |
| `/git4mc log` | List commits reachable from `HEAD`, newest first. Alias: `/git4mc history`. |
| `/git4mc checkout <ref>` | Check out a commit, branch, tag, or revision and restore the resolved workspace. A checkout that conflicts with uncommitted workspace changes is refused by JGit's conflict guard (`Checkout conflict with files: …`) by design; commit or resolve the conflict first. |
| `/git4mc release <name> [notes...]` | Create an annotated release tag at the current `HEAD`. Any valid tag name is accepted, including names that collide with top-level aliases such as `create` (the name argument is the only child of `release`, so no literal shadows it). |
| `/git4mc release` | Prompt the player for a release name and notes; `none` (case-insensitive) means no notes. |
| `/git4mc releases` | List releases in the resolved repository. |
| `/git4mc load-release <name>` | Restore a release into the resolved workspace without changing `HEAD`. |
| `/git4mc load-release <repo> <name>` | Load a release into an explicitly named repository. |
| `/git4mc export-schematic` | Capture and export the resolved workspace without committing it. |
| `/git4mc export-schematic <repo>` | Capture and export a repository's current workspace. |
| `/git4mc export-schematic <repo> <ref>` | Export the snapshot stored at a commit, branch, tag, or revision. The first argument is always the repository. |
| `/git4mc export-release <name>` | Export the snapshot stored at the exact release tag in the resolved repository. |
| `/git4mc export-release <repo> <name>` | Export the exact release tag in an explicitly named repository, without letting a same-named branch override it. |
| `/git4mc http enable [port]` | Enable HTTP downloads on the configured port (initially 8080), or on the supplied port from 0 to 65535. Port 0 requests an available port. |
| `/git4mc http disable` | Stop the HTTP listener and persist the disabled configuration. |
| `/git4mc http status` | Show configured/running state, host, and port. |
| `/git4mc block <block>` | Place a block state directly beneath the player, restricted to the player's resolved repository region; the player must be inside that region. Pool-assigned repositories refuse placement explicitly (content-operation guard). |

Every `/git4mc` row below also applies to `/g4m` (for example, `/g4m help`, `/g4m commit`, or `/g4m block <block>`), including the bare-root GUI behavior. Repository names are single path components containing only letters, digits, `.`, `_`, and `-`, and cannot start with `.`. The workspace/ref export command is `export-schematic`, not `schematic`; exact release export uses `export-release`. Exported files are named `<repository>-<revision>-<hash>.nbt` under `<world>/data/git4mc/schematics/`, where the hash covers the repository, the revision key (`workspace`, `ref:<ref>`, or `release:<name>`), and the exported bytes, so distinct revisions or content never reuse a filename.

Slash-containing release names are valid Git tag names. The release-name argument is a Brigadier quotable phrase, so such names must be quoted (for example, `/git4mc load-release "release/1.0"`); unquoted, the command cannot run. See [Releases and schematics](releases-schematics.md) for snapshot and download behavior, [Chest GUI](gui.md) for menu equivalents, and [the task index](../tasks/README.md) for task status and handoff notes.

## Verification status

The console-runnable command surface was runtime-verified against a real isolated server with a fresh save (see the task 12 and task 14 handoff notes): `help`, `repositories`/`repos`, `init`/`create`, `select`/`use`, `active`/`status`, `log`/`history`, `commit <message>`, `checkout` (including the dirty-tree refusal), `release <name> [notes...]` (including quoted slash-containing names), `releases`, `load-release <name>` (including quoted slash-containing names), `export-schematic` in all three forms, `export-release <name>`, and `http enable <port>`/`disable`/`status`. The two-argument `load-release <repo> <name>` and `export-release <repo> <name>` forms and bare `http enable` were not individually observed at runtime; they dispatch to the same service methods as their observed forms.

The player-only surface has never been runtime-verified in this environment because no real Minecraft client exists. From the console, `/git4mc gui`/`menu`, the bare `commit` and `release` prompt forms, and `/git4mc block <block>` correctly require a player (`A player is required to run this command here`), but their in-game behavior — chest menus, chat prompts, and placement beneath the player — is statically reviewed only and pending real-client verification. The bare `/git4mc` root (task 20) routes players to the GUI entry point and non-player sources to the command help; since task 29 that entry point opens the repository's workspace menu inside an assigned pool dimension and the main menu otherwise, for both command names. The task 29 resolution and routing — player dimension → selection → error order, console independence from player selection, per-player select/teleport versus the console server default, bare-root menu parity between `/git4mc` and `/g4m`, and the content-operation guard for pool-assigned repositories — is covered at dispatcher/unit level by `Git4McPlayerRoutingTest` and `WorkspaceContentGuardTest`. The `/g4m` alias (task 21) registers the same tree under a second root; dispatcher-level parity — identical subtree shape, bare-root GUI for players, console help mentioning both names, the operator permission gate, service-backed subcommand dispatch, and matching tab completion — is covered by `Git4McCommandsAliasTest`, and no `/g` root exists. The task 22 prompt tokens — every prompt displays `-` as its cancel token, `cancel` remains accepted case-insensitively as a hidden compatibility token, and the release-notes prompts use `none` (case-insensitive) for no notes — are covered at the prompt/dispatcher level by `Git4McTextInputTest` and `Git4McReleasePromptTest`; in-client chat consumption still needs real-client verification. See [Chest GUI](gui.md) and the [subagent guide](agent-guide.md) verification status.
