# 48 — Add `.gitignore` entity capture presets

**Status:** Open — client-test feedback received 2026-12-31.

## Source

> in the .gitignore i want to be able to not save entities (make some presets like: none, items (drops), animals)

The user's final preset-list answer was `none/items/all`.

## Goal

Extend the per-repository `.gitignore` capture policy with entity presets `none`, `items`, and `all`, while preserving existing block ignore behavior and snapshot safety.

## Current behavior

- `BuildSnapshot` captures complete non-player entity trees through the structure capture path.
- The existing `BlockIgnoreStore` and capture filtering handle blocks only; there is no entity preset setting.
- Players are already excluded from snapshots and must remain excluded unconditionally.

## Desired behavior

- Implement exactly these presets:
  - `none`: no entity-preset exclusions; capture all otherwise-eligible non-player entities.
  - `items`: omit dropped item entities (`ItemEntity`) from new captures.
  - `all`: omit every otherwise-capturable non-player entity from new captures.
- There is no separate `animals` preset in this task; use the user's final `none/items/all` list. The presets are mutually exclusive: selecting one replaces the previous selection, with `none` as the default. `all` means every capturable non-player entity; players remain excluded unconditionally.
- Persist the setting per repository with backward-compatible state: existing installations default to `none`, and existing block-ignore data remains readable.
- Apply entity filtering at capture time only. Live entities remain untouched, and old snapshots containing entities must still restore normally.
- Preserve entity boundary, UUID, rider/vehicle, and incomplete-tree safety checks when filtering a tree.
- Expose the presets through the renamed `gitignore` command and `.gitignore` GUI with operator level 2 enforcement.

## Primary files

- `src/main/java/com/sassobullo/git4mc/workspace/BuildSnapshot.java`
- `src/main/java/com/sassobullo/git4mc/workspace/WorkspaceManager.java`
- `src/main/java/com/sassobullo/git4mc/workspace/BlockIgnoreStore.java` or a versioned companion entity-policy store
- `src/main/java/com/sassobullo/git4mc/Git4McService.java`, `Git4McCommands.java`, and `Git4McGui.java`
- Snapshot/store/command/GUI tests and `wiki/commands.md`, `wiki/gui.md`, `wiki/architecture.md`

## Work

1. Persist and document one mutually exclusive entity preset per repository (default `none`), including how it interacts with existing block rules; do not implement combinable entity rules.
2. Add capture-time filtering without weakening entity-tree restoration safeguards or changing players' exclusion.
3. Add command/GUI controls using the `.gitignore` terminology from task 46.
4. Test all presets, per-repository persistence and restart, old-state readability, old-snapshot restore, item drops, animal/other entities, and entity boundary cases.
5. Coordinate overlapping command/GUI changes with tasks 46, 47, 49, and 52.

## Acceptance criteria

- Each preset has the documented capture-only behavior and persists independently per repository.
- Existing state defaults safely to `none`; existing snapshots and block-ignore rules continue to work.
- Players are never captured, and live entities are never deleted by changing a preset.
- Focused tests and the full Gradle suite pass; runtime/client verification limitations are recorded explicitly.

## Handoff notes

