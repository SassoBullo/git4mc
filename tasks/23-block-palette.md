# 23 — Block palette update

**Status:** Complete (2026-12-29) — implemented and unit-verified; real-client verification remains.

## Goal

Replace the block-placement GUI palette with the requested six blocks in this exact order: bedrock, grass_block, dirt, stone, smooth_stone, glass.

## Primary files

- `src/main/java/com/sassobullo/git4mc/Git4McGui.java`
- `wiki/gui.md`

## Work

- Update only the palette in `Git4McGui.openBlocks` to use `Blocks.BEDROCK`, `Blocks.GRASS_BLOCK`, `Blocks.DIRT`, `Blocks.STONE`, `Blocks.SMOOTH_STONE`, and `Blocks.GLASS` in that order.
- Preserve the custom block-state prompt and existing navigation/placement behavior.
- Update the GUI documentation if it lists the old palette.

## Acceptance criteria

- The GUI displays exactly the six requested block choices in the requested order.
- Clicking each choice still places that block beneath the player through the existing server-side path.
- No unrelated GUI behavior changes are introduced.
- Focused tests or static verification plus a recorded build/smoke check are completed; real-client verification remains separately tracked.

## Handoff notes

- **Status:** Implemented and unit-verified (2026-12-29); real-client verification remains.
- **Dependency:** Task 22's uncommitted `Git4McGui` release-notes prompting was preserved; this task edited only the `openBlocks` palette array and added a new test file.
- **Implementation evidence:**
  - `src/main/java/com/sassobullo/git4mc/Git4McGui.java` `openBlocks`: the `BlockState[]` palette is now exactly `Blocks.BEDROCK`, `Blocks.GRASS_BLOCK`, `Blocks.DIRT`, `Blocks.STONE`, `Blocks.SMOOTH_STONE`, `Blocks.GLASS` in that order, filling slots 10–15 via the existing loop. The custom block-state prompt (slot 19), workspace/main-menu navigation (slots 22–23), click rules, pagination, and the server-side `placeBlock` path are untouched; `git diff` shows only the palette array changed in this method.
  - `wiki/gui.md` does not list the old palette (it only says "Place a common or custom block state"), so per the task scope it was left unchanged.
  - New test `src/test/java/com/sassobullo/git4mc/Git4McGuiPaletteTest.java`: drives the real `Git4McGui.openBlocks` with a mocked `ServerPlayer`, captures the opened `MenuProvider`, materializes the real `GitChestMenu`, and asserts the six palette items in slot order, that slots 16–17 (the removed old-palette entries) are empty, and that the prompt/navigation items are preserved. It verifies public menu contents, not private state.
  - Test-environment note: since Minecraft 26.x, item component prototypes are bound only during a datapack reload, so `new ItemStack(...)` throws "Components not bound yet" in plain unit tests. The full `DataComponentInitializers.build` pipeline cannot run there because some vanilla initializers resolve datapack-only tags (e.g. `minecraft:is_fire`). The test therefore binds `DataComponentMap.EMPTY` prototypes for the nine menu items via `BuiltInRegistries.ITEM.listElements()` (non-deprecated API; `Item.builtInRegistryHolder()` is deprecated). This only affects item prototypes, not the asserted item identities.
- **Verification commands (Java 25 toolchain per AGENTS.md: `JAVA_HOME=/workspace/git4mc-tools/jdk25`, `GRADLE_USER_HOME=/workspace/git4mc-tools/gradle-home`):**
  - Focused: `./gradlew test --tests 'com.sassobullo.git4mc.Git4McGuiPaletteTest'` — 2 tests passed.
  - Full: `./gradlew test` — BUILD SUCCESSFUL; 19 suites, 163 tests, 0 failures/errors at that tree state, including task 22's `Git4McTextInputTest`/`Git4McReleasePromptTest` and task 18's `DimensionMetadataTest`. The earlier “191” figure was a reporting error; the subsequent task 24 reconciliation independently verified 20 suites and 174 tests after its 11 added tests.
  - No runtime smoke test was run against `/workspace/git4mc/run/world` (per task instructions).
- **Remaining risk:** Actual chest-click behavior, client rendering of the six items, and block placement beneath the player through `placeBlockBeneath` are still unverified in a real client; the unit test covers menu contents only. The empty-prototype test shim binds item component prototypes JVM-globally for this test class; any future test that needs real prototypes (e.g. component contents) must run the reload pipeline instead.