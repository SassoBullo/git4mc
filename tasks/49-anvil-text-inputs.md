# 49 — Replace single-line chat inputs with an anvil GUI

**Status:** Implemented — focused tests green 2026-12-31; pending full-suite reconciliation and task 41 real-client verification.

## Source

> in every text input try using a custom anvil gui instead of the chat. instead of doing "none" to enter an empty description now you can just make the player take the final object from the anvil with an empty name and make some suggestions, like in the first commit suggest the commit name in "initial commit".

The user subsequently clarified that multiline descriptions/notes and delete confirmation remain chat.

## Goal

Use a server-side anvil-based text input flow for all eligible single-line git4mc prompts, with context suggestions and an empty-result submission mechanism, while retaining chat for multiline fields and destructive delete confirmation.

## Current behavior

- `Git4McTextInput` is a chat-backed state machine.
- Single-line prompts include repository names, commit subjects, checkout refs, release names, custom block states, HTTP ports, repository icons, and ignore add/remove IDs.
- Commit descriptions, release notes, and delete confirmation use the same chat prompt mechanism; the latter are explicitly excluded from this task's anvil migration.

## Desired behavior

- Migrate every eligible single-line prompt to the anvil flow under both command roots and in the GUI, without requiring a client mod on dedicated servers.
- Taking the final anvil object submits its rename value. For an optional value, taking a final object with an empty name submits an empty value instead of requiring the player to type `none`.
- Closing the anvil without taking the final object cancels the operation; do not commit, create, delete, or change settings as a result of cancellation.
- Required fields still reject blank values. Optional empty values must be distinguished from cancellation.
- Provide useful initial text/suggestions, including `initial commit` for a first commit, and relevant existing values for refs, repository names, icons, or block IDs where applicable.
- Retain chat for multiline commit descriptions and release notes and for delete confirmation, including their existing cancellation and release-notes `none` behavior unless a later task explicitly changes it.
- Preserve operator level 2 checks, primary-click action gating, server-thread world access, and validation at the point of use.

## Primary files

- `src/main/java/com/sassobullo/git4mc/Git4McTextInput.java`
- `src/main/java/com/sassobullo/git4mc/Git4McGui.java`
- `src/main/java/com/sassobullo/git4mc/Git4McCommands.java` where prompt flows are shared
- New anvil/menu/input classes as needed and focused tests
- `wiki/gui.md`, `wiki/commands.md`, and task 41's verification checklist

## Work

1. Investigate the Minecraft 26.3 server-side anvil menu and packet behavior available to this server-side mod. If the required flow cannot be implemented without a client mod, stop and report that constraint instead of silently breaking dedicated-server compatibility.
2. Build a reusable anvil input flow with submit, empty-value, cancel, validation, suggestion, and permission/timeout cleanup semantics.
3. Migrate the eligible single-line prompts and leave the documented chat exceptions intact.
4. Add tests for submission, empty optional values, required blanks, cancellation, suggestions, wrong-player/timeout cleanup, permissions, and both command roots.
5. Update documentation and perform real-client verification of the actual anvil interaction when available.

## Acceptance criteria

- Every eligible single-line prompt uses the anvil flow; multiline descriptions/notes and delete confirmation remain in chat as requested.
- Empty optional submission and cancellation have distinct, tested behavior and never cause accidental destructive changes.
- Suggestions work, including the first-commit `initial commit` suggestion.
- Dedicated-server players need no client mod, and operator/server-thread invariants are preserved.
- Focused tests and the full Gradle suite pass; real-client behavior is explicitly verified or remains a release-blocking risk.

## Handoff notes

- Not started. This is a cross-cutting UI task; coordinate its source changes with tasks 45–48 and 50 rather than implementing overlapping prompt edits independently.

- Implemented 2026-12-31. The coordination caveat above still applies to the tree: tasks 45 (inline `subject | description`), 46/47 (`.gitignore` wording/container), and 48 (entity presets) had concurrent uncommitted edits in `Git4McCommands.java`/`Git4McGui.java` while this task landed; every edit here was made against a fresh read and preserves all of that work. Nothing was committed, tagged, or pushed.

### Design