- **Main code (phase 3 core): implemented by the main agent**, compile green 2026-12-31. Files: `workspace/EntityPreset.java` (enum NONE/ITEMS/ALL, `settingName()`/`capturePolicy()`, `ITEM_ENTITY_ID = "minecraft:item"`, whitespace/case-tolerant `parse()`), `workspace/EntityPresetStore.java` (`entity-presets.tsv`, header `# git4mc entity presets v1`, tab-separated rows sorted by repository, default NONE, none never round-trips, atomic-only persist with in-memory rollback, `reloadIfPresent`, malformed state fails with line information), `workspace/BuildSnapshot.java` (capture overloads taking `EntityPreset`, `filterEntitiesByPreset`/`omittedByPreset` running AFTER `filterCapturedEntities` safety filtering and before `normalizeCapturedEntities`), `workspace/WorkspaceDestination.java` (`capture(List<Block>, EntityPreset)` overload), `workspace/WorkspaceManager.java` (`entityPresets` field + 5-arg convenience constructor, `captureRegion` passing `resolveEntityPreset`, `deleteRepository` clearing the preset), `Git4McService.java` (`entityPresets()`/`entityPreset()`/`setEntityPreset()` facade), `Git4McCommands.java` (`gitignore entities` subtree under both roots, `EntityPresetSpec`/`parseEntityPresetSpec`, show/set/already messages, subtree-help and main-help lines).
- **Test side (this assignment): 5 new test classes, 37 tests, all green 2026-12-31:**
  - `workspace/EntityPresetTest` (5 tests) — settingName/capturePolicy strings, `ITEM_ENTITY_ID`, parse case-insensitivity/whitespace tolerance, exact failure messages for unknown names and null.
  - `workspace/EntityPresetStoreTest` (11 tests, mirroring `BlockIgnoreStoreTest`) — default NONE, sorted deterministic round trip across simulated restarts, none-drop/clear equivalence, idempotent no-ops that never rewrite the file (content + mtime), failed-persist rollback (the `BlockIgnoreStoreTest` blocker-file pattern works here unchanged), externally-edited state picked up via `reloadIfPresent`, atomic-only writes leave no temp files, in-memory store, repository-name/preset validation, malformed state fails with file + line + reason, state-file conventions.
  - `workspace/BuildSnapshotEntityPresetTest` (11 tests) — unit coverage of the package-private `filterEntitiesByPreset` with hand-crafted tags (NONE no-op + null safety, ITEMS drops item roots and nested item passengers while parent/siblings survive with a valid `Passengers` list, ALL drops every root including id-less records, missing/empty entities tag safe, id-less records kept under ITEMS) plus integration coverage through the real `capture`/`restore` pipeline with the `BuildSnapshotTest.RestoreTestWorld`-style harness (own `EntityCaptureWorld` in this file): NONE captures zombie + dropped item, ITEMS omits the item, ALL omits every non-player entity, a `Player` mock in the live entity list is never captured under any preset (vanilla's `fillFromWorld` predicate excludes players upstream of the preset filter — pipeline order verified), and an old NONE snapshot containing entities restores normally (preset-agnostic restore path). **No limitation here: the harness places real entities** (zombie via `EntityTypes`, `ItemEntity` with bound components, like `BuildSnapshotTest`).
  - `workspace/WorkspaceManagerEntityPresetTest` (3 tests, `WorkspacePoolContentOperationsTest` harness pattern) — the stored preset reaches `captureRegion` (default NONE captures both entities; ITEMS omits the item; ALL omits all while live entities stay untouched), a manager without a preset store (legacy constructor) captures every non-player entity (null contract), and `deleteRepository` clears the stored preset (row dropped, file back to header-only).
  - `Git4McEntityPresetCommandTest` (7 tests, `Git4McIgnoreCommandTest` harness) — `parseEntityPresetSpec` unit coverage (empty/blank/null example message, single-token preset-only form, `<existingRepo> <preset>` explicit form, unknown-repository pointer message, three-token single-token refusal, unknown-preset refusal), console + player execution flows (set/already/explicit-repo/preset-only task-29 routing/no-selection error), `entity-presets.tsv` persistence incl. none-drop, operator-level gate under both roots, repository-name tab suggestions, subtree help line + description paragraph, main help line `/git4mc gitignore list | add | remove | clear | entities`, `/g4m` alias dispatch.
  - Focused-test commands (from `/workspace/git4mc` with the workspace toolchain):
    - `./gradlew test --tests 'com.sassobullo.git4mc.workspace.EntityPresetTest' --tests 'com.sassobullo.git4mc.workspace.EntityPresetStoreTest'` → BUILD SUCCESSFUL (16 tests).
    - `./gradlew test --tests 'com.sassobullo.git4mc.workspace.BuildSnapshotEntityPresetTest'` → BUILD SUCCESSFUL (11 tests).
    - `./gradlew test --tests 'com.sassobullo.git4mc.workspace.WorkspaceManagerEntityPresetTest'` → BUILD SUCCESSFUL (3 tests).
    - `./gradlew test --tests 'com.sassobullo.git4mc.Git4McEntityPresetCommandTest'` → BUILD SUCCESSFUL (7 tests).
    - Regression batch: `./gradlew test --tests 'com.sassobullo.git4mc.Git4McIgnoreCommandTest' --tests 'com.sassobullo.git4mc.Git4McCommandsAliasTest' --tests 'com.sassobullo.git4mc.Git4McCommandsRootTest' --tests 'com.sassobullo.git4mc.workspace.BlockIgnoreStoreTest' --tests 'com.sassobullo.git4mc.workspace.BuildSnapshotTest' --tests 'com.sassobullo.git4mc.workspace.WorkspaceManagerDeleteTest' --tests 'com.sassobullo.git4mc.workspace.WorkspacePoolContentOperationsTest'` → BUILD SUCCESSFUL 2026-12-31 (104 tests: 5+10+4+10+57+6+12, 0 failures) — no regressions from the phase-3 wiring; `Git4McIgnoreCommandTest` and `Git4McCommandsAliasTest` needed no changes (their help-line assertions do not conflict with the implemented lines).
- **Main-code defect fixes: none.** Every test passed against the implemented main code as-is; no changes were made to `EntityPreset*.java`, `BuildSnapshot.java`, `WorkspaceDestination.java`, `WorkspaceManager.java`, `Git4McService.java`, or `Git4McCommands.java`.
- **Wiki:** `wiki/commands.md` documents the `gitignore entities` forms under both roots (three mutually exclusive presets, default none, capture-only semantics, explicit `<repo> <preset>` form, `entity-presets.tsv` below `data/git4mc/`) in the command table and a new "Entity capture presets (task 48)" section; the stale `/git4mc ignore` table rows were renamed to the implemented `/git4mc gitignore` spelling (task 46 terminology). `wiki/architecture.md` lists `entity-presets.tsv` next to `block-ignores.tsv` and describes its v1 format and capture-path semantics.
- **PENDING — runtime/real-client verification:** not performed here; task 41 owns it. The console-runnable `gitignore entities` forms are dispatcher/service-level verified only.
- **PENDING — GUI exposure:** the `.gitignore` GUI menu exposure of the presets is a separate later agent's scope (task 47/46 GUI agent owns `Git4McGui.java`, `gui/**`, `wiki/gui.md`); this assignment did not touch it. Cross-boundary observation: the GUI agent's in-flight `gui/GitIgnoreMenu.java` edits temporarily broke `compileJava` during this assignment's regression batch (erasure clash + missing symbols); the compile recovered on its own and the batch ran green — no action taken on GUI files.

### GUI exposure (task 48) — implemented and unit-verified 2027-01-01

- **Design decisions:**
  - **Control type:** a cycling button, not an anvil or a choice submenu — a fixed 3-value enum does not need free text. The control is a `Items.SPAWNER` button (this version has no generic `Items.SPAWNER_EGG`; the monster spawner stands for entities) at the **previously reserved slot 30** of the four-row ignore menu (task 47 left 30/32/35 empty to keep the bottom row extensible; 32/35 remain empty). A primary left-click cycles none → items → all.
  - **Current-preset indication:** the button's name reads `Entity preset: <name>`; lore line 1 is the command-side capture-policy wording (`preset.capturePolicy() + "."`), line 2 is the capture-only semantics ("Players are never captured under any preset; existing snapshots keep entities"), line 3 names the next preset ("Click to switch to <next>: <next policy>").
  - **Interaction:** the click handler (`cycleEntityPreset`) re-reads the stored preset at click time, advances the cycle, persists immediately via `Git4McService.setEntityPreset`, sends the command-mirroring chat message ("Set the entity preset of '<repo>' to <name>: <policy>; existing snapshots keep them."), and re-renders the menu in place (`renderIgnoreMenu`). The generic `action(...)`/`guarded(...)` wrapper re-checks the operator permission (level 2) at click time and catches persist failures; only a primary left-click dispatches.
  - **Re-select behavior:** the cycling control always advances, so it can never land on the current preset — the command side's idempotent "already" message deliberately has no GUI counterpart (documented in `wiki/gui.md`). Mutual exclusivity is inherent: every selection replaces the previous one through the single `setEntityPreset` store.
  - **Invariants untouched:** the 27-slot entry capacity, move-out hold state (while held, a click on slot 30 aborts the hold like any other click and does not cycle), overflow-to-chat, inventory-full all-or-nothing, stale-id barriers, empty state, and the add/remove/clear anvil prompts (task 49) are unchanged. No client mod; all state work on the server thread.
- **Files changed:** `src/main/java/com/sassobullo/git4mc/Git4McGui.java` (ignore section only: `IGNORE_PRESET_SLOT = 30`, preset stack/cycle/next helpers, render hook, javadocs), new `src/test/java/com/sassobullo/git4mc/Git4McGuiEntityPresetTest.java` (9 tests), `src/test/java/com/sassobullo/git4mc/Git4McGuiBlockIgnoreTest.java` (bound `Items.SPAWNER` in the component-bind set; stubbed `entityPreset("demo") → NONE` in both mock-service helpers so the existing 22 tests keep passing with the new slot-30 render), `wiki/gui.md` (slot table, new "Entity capture presets (task 48)" subsection, verification status). No main-code file outside the ignore section was touched; `Git4McCommands.java`, `Git4McService.java`, and `workspace/` were not edited.
- **Verification (toolchain `JAVA_HOME=/workspace/git4mc-tools/jdk25`, `GRADLE_USER_HOME=/workspace/git4mc-tools/gradle-home`, from `/workspace/git4mc`):**
  - `./gradlew compileJava compileTestJava` → BUILD SUCCESSFUL (only the pre-existing `Git4McReleasePromptTest` deprecation note).
  - `./gradlew test --tests 'com.sassobullo.git4mc.Git4McGuiEntityPresetTest' --tests 'com.sassobullo.git4mc.Git4McGuiBlockIgnoreTest'` → BUILD SUCCESSFUL: 9 + 22 tests, 0 failures/errors/skipped. Coverage: current-preset display (name + policy + capture-only lore), cycle persistence via the service (NONE→ITEMS click), mutual exclusivity (3-click none→items→all→none captor sequence), click-time permission loss rejection, non-primary clicks rejected, move-out still working alongside the control (incl. `isSameItemSameComponents` + count assertion), preset-slot click while held aborts without cycling, empty/overflow states unaffected, and a real-service `entity-presets.tsv` round trip (v1 header, one row, replacement on the second click, per-repository isolation, restart restore).
  - Regression batch: `./gradlew test --tests 'com.sassobullo.git4mc.Git4McGuiReleaseStyleTest' --tests 'com.sassobullo.git4mc.Git4McGuiRepositoryIconTest' --tests 'com.sassobullo.git4mc.Git4McPlayerRoutingTest' --tests 'com.sassobullo.git4mc.Git4McIgnoreCommandTest' --tests 'com.sassobullo.git4mc.Git4McEntityPresetCommandTest' --tests 'com.sassobullo.git4mc.Git4McAnvilPromptTest'` → BUILD SUCCESSFUL (6+5+4+5+7+15 tests, 0 failures). Full Gradle suite NOT run here (concurrent agents own other areas); reconcile before publication.
- **Remaining risk:** the real-client interaction check is pending — task 41 owns it; the control's rendering, the cycle feel, and the chat/lore feedback cannot be unit-verified here (server-side menu state only).

