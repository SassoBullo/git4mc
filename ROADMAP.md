# git4mc roadmap — next-version backlog

Captured 2026-12-29 from user feedback after the 0.1.1 singleplayer test.
This is a planning backlog, not the work queue: when an item is picked up, it
gets broken into one or more `tasks/NN-*.md` files per `AGENTS.md`.

## Decisions log

- **2026-12-29 (user):** item 10 is the first implementation item: use
  **persistent per-repository dimensions** so repositories can have independent
  bounds, expansion, biome, time, and world borders. Existing shared-workspace
  saves need a migration plan.
- **2026-12-29 (user):** item 5 — for each player, the repository containing
  the player must be the repository selected by that player. Selecting a repo
  selects it for that player and teleports that player there. With no selected
  repo, the player's destination is the overworld/display dimension.
- **2026-12-29 (user):** items 3/4 — `/g4m` is a complete alias of `/git4mc`,
  including `/g4m block <block>`; no separate `/g4m place` command is required.
- **2026-12-29 (user):** item 2 — keep `cancel` as a hidden compatibility
  token; display `-` and accept both `-` and `cancel`.
- **2026-12-29 (user):** item 8 — the fixed expansion step is 16 blocks.
- **2026-12-29 (design choice):** item 9 — shrink to the content bounds with
  a small margin, keep the build stationary, and center the new bounds on
  that content rather than translating the build to the old region center.
- **2026-12-29 (user):** item 11 — gate the showroom behind a "git" world
  type so normal worlds are unaffected; in a git world the overworld is
  replaced by the showroom. Create one showroom display instance per release,
  labeled with repository and release name.
- **2026-12-29 (task 18):** item 10b — the future architecture is a
  pre-registered pool of 64 dimensions `git4mc:workspace_00` …
  `git4mc:workspace_63`, but task 18 ships only the save-backed metadata
  model, not the pool resources. Assignment is deterministic (SHA-256 hash +
  forward probing) with an explicit pool-full failure instead of falling back
  to the shared dimension. The existing `workspace-layout.tsv` slots remain
  readable migration input only; the new metadata below `data/git4mc/` is the
  future authoritative repo→dimension mapping and the old layout is never
  rewritten or deleted. Pool levels are accepted to share overworld-derived
  level data for now; per-repository clocks, gamerules, spawn, biome, time,
  and worldborder settings are deferred. `dimension_type/workspace.json` is
  not refreshed in this task.
- **2026-12-29 (task 19):** item 5 — per-player repository selection is
  runtime state keyed by player UUID (`PlayerRepositorySelection`), not a new
  disk-persisted setting: persisting a selection independently could violate
  the invariant that the repository containing a player equals that player's
  selected repository. The later lifecycle task must reconstruct or clear
  each player's selection from their current dimension on join, respawn,
  teleport, and disconnect. Console commands are not per-player; they keep
  using an explicit repository argument or the existing server-global active
  repository until the integration task defines compatibility. The existing
  persisted `active-repository` behavior in `WorkspaceManager` is unchanged
  in task 19.
- **2026-12-29 (task 24):** item 6 — the per-repository display icon reuses
  the task 18 `DimensionMetadata` store rather than a competing per-repository
  settings format. The state header is bumped to v2, which appends one icon
  field per entry; existing v1 files remain readable and a missing icon means
  the default chest. The metadata store stays free of world/registry access
  and enforces only basic storage constraints; the entered block is validated
  against the block registry at the GUI boundary, and only its normalized
  block registry ID is persisted, because list rendering uses the block's item
  form and does not need block-state properties. Configuration is a GUI
  prompt from the workspace menu (set/reset, operator-gated); no command
  subtree was added.
- **2026-12-29 (user):** the next release is a pre-release breaking
  compatibility boundary. Existing shared-workspace saves do not need to be
  migrated and are unsupported by that release; use fresh saves for
  verification. Migration-before-routing is not required. If backward
  compatibility is later required, design migration separately.
