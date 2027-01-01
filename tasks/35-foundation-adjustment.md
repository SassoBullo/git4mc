# 35 — Configurable foundation: material, height, and dimensions

**Status:** Complete — picked up 2027-01-01 (user: "continue with tasks"); design locked with the user, then revised the same day (platform is saved content; repository creation asks for the foundation config; "no platform" option — see Handoff notes → Design decisions and the dated handoffs below). Core persistence+world geometry, the configuration UX, the design-change implementation (sentinel, creation flows, GUI), and their tests are all delivered and verified (`./gradlew clean test jar`: 47 suites, 450 tests, 0 failures); the console-scope runtime smoke and wiki reconciliation are complete (Final verification handoff below). Source: GitHub issue #7 "Regolazione base". Overlaps `ROADMAP.md` items 7–9: item 7 is rejected/withdrawn (2027-01-01, see the ROADMAP decisions log); items 8 and 9 stay deferred.

## Source (GitHub issue #7)

> Voglio poter cambiare materiale, altezza e dimensioni della base

I want to be able to change the material, height, and dimensions of the base.

## Goal

Let a repository configure its foundation/base: the material (not just bedrock), the height (Y level), and the dimensions (region footprint/size), persisted per repository and exposed through commands/GUI.

## Current behavior

- `WorkspaceManager.layFoundation` / `layFoundationBlocks` place a bedrock layer at the region origin Y (`foundationY = region.origin().getY()`).
- Region size is fixed: `WorkspaceLayout.REGION_WIDTH = 64`, `REGION_HEIGHT = 256`, `REGION_LENGTH = 64`, `REGION_STRIDE = 128`.
- The foundation is structural support and (per `ROADMAP.md` item 7) is currently captured into snapshots.
- There is no per-repository configuration of foundation material/height or region dimensions.

## Relationship to ROADMAP

This task overlaps `ROADMAP.md` items **7** (foundation excluded from saved content), **8** (region expansion commands), and **9** (auto-shrink/re-center). "Dimensions of the base" ≈ region size (expansion/variable bounds); "height" ≈ foundation Y level or region height; "material" ≈ foundation block. Read those items and the decisions log first and align — do not duplicate or conflict with the planned design. The user explicitly deferred the whole task; do not split or partially implement it. Reconcile these overlaps before any future implementation.

## Primary files

- `src/main/java/com/sassobullo/git4mc/workspace/WorkspaceLayout.java` (region constants, bounds)
- `src/main/java/com/sassobullo/git4mc/workspace/WorkspaceManager.java` (`layFoundation`, `layFoundationBlocks`, `initializeWorkspace`, `initializePoolRegion`, `resetWorkspace`)
- `src/main/java/com/sassobullo/git4mc/workspace/DimensionMetadata.java` (per-repository bounds/settings persistence)
- `src/main/java/com/sassobullo/git4mc/workspace/BuildSnapshot.java` (snapshot size compatibility)
- `src/main/java/com/sassobullo/git4mc/Git4McCommands.java`, `Git4McGui.java` (configuration UX)
- `ROADMAP.md` items 7–9; `wiki/`

## Work

- Read `ROADMAP.md` items 7–9 and the decisions log; reconcile this task with the planned foundation/expansion/shrink design.
- Decide per-repository persistence for foundation material, foundation height (Y), and region dimensions (bounds); bump the metadata state format if needed while keeping older versions readable.
- Implement configurable foundation laying (material + Y level) instead of hardcoded bedrock at the origin Y.
- Implement variable region dimensions (at least the "dimensions" part) with snapshot size compatibility: old snapshots must remain loadable (per-snapshot size or migration).
- Add operator-gated configuration UX (command + GUI prompt).
- Update the wiki.

## Acceptance criteria

- Players can configure the foundation material, height, and region dimensions per repository, persisted across restarts.
- The fixed 64×256×64 assumption is replaced or extended without breaking existing repositories or snapshots.
- Snapshot compatibility is preserved (older commits/releases/exports remain loadable).
- Configuration is operator-gated.
- Focused tests plus the full Gradle suite pass. (Because of the scope, coordinate with `ROADMAP.md` items 7–9 and decide whether to split.)

## Handoff notes

### Design decisions (locked 2027-01-01, coordinating agent + user)

