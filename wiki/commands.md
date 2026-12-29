# Commands

The implemented command root is `/git4mc`. Every command requires operator permission level 2. The GUI, chat-prompt forms, and `/git4mc block` require a player.

| Command | Purpose |
| --- | --- |
| `/git4mc` or `/git4mc help` | Show command help. |
| `/git4mc gui` or `/git4mc menu` | Open the main chest GUI. |
| `/git4mc init <repo>` | Create or open a repository and initialize/select its workspace without erasing an existing build. Alias: `/git4mc create <repo>`. |
| `/git4mc repositories` | List repositories and mark the active one. Alias: `/git4mc repos`. |
| `/git4mc select <repo>` | Select an existing repository and initialize its region on first use. Alias: `/git4mc use <repo>`. |
| `/git4mc active` | Show the active repository and working-tree status. Alias: `/git4mc status`. |
| `/git4mc commit [message...]` | Capture and commit the active workspace. Without a message, prompt the player in chat. |
| `/git4mc log` | List commits reachable from `HEAD`, newest first. Alias: `/git4mc history`. |
| `/git4mc checkout <ref>` | Check out a commit, branch, tag, or revision and restore the active workspace. A checkout that conflicts with uncommitted workspace changes is refused by JGit's conflict guard (`Checkout conflict with files: …`) by design; commit or resolve the conflict first. |
| `/git4mc release <name> [notes...]` | Create an annotated release tag at the current `HEAD`. Any valid tag name is accepted, including names that collide with top-level aliases such as `create` (the name argument is the only child of `release`, so no literal shadows it). |
| `/git4mc release` | Prompt the player for a release name and notes; `-` means no notes. |
| `/git4mc releases` | List releases in the active repository. |
| `/git4mc load-release <name>` | Restore a release into the active workspace without changing `HEAD`. |
| `/git4mc load-release <repo> <name>` | Load a release into an explicitly named repository. |
| `/git4mc export-schematic` | Capture and export the active workspace without committing it. |
| `/git4mc export-schematic <repo>` | Capture and export a repository's current workspace. |
| `/git4mc export-schematic <repo> <ref>` | Export the snapshot stored at a commit, branch, tag, or revision. The first argument is always the repository. |
| `/git4mc export-release <name>` | Export the snapshot stored at the exact release tag in the active repository. |
| `/git4mc export-release <repo> <name>` | Export the exact release tag in an explicitly named repository, without letting a same-named branch override it. |
| `/git4mc http enable [port]` | Enable HTTP downloads on the configured port (initially 8080), or on the supplied port from 0 to 65535. Port 0 requests an available port. |
| `/git4mc http disable` | Stop the HTTP listener and persist the disabled configuration. |
| `/git4mc http status` | Show configured/running state, host, and port. |
| `/git4mc block <block>` | Place a block state directly beneath the player, restricted to the active workspace region; the player must be inside that region. |

Repository names are single path components containing only letters, digits, `.`, `_`, and `-`, and cannot start with `.`. The workspace/ref export command is `export-schematic`, not `schematic`; exact release export uses `export-release`. Exported files are named `<repository>-<revision>-<hash>.nbt` under `<world>/data/git4mc/schematics/`, where the hash covers the repository, the revision key (`workspace`, `ref:<ref>`, or `release:<name>`), and the exported bytes, so distinct revisions or content never reuse a filename.

Slash-containing release names are valid Git tag names. The release-name argument is a Brigadier quotable phrase, so such names must be quoted (for example, `/git4mc load-release "release/1.0"`); unquoted, the command cannot run. See [Releases and schematics](releases-schematics.md) for snapshot and download behavior, [Chest GUI](gui.md) for menu equivalents, and [the task index](../tasks/README.md) for task status and handoff notes.

## Verification status

The console-runnable command surface was runtime-verified against a real isolated server with a fresh save (see the task 12 and task 14 handoff notes): `help`, `repositories`/`repos`, `init`/`create`, `select`/`use`, `active`/`status`, `log`/`history`, `commit <message>`, `checkout` (including the dirty-tree refusal), `release <name> [notes...]` (including quoted slash-containing names), `releases`, `load-release <name>` (including quoted slash-containing names), `export-schematic` in all three forms, `export-release <name>`, and `http enable <port>`/`disable`/`status`. The two-argument `load-release <repo> <name>` and `export-release <repo> <name>` forms and bare `http enable` were not individually observed at runtime; they dispatch to the same service methods as their observed forms.

The player-only surface has never been runtime-verified in this environment because no real Minecraft client exists. From the console, `/git4mc gui`/`menu`, the bare `commit` and `release` prompt forms, and `/git4mc block <block>` correctly require a player (`A player is required to run this command here`), but their in-game behavior — chest menus, chat prompts, and placement beneath the player — is statically reviewed only and pending real-client verification. See [Chest GUI](gui.md) and the [subagent guide](agent-guide.md) verification status.