- **2027-01-01 (user, task 35):** item 7 is rejected and withdrawn — the
  platform (foundation) is saved content: captures, commits, releases, and
  schematic exports keep recording the platform layer, and no exclusion logic
  is added to the snapshot machinery. Task 35 delivers the configurable
  foundation instead (material, the reserved `git4mc:none` "no platform"
  option, and base dimensions), and repository creation now asks for the
  foundation configuration up front. Items 8 and 9 stay deferred.

## Build order

The first batch is tasks **17–24** and the second batch is tasks **25–29**;
both are complete (2026-12-29). Tasks 30–34 and 36–39 are also complete
(2026-12-31); task 35 was picked up on 2027-01-01 with a revised design
(see [tasks/35-foundation-adjustment.md](tasks/35-foundation-adjustment.md)). The tree verifies with 35
test suites and 295 tests, 0 failures. The next implementation item is
[task 40](tasks/40-pool-content-wiring.md): task 29 deliberately guards content
operations (capture/restore/reset/block placement) for pool-assigned
repositories instead of rewiring them, and task 40 will make those operations
target the assigned pool dimensions. Tasks 41 and 42 track the 0.3.0 real-client
verification and release-preparation gates. The 0.2.0 release was intentionally
a breaking compatibility boundary for existing shared-workspace saves; use fresh
saves for verification. The 0.3.0 compatibility statement must be verified in
task 42 rather than assumed.

| Order | Work | Task | Reason |
| --- | --- | --- | --- |
| 1 | 10c — pool lifecycle and clock prototype | 25 (complete) | Validate the MC 26.3 pool and clock approach before shipping resources. |
| 2 | 10c — bundle 64 pool dimensions | 26 (complete) | Depends on task 25 and matches the `DimensionMetadata` ID format. |
| 3 | 5b — synchronize per-player selection with dimension lifecycle | 27 (complete) | Keeps selection and physical location aligned without command/GUI changes yet. |
| 4 | 5c — player select/teleport and no-selection destination | 28 (complete) | Builds the per-player service behavior needed by commands and GUIs. |
| 5 | 5d/10c — player routing and console compatibility | 29 (complete) | Integrates commands, GUIs, `/g4m`, and the documented breaking-save policy. |
| 6 | 10c — wire snapshot machinery to pool targets and retire the content guard | [40](tasks/40-pool-content-wiring.md) | Makes pool workspaces actually usable: capture/commit, checkout, release load, export, and block placement must target the repository's pool dimension. |
| 7 | 7 — exclude the foundation from saved content | Rejected (2027-01-01) | The user withdrew the item: the platform is saved content. Task 35 delivers the configurable foundation instead. |
| 8 | 10 — per-repository environment settings | Later | Biome, dimension type, constant/cycling time, and world borders after basic routing; task 25 proved pool types need an explicit `default_clock` and per-repo independence costs one `world_clock` entry each. |
| 9 | 8 — expansion commands | Later | Depends on persistent bounds, dimension settings, and snapshot-size policy. |
| 10 | 9 — auto-shrink and re-center | Later | Depends on expansion and safe content-bounds calculation. |
| 11 | 11 — showroom/display world | Later | Depends on per-repository dimensions, releases, and world-type support. |
| — | 10d — optional legacy-save migration | Optional later | Not part of 0.3.0 unless separately approved; revisit only if backward compatibility is required. |

---

## Command and GUI usability (items 1–6)

### 1. Bare `/git4mc` opens the GUI

- **Current:** the root literal in `Git4McCommands.register` executes
  `Git4McCommands::help`, so bare `/git4mc` currently prints help.
- **Wanted:** `/git4mc` with no arguments opens the GUI directly
  (same as `/git4mc gui`).
- **Note:** apply the same to the short alias once item 4 exists.

### 2. Cancel prompt token: `-` instead of `cancel`

