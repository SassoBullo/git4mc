# 30 — Block ignore filter for commits

**Status:** Complete (2026-12-31) — source: GitHub issue #1 "gitignore".

## Source (GitHub issue #1)

> Aggiungere un filtro per non committare certi blocchi (come un .gitignore)

Add a filter so certain blocks are not committed (like a `.gitignore`).

## Goal

Let a repository configure an ignore filter so selected blocks (or positions) are excluded from capture — and therefore from commits, releases, and schematic exports — without removing them from the live world.

## Current behavior

- `BuildSnapshot.capture` / `captureTemplate` captures every non-vanilla-air block in the region through `StructureTemplate.fillFromWorld`, using the `AIR_BLOCKS` predicate as the only exclusion.
- There is no per-repository ignore configuration; whatever is in the region is captured.
- Captured bytes feed `SnapshotStore.commitSnapshot`, releases, and the schematic export paths.

## Desired behavior

- A per-repository ignore list that capture respects, so ignored blocks are omitted from snapshots but remain visible/editable in the live world (capture-only, not world-destroying).
- Persist the setting per repository and expose configuration through an operator-gated command and/or GUI prompt.
- Decide and document the granularity: block registry IDs, positions, and/or region patterns (the issue says "certain blocks … like a `.gitignore`", so block-type filtering is the baseline; position/region filtering is an optional extension).

## Primary files

- `src/main/java/com/sassobullo/git4mc/workspace/BuildSnapshot.java` (`capture`, `captureTemplate`, `AIR_BLOCKS` predicate, `writeTag`)
- `src/main/java/com/sassobullo/git4mc/workspace/WorkspaceManager.java` (`captureWorkspace`, `captureRegion`)
- Per-repository settings persistence: `workspace/DimensionMetadata.java` or a new store (bump state format if needed; keep older versions readable)
- `src/main/java/com/sassobullo/git4mc/Git4McCommands.java` and `Git4McGui.java` (configuration UX)
- `wiki/commands.md`, `wiki/gui.md`

## Work

- Decide ignore granularity and semantics (capture-only vs world-altering; block-type vs position/region patterns) and record the decision.
- Persist per-repository ignore settings in the existing metadata/settings store; keep backward-readable state.
- Apply the filter at capture time (extend the exclusion predicate or post-filter the template) so ignored blocks are omitted from committed/exported snapshots.
- Add operator-gated configuration UX (command + GUI prompt) to set/clear ignore entries.
- Ensure restoring/checking out older snapshots that still contain now-ignored blocks keeps working (ignore is capture-only and must not corrupt loads).
- Update the wiki.

## Acceptance criteria

- Configured blocks/positions are excluded from captured snapshots (commits, releases, exports) but remain in the live world.
- Ignore settings persist per repository across restarts.
- Older snapshots containing ignored blocks still load and restore.
- Configuration is operator-gated and reachable from both a command and the GUI.
- Focused tests plus the full Gradle suite pass.

## Handoff notes

Completed 2026-12-31. All work is uncommitted (per the operating contract); nothing was pushed.

### Decisions

- **Granularity: block registry IDs only.** The issue asked for "certain blocks … like a `.gitignore`", so whole-block filtering is the baseline; position/region patterns were deliberately not added. Exclusion is whole-block: block-state properties are irrelevant to capture exclusion, so `add` stores the normalized registry ID (`oak_stairs[facing=north]` → `minecraft:oak_stairs`), mirroring the display-icon flow.
- **Capture-only semantics.** Ignored blocks stay in the live world and in already committed snapshots; only new captures omit them. The filter therefore applies at the single production capture point, `WorkspaceManager.captureRegion` (the only path feeding commits, releases, and workspace exports — `SchematicExporter` is region-generic and committed-ref/release exports read stored bytes, which correctly keep their ignored blocks).
- **Dedicated store, not `DimensionMetadata`.** `workspace/BlockIgnoreStore` persists `data/git4mc/block-ignores.tsv` (format v1: header `# git4mc block ignore rules v1`, then one tab-separated row per repository with a non-empty list — repository name plus `;`-joined sorted IDs; repository rows sorted). The metadata store owns dimension-pool identity, bounds, and icons and assigns a pool slot on first use; the ignore list is pure capture policy and must work for every repository shape without side effects. Writes are atomic-only with in-memory rollback on persist failure; no-op mutations never rewrite the file; a structurally malformed state fails explicitly (task 18 contract); an empty ID field loads as "ignores nothing" and never round-trips as a row.
- **Boundary validation asymmetry.** `add` (command and GUI) validates against the block registry and persists only the normalized ID. `remove` deliberately skips the registry check so a stale entry — one whose block no longer resolves — stays removable without clearing the whole list; the store still validates the identifier's basic shape (1–128 chars, no whitespace/control chars/`;`).
- **Unresolvable IDs never fail a capture.** `WorkspaceManager.resolveIgnoredBlocks` skips an ID that no longer resolves (data pack/mod change) with a server-side warning instead of wedging every commit of the repository.
- **Mechanism.** The ignored blocks join vanilla's `StructureTemplate.fillFromWorld` exclusion list (the same mechanism as the exact-vanilla-air exclusion), so an ignored block's block entity is omitted with it; `BuildSnapshot.validateCapturableBlockEntities` exempts ignored positions from the "block entity without block" check. Restore is untouched: older snapshots containing now-ignored blocks load and restore normally.

