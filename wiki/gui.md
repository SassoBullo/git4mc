# Chest GUI

`/git4mc gui` (alias `/git4mc menu`) opens server-side vanilla chest menus. No custom client screen or resource pack is required. Operator level 2 is required to open menus, and repository, Git, and world actions are validated again when clicked.

## Main menu

| Slot | Action | Command equivalent |
| --- | --- | --- |
| 10 | Repositories: list, create, or select | `repositories`, `init`, `select` |
| 11 | Initialize repository | `init` / `create` |
| 12 | Select repository | `select` / `use` |
| 13 | Active repository and status | `active` / `status` |
| 14 | Commit history; click a commit to check it out | `log` / `history`, `checkout` |
| 15 | Releases; click a release to load it | `releases`, `load-release` |
| 16 | Commit workspace using a chat message | `commit` |
| 19 | Checkout a ref using chat | `checkout` |
| 20 | Create a release using chat | `release` |
| 21 | Export the workspace, a commit, or a release | `export-schematic`, `export-release` |
| 22 | Place a common or custom block state | `block` |
| 23 | Enable, disable, or inspect HTTP | `http` |
| 24 | Show command help | `help` |

Without an active repository, the main menu offers only repository creation/list/selection, HTTP controls, and help. The workspace menu also provides **Teleport to workspace** (GUI-only) and a direct **Export current workspace** action.

Repository, history, release, and export lists use six-row pages with 45 entries, previous/next page buttons at the first and last slots of the bottom row, and a Back item in slot 49. Clicking a history or release entry performs checkout or loading immediately.

## Click rules and prompts

Menu items are cosmetic. `GitChestMenu` consumes every container click and never runs the vanilla click logic, so items can neither be taken out of the GUI nor inserted into it, clicks on the player inventory are cancelled as well, and shift-click quick-move is disabled. Only a primary left-click on a chest slot (pickup, button 0) triggers the registered action; drags, double-clicks, middle-clicks, Q, number keys, and shift-clicks never perform a repository or world operation. Cancelled clicks re-sync the client so it cannot desync from the server state.

Repository names, commit messages, refs, release details, block states, and HTTP ports are requested through one-line chat prompts. Requesting a prompt closes the menu; the answer is consumed from chat and is not broadcast to other players. `cancel` (case-insensitive) cancels the prompt, a blank answer is rejected and the prompt stays pending, and disconnecting cancels it automatically. Every prompt callback re-checks operator permission, so a menu left open after an operator loses permission performs nothing.

## Verification status

The menu contents, slot actions, click rules, pagination, and prompt flows above were checked against `Git4McGui`, `GitChestMenu`, and `Git4McTextInput` source, and the console-runnable command equivalents were runtime-verified on a real isolated server (task 12 and task 14 handoff notes). The client-dependent parts — actual chest clicks, pagination and Back controls, consumption of non-primary clicks, chat prompts including cancel and disconnect, block placement beneath the player, and teleport/player return — have never been runtime-verified in this environment because no real Minecraft client exists. They are statically reviewed only and remain pending real-client verification; see the [subagent guide](agent-guide.md) verification status.
