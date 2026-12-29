# Chest GUI

`/git4mc gui` (alias `/git4mc menu`) opens server-side vanilla chest menus. Since task 29 the bare `/git4mc` and `/g4m` roots and both `gui`/`menu` spellings share one entry point: a player inside an assigned pool repository dimension opens that repository's **workspace menu** directly; every other player sees the main menu below. No custom client screen or resource pack is required. Operator level 2 is required to open menus, and repository, Git, and world actions are validated again when clicked.

## Main menu

The main menu acts on the player's own repository (task 29): the current pool repository dimension first, then the runtime per-player selection — never the server-global default. A player without either sees the empty create/select menu. Repository actions re-resolve when clicked, so a menu left open across a dimension change follows the player's new location.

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

Without a resolvable repository, the main menu offers only repository creation/list/selection, HTTP controls, and help. The workspace menu also provides **Teleport to workspace** (GUI-only), a direct **Export current workspace** action, and the repository icon controls **Set repository icon** (slot 17) and **Reset repository icon** (slot 18).

Selection and teleport actions are per-player (task 29): clicking a repository-list entry or **Teleport to workspace** calls the task 28 `selectAndTeleport` API for the clicking player only — that player is selected and moved into the repository's pool dimension, while other players' selections and the server-global default stay untouched. A failed call throws explicitly and leaves the player and their selection unchanged.

Workspace content operations (capture, restore, reset, and block placement) still target the legacy shared workspace dimension, so they refuse pool-assigned repositories with an explicit error instead of operating on the wrong place. Navigation (select/teleport) and Git-only actions (history browsing, committed-ref exports, release listing/creation) are unaffected.

Repository, history, release, and export lists use six-row pages with 45 entries, previous/next page buttons at the first and last slots of the bottom row, and a Back item in slot 49. Clicking a history or release entry performs checkout or loading immediately. Repository-list entries stay click-to-select and show the repository's configured icon block (see below); without a configured icon they use the default chest icon.

## Repository icons

Each repository can choose the block displayed for it in the repository list. **Set repository icon** (workspace menu, slot 17) prompts for a block such as `minecraft:stone`; **Reset repository icon** (slot 18) restores the default chest representation. Both actions are operator-gated like every other sensitive action, and the prompt re-checks permission when answered.

The entered block is validated against the block registry when the prompt is answered, using the same block-state parsing as the placement prompt: invalid input is rejected with an error and the saved icon is left untouched. Only the normalized block registry ID is persisted — the list renders the block's item form, which does not depend on block-state properties, so `minecraft:oak_stairs[facing=north]` is stored as `minecraft:oak_stairs`.

Icons persist per repository in `data/git4mc/dimension-metadata.tsv`, the task 18 metadata store (v2 format: one tab-separated row per repository with the icon as the final, possibly empty, field). Existing v1 state files remain readable; their entries simply have no icon. A missing icon and a stored icon that no longer resolves to a block both fall back to the default chest icon instead of breaking the repository list; the fallback is logged server-side. Setting an icon for a repository without metadata creates its deterministic metadata entry, so the icon setting shares the metadata store's explicit pool-full failure.

## Click rules and prompts

Menu items are cosmetic. `GitChestMenu` consumes every container click and never runs the vanilla click logic, so items can neither be taken out of the GUI nor inserted into it, clicks on the player inventory are cancelled as well, and shift-click quick-move is disabled. Only a primary left-click on a chest slot (pickup, button 0) triggers the registered action; drags, double-clicks, middle-clicks, Q, number keys, and shift-clicks never perform a repository or world operation. Cancelled clicks re-sync the client so it cannot desync from the server state.

Repository names, commit messages, refs, release details, block states, and HTTP ports are requested through one-line chat prompts. Requesting a prompt closes the menu; the answer is consumed from chat and is not broadcast to other players. Every prompt displays `Type your answer in chat, or '-' to cancel.`: `-` cancels the prompt, and the word `cancel` (case-insensitive) is still accepted as a hidden compatibility token. A blank answer is rejected with a reminder naming `-`, the prompt stays pending, and disconnecting cancels it automatically. The release-notes prompt accepts `none` (case-insensitive) for no notes; `-` no longer doubles as a no-notes sentinel. Every prompt callback re-checks operator permission, so a menu left open after an operator loses permission performs nothing.

## Verification status

The menu contents, slot actions, click rules, pagination, and prompt flows above were checked against `Git4McGui`, `GitChestMenu`, and `Git4McTextInput` source, and the console-runnable command equivalents were runtime-verified on a real isolated server (task 12 and task 14 handoff notes). The task 22 prompt-token behavior — `-` cancels every prompt, `cancel` remains as a hidden compatibility token, and `none` (case-insensitive) creates a release without notes in both the command and GUI flows — is covered at unit level by `Git4McTextInputTest` and `Git4McReleasePromptTest`, which drive the real prompt state machine with a mocked player. The task 24 repository-icon behavior — v2 metadata round trips with v1 compatibility, normalized-ID persistence, invalid-input rejection without changing the saved icon, chest fallback for missing/unresolvable icons, and the set/reset menu actions — is covered at unit level by `DimensionMetadataTest` and `Git4McGuiRepositoryIconTest`, which drive the real GUI entry points and prompt state machine. The task 29 routing — per-player main-menu resolution with re-resolution at click time, per-player repository-list clicks and **Teleport to workspace** through `selectAndTeleport`, and identical bare-root menu routing for `/git4mc` and `/g4m` (workspace menu inside an assigned pool dimension, main menu with a selection, empty menu without) — is covered at dispatcher level by `Git4McPlayerRoutingTest` and by the updated `Git4McGuiRepositoryIconTest` click assertion. The client-dependent parts — actual chest clicks, pagination and Back controls, consumption of non-primary clicks, chat prompts including cancel and disconnect, block placement beneath the player, teleport/player return, and the client rendering of configured repository icons — have never been runtime-verified in this environment because no real Minecraft client exists. They are statically reviewed only and remain pending real-client verification; see the [subagent guide](agent-guide.md) verification status.
