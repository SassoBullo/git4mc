# 47 — Container-based `.gitignore` list and move-out removal

**Status:** Open — client-test feedback received 2026-12-31.

## Source

> the list function for ignored blocks isn't great, I would display the blocks as a list of blocks contained in a container and use the chat only if they don't fit. In this inventory I would also give the option to move the blocks (for example) in the player inventory to remove them.

The user chose the move-item-out interaction.

## Goal

Replace the chat-only ignored-block listing with a container-first `.gitignore` GUI. Display ignored blocks as item entries in a container, use chat only for entries that do not fit, and allow moving an entry into the player inventory to remove its ignore rule.

## Current behavior

- `Git4McGui.sendIgnoredBlocks` sends every ignored block ID as a separate chat message.
- `openBlockIgnores` provides add/list/remove/clear buttons rather than a container representation of the rules.
- `GitChestMenu` currently consumes every click and treats its items as cosmetic; it does not support moving entries out to the player inventory.

## Desired behavior

- Show ignored blocks as a container list of item representations, with a clear empty state and a chat fallback only when the entries cannot fit in the container.
- Implement the approved interaction: moving a virtual ignored-block entry into the player inventory removes that ignore rule and persists the change immediately.
- The moved entry is a virtual representation, not a real block drop or a duplicated item. Moving it must not alter live world blocks or create item entities.
- Stale or unresolvable block IDs must remain listable and removable without failing the whole GUI.
- Extend the container menu carefully so the new interaction does not violate the existing primary-left-click action rule, operator level 2 re-checks, or server-thread requirements.
- Coordinate terminology with task 46 and text entry with task 49.

## Primary files

- `src/main/java/com/sassobullo/git4mc/Git4McGui.java`
- `src/main/java/com/sassobullo/git4mc/gui/GitChestMenu.java`
- `src/main/java/com/sassobullo/git4mc/workspace/BlockIgnoreStore.java` only if persistence needs adjustment
- Focused GUI/menu tests and `wiki/gui.md`

## Work

1. Design the container capacity, item representation, overflow behavior, and exact move-out click sequence before changing menu click handling.
2. Implement the virtual entries and transactional rule removal with no real item spawn or duplication.
3. Add tests for list rendering, overflow, move-out removal, stale IDs, persistence, non-primary clicks, and click-time permission checks.
4. Perform a real-client interaction check when available and update the GUI wiki with the exact interaction.

## Acceptance criteria

- Ignored blocks are displayed in a container rather than always as chat lines; chat is used only for overflow.
- Moving a virtual entry to the player inventory removes exactly the corresponding rule and persists it, without changing live blocks or duplicating items.
- Empty, stale, and overflow states are understandable and safe.
- Existing primary-left-click and operator-permission invariants remain enforced.
- Focused tests and the full Gradle suite pass; real-client verification is recorded separately.

## Handoff notes

**Status (this agent):** implemented and unit-verified; real-client interaction check pending (task 41 owns client verification).