- **Knobs (per repository, persisted, operator-gated level 2):** foundation **material** (block id, default `minecraft:bedrock`); **platform Y level** = the region origin Y, with the foundation sitting at the region bottom (default 0); **platform height** = the region size Y (default 256); **dimensions** = the footprint size X/Z (default 64×64). The user confirmed "height" means BOTH the platform's Y level and its height ("both the Y level of the platform and its height").
- **Underground:** within Y 0..255 only — the workspace dimension type is unchanged (no Y < 0). The user chose this over a dimension-type migration.
- **Scope:** acceptance criteria only — direct configuration + snapshot compatibility. ROADMAP items 7 (foundation exclusion), 8 (expansion commands), and 9 (auto-shrink) are reconciled and deliberately NOT implemented; they remain separate future items.
- **Metadata:** bump `dimension-metadata.tsv` v2→v3, appending a foundation-material field; `Bounds` (origin+size) already persists the dimensions. v1/v2 rows must stay readable.
- **Foundation:** configurable material + Y. The completeness scan, foreign-block guard, and rollback in `WorkspaceManager` must become material-aware without breaking idempotent re-init or erasing builds when the material changes (edge-case tests required).
- **Variable bounds:** carried by `DimensionMetadata.Bounds` on the pool path (the legacy fixed-size path is unchanged); raise `BuildSnapshot.MAX_BLOCK_VOLUME` behind a max-footprint constant and validate against the dimension Y range + world border.
- **Snapshot compatibility:** restore places a snapshot at its RECORDED size (drop the exact-equality-with-current-bounds requirement) so older commits/releases/exports of any recorded size stay loadable; capture keeps using the current bounds.
- **UX:** an operator-gated command branch + GUI anvil prompts mirroring the repository-icon flow; permission re-checked at click/execute time.

### Design decision revision (2027-01-01, user — supersedes the item 7 scope note above)