- **Current:** `Git4McTextInput` says "Type your answer in chat, or 'cancel'
  to cancel." and accepts the word `cancel` (case-insensitive).
- **Wanted:** prompt reads "Type your answer in chat, or '-' to cancel." and
  `-` cancels.
- **Decision (2026-12-29):** display only `-`, but keep accepting the word
  `cancel` as a hidden compatibility token; both tokens cancel.
- **Implementation requirement:** release-notes prompts currently use `-` for
  "no notes" in both `Git4McCommands` and `Git4McGui`. Replace that sentinel
  with a non-conflicting explicit token (recommended `none`) in both paths so
  `-` always means cancel; preserve the ability to create a release without
  notes.

### 3. Block palette swap + standalone quick command

- **Current palette** (`Git4McGui.openBlocks`): stone, dirt, glass, bedrock,
  oak_planks, glowstone, terracotta, bricks.
- **Wanted palette, in this order:** bedrock, grass_block, dirt, stone,
  smooth_stone, glass.
- **Decision (2026-12-29):** `/g4m` is a complete alias of `/git4mc`, so
  `/g4m block <block>` is the short form and invokes exactly the same placement
  operation. No separate `/g4m place` command is required.
- **Keep:** the "Custom block state" chat-prompt entry for arbitrary states.

### 4. Short command alias `/g4m` (or `/g`)

- **Current:** only `git4mc` is registered.
- **Decision (2026-12-29):** register `/g4m` as a complete alias of the
  `/git4mc` command tree, including bare-GUI behavior and all subcommands.
  `/g` is not required.
- **Implementation notes:**
  - Use one command implementation for both names; do not duplicate logic.
  - Tab-completion and help text should mention both forms.

### 5. GUI opens the repo menu when inside a repo

- **Current:** `/git4mc gui` always opens the main menu
  (`Git4McGui.openMainMenu`), even when a repository is active.
- **Wanted:** when the player is "inside a repo", open that repo's workspace
  menu directly instead of the main page.
- **Decision (2026-12-29):** for each player, the repo containing the player
  must be the repo selected by that player. Selecting a repo sets that player's
  selection and teleports only that player to its persistent dimension. When a
  player has no selected repo, their destination is the overworld/display
  dimension.
- **Routing order for the GUI:** the player's current repo dimension → that
  repo's menu; otherwise the overworld/display or main menu. Selection and
  physical location must be synchronized so manual dimension changes do not
  leave the two disagreeing.
- **Multiplayer requirement:** per-repository dimensions isolate world state,
  but `WorkspaceManager.activeRepository` is currently server-global and
  persisted in one `active-repository` file. Replace that with per-player
  selection/context keyed by player UUID; selecting must affect only the
  requesting player.

### 6. Customizable display block per repository

- **Current:** every repository entry in the repo list uses `Items.CHEST`
  (`Git4McGui` repo-list builder).
- **Wanted:** choose which block/item represents a repository in the list.
- **Scope:** per-repo persisted setting (store below the repo root or in repo
  metadata), set via GUI prompt and/or command, e.g.
  `/git4mc repo <name> icon <block>`. Validate the block id.

---

## Workspace geometry (items 7–9)

These three items all touch `WorkspaceLayout`, `BuildSnapshot`, and the
fixed 64 × 256 × 64 region assumption (`REGION_STRIDE = 128`, 64-block gaps).
Design them together; snapshot format compatibility is the hard part.

### 7. Bedrock foundation is structural support, not saved content

- **Status (2027-01-01, user): REJECTED / WITHDRAWN.** The platform is saved
  content: captures, commits, releases, and schematic exports keep recording
  the platform layer, and no foundation-exclusion logic is added to
  `BuildSnapshot`/capture/export. Task 35 delivers the configurable
  foundation instead (material, the reserved `git4mc:none` "no platform"
  option, and base dimensions). The original item text is kept below for
  reference only.