### Design decisions
- New `gui/GitIgnoreMenu.java`: a `GitChestMenu` subclass that registers virtual `.gitignore` entries and mediates the move-out gesture through a server-side hold state. It keeps every base guarantee (vanilla taking, drag-to-hotbar, number-key swaps, quick moves, and drops stay rejected; the container is still cleared on close) and adds only the move-out interaction, which never routes through vanilla click logic. Key API: `openMoveOut(player, title, rows, initializer)` (renamed from `open` to avoid a static-name clash with the inherited `GitChestMenu.open(..., Consumer<GitChestMenu>)`), `setEntry(slot, display, heldDisplay, MoveOut)`, `clearEntries()`, `setPickUpListener(...)`, `isHolding()`, `getHeldSlot()`. Click dispatch: while holding, a primary left-click on the held slot puts it back and a primary left-click on a player-inventory slot (`slot >= rows*9`) completes the move; every other click aborts the hold and is consumed. Without a held entry, behavior is identical to the base `GitChestMenu`.
- `GitChestMenu.validateRows` and `checkChestSlot` changed `private`→`protected` for subclass reuse.
- `Git4McGui.java` ignore section rewritten:
  - `openBlockIgnores` opens a four-row `GitIgnoreMenu` titled `.gitignore: <repo>` via `openMoveOut`.
  - Layout: slots 0–26 = virtual entries (capacity 27), 27=Add, 28=Remove, 29=Clear, 31=overflow indicator, 33=Workspace back, 34=Main menu back. Slots 30/32/35 are left empty on purpose, keeping the bottom row extensible for task 48's preset UI (no preset UI added here).
  - `renderIgnoreMenu` re-renders in place on open/clear/move-out so no entry or rule is ever duplicated.
  - Move-out handler (`registerIgnoreEntry`): re-checks the operator permission at click time; pre-checks inventory space (`getFreeSlot`/`getSlotWithRemainingSpace`) before touching the rule; removes exactly one rule via `service.removeIgnoredBlock` (persists immediately, skips the registry check); defensive rollback via `addIgnoredBlock` if the add still fails; materializes the stack as a real item (count 1) via `player.getInventory().add`. Never spawns an item entity and never alters a live block.
  - Stale/unresolvable ids render as an `Items.BARRIER` placeholder ("Unresolvable block id; captures skip it") and stay listable/removable; a block without an item form gets its own lore.
  - Empty state: slot 0 `Items.BARRIER` ".gitignore is empty".
  - Overflow: entries beyond 27 are listed in chat on open (`sendIgnoreOverflow`) and on demand via the slot-31 indicator ("N more in chat").
- Workspace menu slot 24 changed from `Items.BARRIER` "Block ignore filter" to `Items.PAPER` ".gitignore" (task 46 wording).

### Invariants preserved
- Server-thread world access (menu init and clicks run on the server thread).
- Only primary left-click (`ContainerInput.PICKUP`, button 0) triggers an action.
- Operator level-2 re-checked at click time (on menu open and during move-out).
- `Git4McTextInput` chat-prompt flows UNTOUCHED (task 49 owns them). `Git4McCommands.java` and `workspace/` main code untouched.

### Verification evidence
- Toolchain (every gradle command): `export JAVA_HOME=/workspace/git4mc-tools/jdk25; export PATH="$JAVA_HOME/bin:$PATH"; export GRADLE_USER_HOME=/workspace/git4mc-tools/gradle-home` from `/workspace/git4mc`.
- `./gradlew compileJava compileTestJava` — PASS (pre-existing `Git4McReleasePromptTest` deprecation note only).
- `./gradlew test --tests 'com.sassobullo.git4mc.Git4McGuiBlockIgnoreTest'` — PASS, 22 tests, 0 failures/errors/skipped. Covers wording, rendering, empty state, overflow-to-chat, move-out removal + materialization, inventory-full rejection, permission re-check, stale ids, put-back, non-primary clicks, click-time permission, real-service persistence/restore, and the v1 TSV format.
- Cross-boundary GUI classes also run and PASS: `Git4McGuiPaletteTest`, `Git4McLogHeadMarkerTest`, `Git4McGuiRepositoryIconTest`, `Git4McPlayerRoutingTest`, `Git4McReleaseStyleTest`, `Git4McIgnoreCommandTest`, `Git4McDeleteAndOverworldTest`.
  - `Git4McGuiRepositoryIconTest` first failed with "Components not bound yet" because the intentional workspace slot-24 change to `Items.PAPER` was missing from its `bindIconGuiItemComponents` set. Fixed by adding `Items.PAPER` to that set (the file matches the owned glob `Git4McGui*Test.java`); re-run PASS.

### Remaining risk / pending
- Real-client interaction NOT verified (no real Minecraft client in this environment). The move-out gesture, hold-state lore, overflow-indicator click, and client rendering of entries are statically reviewed only; client verification is owned by task 41.
- Full Gradle suite was not run by this agent (focused classes only, per instructions); the main agent should run the full suite after reconciliation.
- Do not commit/push; `tasks/15-review-publish.md` owns final review and publication.