- **ROADMAP item 7 is rejected/withdrawn:** the platform (foundation) is saved
  content. Captures, commits, releases, and schematic exports keep recording
  the platform layer; no exclusion logic is added anywhere. The scope bullet
  above ("ROADMAP items 7 … deliberately NOT implemented; they remain separate
  future items") is superseded for item 7: there is no future exclusion work.
  Items 8 (expansion commands) and 9 (auto-shrink) stay deferred.
- **Repository creation asks for the foundation configuration:** the GUI
  "Initialize repository" flow and the player `/git4mc init` flow become
  name → foundation material (or "no platform") → base dimensions (or
  defaults). Nothing is persisted until every answer is given — closing the
  anvil at any prompt cancels the whole creation. The configuration is
  persisted before the workspace is initialized, so the first foundation lay
  already uses it.
- **"No platform" option:** a reserved sentinel material value
  (`DimensionMetadata.NO_PLATFORM_MATERIAL = "git4mc:none"`, UX token `none`)
  means the foundation layer is not laid at all. Switching to or from it never
  erases an existing floor and never rewrites history: the new setting takes
  effect on the next explicit reset, re-initialization, or foundation lay.
  The command/GUI text communicates this.

### Implementation handoff

**Scope delivered:** core persistence + world geometry only (no UX, no wiki — those follow). The legacy fixed-size path (`WorkspaceLayout.regionForSlot`, fixed 64 × 256 × 64) and the `git4mc:workspace*` dimension JSONs are unchanged; variable bounds live only on the pool/metadata path. No commit/tag/push; all pre-existing uncommitted work preserved.

**What changed**

- `workspace/DimensionMetadata.java`: state header bumped to v3 (`# git4mc dimension metadata v3`, 10 fields: pool index, repository, origin xyz, size xyz, icon, **material**); v2 (9-field) and v1 (8-field) rows stay readable, and the first persist rewrites the state in v3 form. `Entry` carries the material (null = default bedrock, persisted as an empty field); new `setFoundationMaterial` + `validateMaterial` (1..128 chars, no whitespace/control) and `setBounds` + `validateBounds` (origin Y within the dimension floor, size fits the dimension Y range, footprint ≤ `BuildSnapshot.MAX_FOOTPRINT`, volume ≤ `BuildSnapshot.MAX_BLOCK_VOLUME`). All three mutators share `mutateEntry`: validate before mutation, assign deterministically when unassigned, persist atomically, roll the in-memory entry back on persist failure. Loaded bounds are deliberately NOT re-validated (old state stays readable; the manager re-validates resolved regions at operation time).
- `workspace/BuildSnapshot.java`: `MAX_FOOTPRINT = 256` per horizontal axis and `MAX_BLOCK_VOLUME = 256 × 256 × 256` (the dense-export quotas are unchanged — explicit air records multiply the record count and stay bounded by the export NBT quotas). `validateBlockVolume` adds the footprint check; `validateSnapshot` takes an optional `expectedSize` (null = any positive recorded size within the ceilings) and **returns the recorded size**; `restore` places a snapshot at its RECORDED size at the origin — every world operation (chunk load, backup, clear, placement, sweep, rollback) uses the recorded extent — so older commits/releases/exports of any recorded size stay loadable. Capture keeps using the current bounds.
- `workspace/WorkspaceManager.java`: `initializePoolRegion` takes the foundation material and its completeness scan recognises both the configured material and the legacy bedrock, so a material change keeps re-initialization idempotent and never erases the placed layer — the new material takes effect on the next explicit reset or foundation laying. `resetWorkspace`/`resetRegion` re-lay with the CURRENT material (`resolveFoundationMaterial`); the legacy shared-workspace path always lays bedrock. `resolveFoundationBlock` falls back to bedrock with a warning for unparseable/unresolvable identifiers instead of wedging operations. `restoreInto` validates the snapshot at its recorded size, validates the recorded extent against the level (`validateRecordedExtent`: coordinate overflow, dimension Y range, world border — the manager path owns border resolution), and relocates players over the whole recorded extent.
- `Git4McService.java` (facade, service API only — no permission gating here): `foundationMaterial`/`setFoundationMaterial`, combined base-config getter `workspaceBounds`, `setWorkspaceBounds`, and the convenience setters `setFoundationYLevel` (bounds origin Y) and `setBaseSize` (bounds size). Unassigned repositories are measured against the default bounds; every setter validates before mutating via the store.

**Tests** (focused classes re-run, then the full gate)

- Updated pins: `DimensionMetadataTest` (v3 header + 10-field row pins, malformed table extended with v3/v2 field-shape and material-validation cases), `SchematicExporterTest` + `BuildSnapshotTest` (new footprint/volume ceilings: 256 × 256 × 256 passes, footprint+1 and volume+1 rejected), `BuildSnapshotTest.validationFailureLeavesDestinationUntouched` (the old exact-size-mismatch rejection replaced by a recorded-extent-ceiling rejection), `PlayerSelectTeleportTest` (material-aware foundation-refusal message), `Git4McGuiRepositoryIconTest` (renamed to the v3 format pin: v3 header + ten-field row).
- New focused tests: `DimensionMetadataTest` — v2 readability with default material, material round trip/replace/invalid-rejection, bounds setter validation + round trip; `BuildSnapshotTest.restoresASnapshotAtItsRecordedSizeDifferentFromTheDestinationRegion`; `WorkspacePoolContentOperationsTest` — material change keeps re-initialization idempotent and reset re-lays the current material, unresolvable material falls back to bedrock on both init and reset.
- Verification: `./gradlew clean test jar` → **BUILD SUCCESSFUL, 418 tests, 0 failures, 0 errors** (was 410 before this work; +8 new tests).

**Remaining risk / follow-ups**

- The configuration UX (operator-gated command branch + GUI anvil prompts mirroring the icon flow, permission re-checked at click/execute time), the wiki update, and the ROADMAP 7–9 reconciliation notes are NOT part of this handoff — they belong to the follow-up task.
- Material changes deliberately do not rewrite an existing foundation (idempotency guarantee); document this for the UX so operators understand a reset is required.
- The store enforces only storage constraints on the material identifier; the future command/GUI boundary should validate against the block registry before persisting (same contract as the display icon). At operation time an unresolvable identifier falls back to bedrock with a warning.
- v2/v1 state files remain readable until the first persist rewrites them to v3; both shapes are covered by tests, but a partially written v3 file from an older build is not a concern (atomic-only writes).

### Configuration UX handoff (command + GUI, 2027-01-01)

**Scope delivered:** the operator-facing configuration UX on top of the locked core — command branch, GUI sub-menu, and their tests. Core files untouched (`DimensionMetadata.java`, `WorkspaceManager.java`, `BuildSnapshot.java`, `WorkspaceLayout.java`, and the task-35 facade methods of `Git4McService.java`); `wiki/`, `ROADMAP.md`, and other task files untouched. No commit/tag/push; all pre-existing uncommitted work preserved.

**What changed**

- `Git4McCommands.java`: the `foundation` branch under the shared root factory (the `/g4m` alias inherits it automatically):
  - `/git4mc foundation` and `foundation show [repo]` — report the persisted material (default `minecraft:bedrock`), the platform Y level (the bounds origin Y), and the base size (the bounds size), plus the semantics paragraph.
  - `foundation material <block> [repo]` — the material argument is a `BlockStateArgument` (like the `block` command; the unquoted string type rejects `:`); block-state properties are dropped at the boundary and only the registry-normalized id (`BuiltInRegistries.BLOCK.getKey(...)`) is persisted; an unresolvable block is refused at the parse boundary, never persisted.
  - `foundation level <y> [repo]` and `foundation size <x> <y> <z> [repo]` — assemble the value only; every ceiling (dimension Y range, footprint, volume, positivity) is owned by the metadata store and reported through the shared `run`/`failure` path. The UX duplicates no ceilings.
  - Bare setter forms (`foundation material | level | size`) open the same anvil prompts the GUI uses. The player check comes first: non-player sources get a guidance throw pointing at the explicit form (it travels the `run` failure path, so execute returns 0); the player's repository resolves lazily at submit time (task 29 routing: dimension first, then selection), so the guidance never trips the repository resolution. Prompt answers — success and refusal alike — reach the player directly, the task 49 anvil pattern.
  - `sendHelp` gained the foundation line (`/git4mc foundation show | material <block> | level <y> | size <x> <y> <z>`) and the semantics paragraph.
  - Shared package-private parsers, reused by the GUI prompts: `parseBaseSize`, `parseWholeNumber`, `formatSize`.
- `Git4McGui.java`: workspace-menu slot 8 (`Items.BRICKS` "Base configuration", live lore with the persisted values) opens the Base configuration sub-menu — `openBaseConfig`: slot 10 summary (`BRICKS`, repeats in chat), 11 material (`STONE`, anvil, registry-validated via `normalizeBlockId`), 12 level (`LADDER`, anvil), 13 size (`MAP`, anvil), 22 back to workspace (`ARROW`), 23 main menu (`CHEST`). Menus gate on open and re-check permission at click time (`guarded`); a successful prompt reopens the sub-menu with refreshed lore, a refused answer leaves no menu open.
- Messaging communicates the core semantics everywhere (command output, help, lore, prompt answers): a material change never rewrites an existing foundation — a reset or a new foundation lay is required; a bounds change never moves, resizes, or erases an existing foundation or build — it takes effect on the next workspace operation.

**Tests**

- New `Git4McFoundationCommandTest` (8 tests): real-service round trip, store validation errors leaving the configuration untouched, v3 persistence + restart restore, the player anvil flows (normalization, refusals), console guidance, operator gating under both roots, alias parity + suggestions, and the main help line.
- New `Git4McGuiBaseConfigTest` (6 tests): the workspace-menu entry + sub-menu navigation and lore, the material prompt (normalization, v3 row, restart restore), the level/size prompts driving the facade (including the refused-answer menu accounting), the chat summary, operator gating with the click-time re-check, and bounds persistence through the real service. The real-service tests drive the public `openBaseConfig` directly — materializing the workspace menu reads the live repository status, which only a running server thread provides.
- Existing GUI tests that materialize the workspace menu gained the `Items.BRICKS` component bind: `Git4McGuiRepositoryIconTest`, `Git4McGuiBlockIgnoreTest`, `Git4McGuiReleaseStyleTest`.
- Verification: focused classes first (14/14 green), then `./gradlew clean test jar` → **BUILD SUCCESSFUL, 47 suites, 432 tests, 0 failures, 0 errors** (was 418 tests / 45 suites before this work; +14 tests / +2 suites).

**Remaining risk / follow-ups**

- Actual client rendering of the workspace-menu entry and the Base configuration sub-menu remains real-client verification; the unit tests materialize the real chest menus and drive real clicks, but cannot render the client GUI.
- The wiki update for the `foundation` commands and the GUI sub-menu is still outstanding — this session's scope excluded `wiki/` and `ROADMAP.md`.
- No runtime smoke was run in this session; if performed, use a fresh isolated save under `/tmp/opencode/`, never `run/world`.
- The bare-form prompts resolve the repository at submit time (the selection in effect then); a player without a repository receives the standard "No repository selected" guidance after answering.

### Design-change handoff (sentinel + creation flows, 2027-01-01)

**Scope delivered:** the full design change end-to-end — the reserved
"no platform" sentinel, no-platform laying, the command/GUI repository
creation flows, the GUI "No platform" selection, and their tests. `ROADMAP.md`
updated (item 7 rejection, decisions log entry, item 9 cross-ref fix, build
order note). `wiki/` deliberately NOT touched per the user's instruction for
this session, even though `AGENTS.md` expects wiki updates when command/GUI
behavior ships — the wiki refresh is an outstanding follow-up. No
commit/tag/push; all pre-existing uncommitted work preserved.

**What changed**

- `workspace/DimensionMetadata.java`: reserved sentinel constant
  `NO_PLATFORM_MATERIAL = "git4mc:none"` (documented in the state-header
  javadoc), `isNoPlatform(String)` helper, and `validateMaterial` accepts the
  sentinel like any other identifier. `null` material stays the default
  bedrock. No state-format change — the sentinel rides the existing v3
  material field.
- `workspace/WorkspaceManager.java`: `resolveFoundationBlock` returns null for
  the sentinel, so `initializePoolRegion` lays NOTHING (first use still
  requires an empty region), `resetRegion` clears and lays nothing, and the
  completeness scan treats the region bottom as ordinary content.
  `requireSafeSpawn` falls back to `region.spawn()` (the region centre) when
  no platform exists — the flat pool generators leave the bottom as air, so
  there is no standable foundation block to spawn on.
- `Git4McCommands.java`: `NO_PLATFORM_TOKEN = "none"`; the `foundation
  material` branch gains the `none` literal subform (alias + suggestion); the
  player `init` flows became the creation chain — bare `init`: name →
  material → size anvil prompts; `init <repo>` for an unassigned repository
  opens the config prompts; an already-assigned repository is a plain
  idempotent re-init with no prompts; console and the explicit default form
  keep their behavior. Empty material/size answers keep the defaults; closing
  the anvil at any prompt cancels the whole creation with nothing persisted.
  Shared helpers reused by the GUI: `parseFoundationMaterialAnswer`,
  `parseBaseSizeAnswer`, `foundationMaterialDisplay`,
  `foundationMaterialMessage` (no-platform wording: "no foundation layer is
  laid"), and `createRepositoryWithFoundation` — the shared apply step (create
  repo → persist material/size through the metadata store, which assigns the
  pool entry → initialize the workspace, so the first lay already uses the
  config). Help line updated to `material <block>|none`.
- `Git4McGui.java`: the "Initialize repository" `promptRepository` mirrors the
  same chain (name → material → size) through the shared helpers and
  `createRepositoryWithFoundation`, then opens the workspace menu; the
  creation-entry lore in the three menus (main menu, empty main menu,
  repository list) advertises the foundation configuration; `openBaseConfig`
  gains a direct "No platform" item (slot 14, `Items.BARRIER`) that persists
  the sentinel and renders it in the lore.
- `Git4McService.java`: javadocs only — the facade documents the sentinel as a
  valid persisted material and the no-platform laying semantics.

**Tests** (focused classes green, then the full gate)

- `Git4McFoundationCommandTest` (+8, 16 total): the `none` literal (including
  alias and suggestion), the bare anvil `none` answer, the `init <repo>`
  creation flow laying the configured material on the first lay, the bare
  creation flow with `none` + empty size, cancellation at either prompt
  persisting nothing, the assigned-repository plain re-init, console default
  behavior, and the shared helper parsing/message wording. New world stubs
  (`stubPoolLevelFor`, `writeBlock`) and an `anvilMenu` helper refactor;
  `setUp` stubs `server.isSameThread()` true.
- `Git4McGuiBaseConfigTest` (+3, 9 total): the "No platform" slot-14 item +
  lore, the `none` token in the material prompt, and the Initialize repository
  flow against a mocked facade with call-order verification. `Items.COMPASS`
  added to the bound-item set.
- `WorkspacePoolContentOperationsTest` (+3, 17 total): no-platform lays
  nothing and stays idempotent, switching material keeps the existing
  foundation until an explicit reset (which then clears to air), and foreign
  bottom blocks are ordinary content.
- `PlayerSelectTeleportTest` (+2, 18 total): centre-spawn teleport fallback
  for no-platform, with and without a safe spawn. New `writeMetadataRowV3`
  helper.
- `DimensionMetadataTest` (+1, 26 total): sentinel v3 round trip +
  replace-in-place.
- `PoolWorkspaceFlowTest` (+1, 5 total):
  `theFoundationIsSavedContentInCapturesAndExports` — the formal proof that
  the platform is saved content: a bedrock floor is laid, the 16×16 capture
  records it, the dense 16×32×16 export records it, and the result has
  bedrock at (5,0,5) with air above.

**Verification**

- `./gradlew clean test jar` → BUILD SUCCESSFUL, 47 suites, 450 tests, 0
  failures, 0 errors (baseline before this work: 47 suites, 432 tests;
  +18 tests across the six classes above).

**Remaining risk / follow-ups**

- The wiki refresh for the creation flows, the `none` token, and the "No
  platform" GUI item is outstanding (this session was scoped to not touch
  `wiki/`; `AGENTS.md` expects it — pick it up in a follow-up task).