- **Current:** `WorkspaceManager.layFoundation` places bedrock at Y=0 of the
  region; `BuildSnapshot.capture` captures the whole region including that
  layer, so the foundation ends up in commits/releases/exports.
- **Wanted:** the bedrock floor stays in the world as support but is NOT part
  of the saved region.
- **Implications to resolve:**
  - Capture/restore should skip the foundation layer (e.g. capture from
    Y+1, or mask the foundation row) — decide which.
  - Existing snapshots already contain bedrock records; define migration or
    accept that old commits keep their bedrock.
  - Should schematic export also exclude the foundation? (Probably yes, for
    consistency.)
  - `resetWorkspace`/re-init behavior must still lay the foundation.

### 8. Region expansion commands (N/S/E/W/up/down)

- **Current:** fixed region size in the shared workspace; regions never move
  once assigned. Item 10 replaces that architecture with persistent
  per-repository dimensions.
- **Wanted:** commands to expand the region north, south, east, west, and up.
  Down is explicitly harder: the whole existing build must be pushed up.
- **Decision (2026-12-29):** fixed expansion step of **16 blocks** for the
  expansion commands. Auto-shrink from item 9 exists to trim the region back
  to its content.
- **With per-repository dimensions:** repositories no longer compete for
  horizontal space in a shared dimension. Expansion only needs to validate the
  candidate bounds against that repository's dimension border, Y range, and
  non-empty unowned terrain; cross-repository overlap is no longer possible.
- **Implications to resolve:**
  - Persist variable region bounds and dimension metadata; define migration
    from the existing shared layout and snapshots.
  - A per-repository worldborder can now represent the limits. A targeted
    particle outline remains an optional per-player preview, with exact corner
    coordinates in `/git4mc status`.
  - Snapshot `Size` tag changes with the region: old snapshots (old size)
    must remain loadable — likely keep per-snapshot size and restore into the
    region extent recorded at capture time, or migrate.
  - "Down" expansion requires shifting every block/entity up first, then
    re-capturing; needs a safe transaction (players relocated, rollback on
    failure — existing patterns in `WorkspaceManager` apply). Vertical expansion
    may also require changing that repository's dimension type and migrating
    its chunks.

### 9. Auto-shrink and re-center

- **Wanted:** a command that reduces the region as much as it can (to fit the
  actual build) and then re-aligns it to the center of the repo.
- **Decision (2026-12-29):** pairs with the fixed-step expansion of item 8 —
  expand as needed, shrink trims back to content. With per-repository
  dimensions, the repository worldborder can be updated to the new bounds;
  targeted particles and status coordinates remain optional previews.
- **Design choice (2026-12-29):** compute the bounding box of non-air content
  inside the current region, add a small symmetric margin, and keep the build
  stationary. (The original "excluding the foundation from item 7" note no
  longer applies: item 7 was rejected 2027-01-01 — the platform is saved
  content — so the foundation layer is ordinary content for the bounds;
  reconfirm the intended treatment when item 9 is implemented.) Center the
  new bounds on that content; do not translate the build merely to match the
  old region center.
- **Implications to resolve:**
  - Choose the exact margin and how entities are included in the bounds.
  - Shrinking changes the snapshot extent — same compatibility rules as
    item 8.
  - Must not destroy content: verify the new bounds contain everything
    before applying; relocate players first.

---

## Architecture, environment & showroom

### 10. Persistent per-repository dimensions (first implementation)

- **Current:** one shared `git4mc:workspace` dimension, flat void generator,
  `minecraft:the_void` biome; time is whatever the level's clock says.
- **Decision (2026-12-29, user):** implement **persistent per-repository
  dimensions first**. Each repository gets its own persistent dimension/level,
  with independent bounds, expansion, biome, time settings, and worldborder.
  This replaces the shared-workspace region model for the new architecture;
  existing saves require a migration plan.