- **`Git4McAnvilPrompt`** (new, root package): the anvil counterpart of `Git4McTextInput`. A static `ConcurrentHashMap<UUID, Request>` holds one pending `Request(prompt, suggestion, required, onSubmit)` per player. `open()` cancels any pending chat prompt first (the two machines are mutually exclusive), registers the record, opens the menu via a `SimpleMenuProvider` (so `ServerPlayer.openMenu` closes any previously open menu — see evidence below), then sends the chat hints. `allowsTake`/`complete`/`cancelIfPending` are the menu's hooks; every hook resolves through an identity guard (`current == menu.request()`), so a stale menu, a replaced record, a wrong player, or a non-player source can never act. `complete()` consumes the record atomically (`PENDING.remove(uuid, request)`) BEFORE the callback runs, so a callback that opens the next menu/prompt is never cancelled by the anvil close; a callback `RuntimeException` is reported like the chat prompt's and the record stays consumed. The anvil closes after submit only while it is still the open container.
- **`Git4McAnvilMenu`** (new, `gui` package): a plain `AnvilMenu` subclass — the menu type stays `ANVIL`, so dedicated-server clients render the regular anvil screen with no client mod. Mechanics:
  - The input slot holds a lazily created paper placeholder; `createResult()` is overridden so the result slot ALWAYS keeps a takeable copy — renamed via `DataComponents.CUSTOM_NAME` when the text is non-blank, unnamed when blank. Vanilla empties the result slot for a blank name, which would make the empty-value submission impossible; here taking the unnamed result submits `""`.
  - `setItemName` mirrors the private vanilla `itemName`/`validateName` evolution (`StringUtil.filterText`, rejected above `MAX_NAME_LENGTH` = 50) in a tracked `text` field, then delegates to super so the vanilla rename path stays in lockstep.
  - `mayPickup` is the pre-grant gate: a required field with a blank value is rejected with a message before the item is granted (nothing materializes); taking is otherwise free and level-independent. The `cost` data slot stays 0 (super's `createResult` is never called), so there is no "too expensive" state and vanilla's XP grant in `onTake` is moot.
  - `onTake` is the submit point (vanilla grants the item first, verified in ACM bytecode `lambda$doClick$1`). `removed()` cancels the pending record (cancel-on-close). `clicked` consumes every click except a primary left-click (`button == 0`, `PICKUP`) on the result slot — the `GitChestMenu` action rule — and resyncs via `broadcastChanges()`; `quickMoveStack` returns empty.
- **Suggestions are chat hints, not pre-fill.** The anvil text field cannot be pre-filled server-side (evidence below), so `open()` advertises: the prompt line, a take-to-submit/cancel hint, an empty-name hint for optional fields, and `Suggestion: <value>` when present. Chosen suggestions: commit subject `initial commit` iff `service.headCommit(repo).isEmpty()`; checkout ref = HEAD commit id (`RepoManager` has no refs-list API); ignore-remove = first currently-ignored block; HTTP port = current `config.port()`; icon = `service.repositoryIcon(repo)`; repo name / release name / block-state add = none.
- **Call sites migrated** (validation, persistence, and success wording untouched — only the transport changed): `Git4McGui` gained an `anvilPrompt(...)` helper beside the retained chat `prompt(...)`: promptIgnoreAdd, promptIgnoreRemove, custom block state (openBlocks slot 19), HTTP port (openHttp slot 11), repository name, commit subject (description stays chat), checkout ref, release name (notes stay chat), icon. Delete confirmation stays chat. `Git4McCommands` gained `requestAnvilInput(...)` beside the retained `requestInput(...)`: bare `commit` subject (description stays chat) and bare `release` name (notes stay chat); delete confirm stays chat. Both helpers re-check `canUse` (operator level 2) at open AND at submit, and wrap callback `RuntimeException`s in the existing `error`/`failure` wording.
- **Lifecycle wiring** (`Git4Mc.java`): the DISCONNECT handler now cancels both `Git4McTextInput` and `Git4McAnvilPrompt`; SERVER_STOPPED clears both. Chat↔anvil mutual exclusion needs no extra wiring: `Git4McTextInput.request` closes the container (anvil `removed()` cancels), and `Git4McAnvilPrompt.open` cancels the chat record.

### Empirical vanilla-26.3 findings (javap on the deobf jars; extracts under /tmp/opencode/g4mc-anvil/)

1. **Anvil without a block works.** `AnvilMenu(int, Inventory)` delegates to the full constructor with `ContainerLevelAccess.NULL`; `NULL.evaluate` yields `Optional.empty()`/defaults, and `ItemCombinerMenu.stillValid` is TRUE without a block — a menu opened via `MenuProvider` is fully functional.
2. **Empty-name take is possible only with an override.** Vanilla `createResult()` empties the result slot whenever the name is blank. The take chain is result-slot `ItemCombinerMenu$3.mayPickup(player)` → `menu.mayPickup(player, hasItem)`, and `onTake` fires AFTER the item is granted to the player inventory (ACM `lambda$doClick$1`). Vanilla `onTake` grants XP for the cost; with `cost` staying 0 there is no XP and no level requirement (`DataSlot.standalone()` is a plain zero slot). Visibility: `onTake`/`mayPickup`/`isValidBlock` are protected, `createResult()`/`setItemName(String)` are public, `itemName` and `cost` are private, `inputSlots`/`resultSlots` protected, constructors public.
3. **Pre-fill is IMPOSSIBLE server-side.** The client `AnvilScreen.subInit()` always calls `EditBox.setValue("")` — the field starts empty regardless of server state; `onNameChanged` sends `ServerboundRenameItemPacket` on edits only while slot 0 holds an item, and the server `handleRenameItem` requires `containerMenu instanceof AnvilMenu && stillValid`. Hence the chat-hint suggestion design.
4. **Close semantics.** Client ESC → `closeContainer()` → server `doCloseContainer` → `menu.removed(player)`; the server's `ClientboundContainerClosePacket` reaches the client as `handleContainerClose` → `LocalPlayer.clientSideCloseContainer()` with no server round trip. `ServerPlayer.openMenu(provider)` closes any previously open container FIRST (bytecode: `containerMenu != inventoryMenu` → `closeContainer()` → `doCloseContainer` → `removed(player)`) before creating the new menu — so a chest menu replaced by an anvil prompt is properly closed (its clear-on-close still runs), and an anvil→anvil replacement fires the old anvil's `removed()`; the identity guard plus register-before-open ordering in `Git4McAnvilPrompt.open` makes that close a no-op for the new record. `MenuType.ANVIL` maps to `AnvilScreen` via `MenuScreens.create` — no client mod needed.
5. **Test-environment quirks.** (a) `ItemStack` constructors need bound item-component prototypes — `Git4McAnvilMenu` creates its placeholder lazily because an eager static `ItemStack` would poison the class before any test binds components; every test constructing the menu binds `PAPER` in `@BeforeAll` (the `Git4McGuiBlockIgnoreTest` pattern). (b) This version's `ItemStack` does NOT override `equals`/`hashCode` (identity semantics) — stack comparisons in tests must use `ItemStack.isSameItemSameComponents` plus count. (c) `RemoteSlot.PLACEHOLDER.matches` is true, so `broadcastChanges()` is a safe no-op in unit tests. (d) `ServerPlayer.openMenu`/`closeContainer`/`doCloseContainer` bytecode: `/tmp/opencode/g4mc-anvil/serverplayer.txt`.

### Constraints and limitations

- The anvil text field cannot be pre-filled (finding 3): suggestions are chat hints only. A future task could revisit a custom screen only with a client-side component, which this task's no-client-mod requirement forbids.
- The server-side state machine is fully unit-testable; the real-client anvil interaction (typing, taking the result, ESC cancel, desync behavior) is task 41's verification and remains a release-blocking risk until then.
- `Git4McGuiBlockIgnoreTest` move-out assertions are untouched and still pass.

### Files changed

- New: `src/main/java/com/sassobullo/git4mc/Git4McAnvilPrompt.java`, `src/main/java/com/sassobullo/git4mc/gui/Git4McAnvilMenu.java`, `src/test/java/com/sassobullo/git4mc/Git4McAnvilPromptTest.java` (15 tests), `src/test/java/com/sassobullo/git4mc/gui/Git4McAnvilMenuTest.java` (11 tests).
- Modified: `Git4Mc.java` (lifecycle wiring), `Git4McGui.java` (`anvilPrompt` helper + 9 migrated call sites), `Git4McCommands.java` (`requestAnvilInput` helper + commit/release prompt migration), `Git4McCommitPromptTest.java`, `Git4McReleasePromptTest.java`, `Git4McGuiBlockIgnoreTest.java`, `Git4McGuiRepositoryIconTest.java` (migrated prompt assertions to the anvil flow; chat assertions kept for description/notes/`-` cancel; added anvil-cancel, `/g4m`-root, and submit-time permission-loss coverage), `wiki/gui.md`.
- `Git4McTextInput.java` is UNCHANGED (chat behavior preserved: `-` cancel token, hidden `cancel` compatibility token, `none` sentinels).

### Verification

Focused runs (never the full suite, per the task instructions), toolchain `JAVA_HOME=/workspace/git4mc-tools/jdk25`, `GRADLE_USER_HOME=/workspace/git4mc-tools/gradle-home`:

```
./gradlew test --tests 'com.sassobullo.git4mc.Git4McAnvilPromptTest' \
  --tests 'com.sassobullo.git4mc.gui.Git4McAnvilMenuTest' \
  --tests 'com.sassobullo.git4mc.Git4McCommitPromptTest' \
  --tests 'com.sassobullo.git4mc.Git4McReleasePromptTest' \
  --tests 'com.sassobullo.git4mc.Git4McGuiRepositoryIconTest' \
  --tests 'com.sassobullo.git4mc.Git4McGuiBlockIgnoreTest' \
  --tests 'com.sassobullo.git4mc.Git4McTextInputTest' \
  --tests 'com.sassobullo.git4mc.Git4McDeleteAndOverworldTest' \
  --tests 'com.sassobullo.git4mc.Git4McIgnoreCommandTest' \
  --tests 'com.sassobullo.git4mc.Git4McCommandsAliasTest' \
  --tests 'com.sassobullo.git4mc.Git4McPlayerRoutingTest' \
  --tests 'com.sassobullo.git4mc.Git4McGuiPaletteTest' \
  --tests 'com.sassobullo.git4mc.Git4McGuiReleaseStyleTest' \
  --tests 'com.sassobullo.git4mc.Git4McCommandsRootTest'
```

Result 2026-12-31: BUILD SUCCESSFUL — 126 tests, 0 failures. Coverage against the acceptance criteria: value submission, empty-name optional submission, blank-required rejection (pre-grant), cancel-on-close without side effects, suggestions (incl. `initial commit`), wrong-player/stale-menu/disconnect/server-stop cleanup, level-2 enforcement at open and at submit (`permissionLostAfterTheSubjectAnvilOpenedBlocksTheSubmit`), both command roots (`/g4m release` anvil-cancel test; `/g4m commit` prompt test), and the remaining chat prompts unchanged (`Git4McTextInputTest`, `Git4McDeleteAndOverworldTest`, description/notes assertions in the reworked tests). The full Gradle suite has NOT been run here (concurrent agents own other areas); reconcile before publication.

### Cross-boundary items for the next reconciler

- **`wiki/commands.md` (another agent owns it) needs these task-49 updates:** (1) the `/git4mc commit` row — the bare form's SUBJECT prompt is now the anvil GUI (take-to-submit, cancel-on-close, `initial commit` suggestion for a first commit); only the description stays a chat prompt; (2) the `/git4mc release` row — the NAME prompt is now the anvil GUI; notes stay chat with the `none` sentinel; (3) line 3's "chat-prompt forms" wording should become "prompt forms (anvil GUI and chat)"; (4) the verification-status paragraph — the bare `commit`/`release` prompt forms now involve anvil interaction, whose real-client verification belongs to task 41.
- `wiki/gui.md` was updated for task 49 and also picked up the task-44-deferred reset-button cleanup in the icon paragraphs (task 44 handoff: "Wiki reset-mention cleanup deferred to the final documentation reconciliation"); `wiki/agent-guide.md`/`wiki/architecture.md` reset mentions remain deferred to that reconciliation.
- Task 41 (0.3.0 client verification) must verify on a real client: anvil screen rendering from a server-opened `ANVIL` menu, typing → `ServerboundRenameItemPacket` → result renaming, take-to-submit (incl. the empty-name optional submission), ESC/`-`-free cancel paths, and that no desync occurs from the consumed non-primary clicks.
- `Git4McCommands.composeCommitMessage`'s javadoc still says "The inline `commit <message>` form bypasses the helper and remains subject-only" — stale since task 45 made the inline form parse `subject | description` through the same helper; left untouched (task 45's area) for its owner to fix.