- No runtime smoke was run in this session; if performed, use a fresh
  isolated save under `/tmp/opencode/`, never `run/world`.
- Client rendering of the new prompts/items remains real-client verification;
  the unit tests materialize the real chest menus and drive real clicks, but
  cannot render the client GUI.
- The no-platform centre-spawn fallback is a behavioral change for teleport
  safety (the flat pool bottom is air); it is covered by tests but not yet
  observed in a live client.

### Final verification handoff (runtime smoke + wiki reconciliation + queue, 2027-01-01)

**Runtime smoke (console scope, fresh isolated save).** A fresh isolated
dedicated server under `/tmp/opencode/git4mc-smoke-35/` (project copy, fresh
`run/`, FIFO console — never `run/world`) exercised the task-35 surface across
two sessions with a restart:

- Session 1: console `init smoke35` (default behavior, no anvil);
  `foundation show` reported the defaults (bedrock, Y 0, 64×256×64);
  `foundation material minecraft:stone` → `minecraft:stone`;
  `foundation material none` → "no platform: no foundation layer is laid" and
  `none (no platform)`; `foundation size 128 256 128` → 128×256×128;
  `foundation size 64 200 64` + `foundation level 30` → Y 30, 64×200×64.
- Session 2 (restart): `foundation show smoke35` read back the persisted
  configuration exactly — `none (no platform)`, Y level 30, 64×200×64 —
  confirming the v3 `dimension-metadata.tsv` row (`git4mc:none` material
  field) survives a restart.