- **Wanted environment customization per repo:**
  - biome,
  - dimension type/generator,
  - time of day, with a choice of **constant** (frozen) or **cycling**
    (normal day/night progression like the overworld).
- **Implications to resolve:**
  - Dimension IDs and lifecycle: persistent across restarts, with an explicit
    policy for loading levels on demand versus at startup, save paths,
    teleportation, and migration from `git4mc:workspace`. Temporary-only
    dimensions must not be the sole durable storage for a build.
  - Time is per-`ServerLevel`; per-repository dimensions make independent
    constant/cycling time settings natural.
  - Biome changes interact with generation; define whether existing chunks
    are re-biomed or only new chunks receive the setting.
  - Vertical expansion may require per-repository dimension-type changes.
  - Persist settings per repo and expose via GUI + commands.
  - Per-player selection is still required for the selection/location
    invariant; see item 5 and the multiplayer section.

### 11. Showroom: display releases when no repo is loaded

- **Wanted:** when the player has no selected repo and is in the display
  dimension, that dimension is filled with the releases of all saved repos:
  - positions shuffled randomly but aligned on a grid,
  - a command to go back to this "showroom" main world,
  - showroom builds are display copies only — editing them never affects the
    source repo/release,
  - a command to regenerate the showroom.
- **Decision (2026-12-29):** gate the whole feature behind a **"git" world
  type**. Normal worlds generate and play completely normally with no git
  showroom; in a git world the overworld *is* the showroom. Repositories use
  their own persistent dimensions; the showroom remains the git world's
  overworld/display dimension.
- **Decision (2026-12-29):** one display instance per release. Label each
  plot with repository and release name so identical release names remain
  distinguishable.
- **Implications to resolve:**
  - World type is a creation-time choice: existing normal worlds cannot opt
    in (accepted — they simply have no showroom).
  - Verify how world types register in MC 26.3 (datapack-defined since recent
    versions) and how the mod detects the active world type at runtime; ship
    the world type definition with the mod's bundled data.
  - Grid layout: plot size, spacing, pathing; random shuffle seed per
    generation (store seed so regeneration is reproducible or intentionally
    new).
  - Performance: many/large releases — cap count or volume, place
    asynchronously insofar as the server-thread rule allows, reuse snapshot
    restore machinery.
  - Regenerate command must wipe and rebuild display plots safely (no player
    data loss; relocate players first).

---

## Multiplayer and selection invariants

- Item 10 gives each repository its own persistent dimension, so players in
  different repositories no longer share workspace terrain or world settings.
  Each repository can also have its own worldborder and time settings.
- **Selection still needs to be per-player:** `WorkspaceManager` currently has
  one server-global active repository. Per-repository dimensions alone do not
  change that variable. Implement selection/context keyed by player UUID and
  synchronize it with the player's current repository dimension: selecting a
  repo teleports only that player; with no selection, the player goes to the
  overworld/display dimension.
- Recommended player command/GUI resolution: explicit repository argument →
  current repository dimension → that player's selected repo → a clear "no
  repository selected" error. Console commands should require an explicit repo
  or use a documented server default.
- A per-repository worldborder is now appropriate for shared limits. Targeted
  per-player particle outlines remain optional for previews; they require no
  client mod and must be cleared/refreshed on dimension or bounds changes.
- Players in the same repository still share commits, checkouts, and expansion
  operations; per-repository dimensions do not isolate writes within one repo.

## Cross-cutting reminders for all items

- Server-side only; no client mod required. All world access on the server
  thread.
- Chest GUI actions: primary left-click only (`GitChestMenu`).
- Destructive operations relocate players first; keep the transactional
  rollback patterns from `WorkspaceManager`/`CheckoutTransaction`.
- Update `wiki/` (commands, GUI, agent guide) whenever behavior ships.
- Runtime smoke tests: fresh isolated save under `/tmp/opencode/`.
- Do not rewrite published history; new versions only.