### What changed

- `workspace/BlockIgnoreStore.java` (new): the v1 store above — `ignoredBlocks`, `isIgnored`, `add`, `remove`, `clear`, atomic-only persist with rollback, explicit malformed-state failure.
- `workspace/BuildSnapshot.java`: `capture(level, region, ignoredBlocks)` / `capture(level, origin, size, ignoredBlocks)` overloads merging the ignore list into the exclusion list; the no-ignore variants delegate with an empty list.
- `workspace/WorkspaceManager.java`: filtered `captureRegion` plus `resolveIgnoredBlocks` (registry resolution, warn-and-skip for stale IDs); the store is wired through the existing constructor chain (null store = no filtering, for tools/tests).
- `Git4McService.java`: `blockIgnores()` store accessor plus the `ignoredBlocks` / `addIgnoredBlock` / `removeIgnoredBlock` / `clearIgnoredBlocks` façade methods.
- `Git4McCommands.java`: the `/git4mc ignore` subtree (identical under `/g4m`): bare `ignore` sends help; `list [repo]`, `add <spec>`, `remove <spec>`, `clear [repo]`. The greedy `<spec>` disambiguates at runtime (`IgnoreSpec`/`parseIgnoreSpec`): one token is a block ID for the source's resolved repository (task 29 routing), two tokens are `<repo> <block>` with a repository-existence check, three or more tokens are rejected. `add` normalizes via the registry; `remove` skips it. Operator level 2 throughout (the shared tree gate).
- `Git4McGui.java`: workspace-menu slot 24 (BARRIER, "Block ignore filter") opens `openBlockIgnores` — add (WRITABLE_BOOK, slot 10, chat prompt validated + normalized at the GUI boundary), list (PAPER, slot 11), remove (REDSTONE, slot 12, prompt without the registry check), clear (CHEST, slot 13), and the navigation row (ARROW/CHEST, slots 22/23). Only primary left-clicks trigger actions (existing `GitChestMenu` gating) and every action re-checks operator permission when clicked. Added the shared `Git4McGui.normalizeBlockId(CommandBuildContext, String)` helper.

### Tests run

- `BlockIgnoreStoreTest` (new, 10/10): round trip, sorted rows, idempotent no-ops, row removal on last ID, malformed-state failure, empty-ID tolerance, persist-failure rollback, file conventions.
- `Git4McIgnoreCommandTest` (new, 5/5): spec parsing/disambiguation, operator gate, console and player round trips through a real service, error messages.
- `Git4McGuiBlockIgnoreTest` (new, 10/10): workspace-menu entry, ignore-menu layout, add validation/normalization, invalid-input rejection, remove-skips-registry (stale entry + unlisted ID), list/clear reporting, non-primary clicks, click-time permission re-check, and a real-service v1-format persistence + restart-restore flow.
- `BuildSnapshotTest` (+3, now 54): ignore omission including the block entity, cave-air entity exemption at ignored positions, old-snapshot restore compatibility plus new-capture air fill.
- Full suite: `./gradlew test` — **32 suites, 271 tests, 0 failures** (baseline was 29 suites / 243 tests).

### Remaining risk

- The GUI ignore menu and the chat prompts are unit-tested through real menu materialization and a mocked player only; as with every GUI behavior in this environment there is no real-client verification yet.
- No dedicated runtime smoke (fresh isolated server) was run for this task; the command surface is verified at dispatcher/service level against a real `Git4McService` below a temp directory, and the persisted format is covered by the real-service persistence test. A console-scope smoke remains a reasonable follow-up.
- Stale ignore IDs surface only as server-side warnings at capture time; the list itself keeps them until removed (by design, so they stay removable).