- Clean shutdowns in both sessions; zero git4mc/workspace/foundation
  exceptions. The only session-1 error lines were the benign vanilla
  first-boot `server.properties` "Failed to load properties" notice (the
  server creates the file on first run).

**Wiki reconciliation (complete).** All six wiki pages were reconciled for the
design change and verified to document it: `commands.md` (the full `foundation`
command tree, the `none` token, the creation chain, the no-platform semantics,
v3 metadata), `gui.md` (Base configuration sub-menu, the "No platform" slot-14
item, the creation chain), `architecture.md`, `agent-guide.md`, `changelog.md`
(the 0.3.0 entry), and `releases-schematics.md` (the platform-is-saved-content
decision, ROADMAP item 7 rejected). The verification lines in `changelog.md`,
`commands.md`, and `agent-guide.md` were updated from "unit-verified only /
no runtime smoke yet" to record the console-scope runtime smoke (the
player-only bare-setter and anvil creation surfaces remain real-client
verification, task 41).

**Retired-test clarification.** The worktree deletion of
`workspace/WorkspaceContentGuardTest.java` (shown as ` D` in `git status`) is
intentional, not an accidental coverage loss: task 40 (`pool-content-wiring`)
retired the `requireContentOperationsSupported` guard, deleted this 6-test
file, and replaced it with the pool-aware `WorkspacePoolContentOperationsTest`
and `PoolWorkspaceFlowTest`. The guard class is gone from `src/main`, so the
test had no target. Nothing to restore.

**Queue status.** Tasks 01–53 are complete except the three gated/blocked
items: task 15 (review-publish — owns final review + publication, requires
explicit user approval), task 41 (0.3.0 client verification — needs a real
Minecraft client), and task 42 (0.3.0 release — gated on task 15 + approval).
No further implementable task remains in the queue.

**Remaining risk / follow-ups**

- The player-only foundation surfaces (bare setter anvil prompts, the anvil
  creation chain, the Base configuration menus' client rendering) remain
  real-client verification (task 41); the console command surface and all
  server-side logic are verified.
- Publication of 0.3.0 stays gated on the task 15 review + explicit user
  approval; nothing has been committed, tagged, or pushed.