# 03 — Air-state preservation

**Status:** Complete (2026-12-29) — `./gradlew test --tests 'com.sassobullo.git4mc.workspace.BuildSnapshotTest'`: 34 tests, 0 failures; full `./gradlew test`: 95 tests, 0 failures, 0 errors (baseline 90).

## Goal

Distinguish exact vanilla air from cave air, void air, and modded air-like states throughout capture, compaction, clearing, and dense export.

## Primary files

- `src/main/java/com/sassobullo/git4mc/workspace/BuildSnapshot.java`
- `src/main/java/com/sassobullo/git4mc/workspace/WorkspaceManager.java`
- `src/test/java/com/sassobullo/git4mc/workspace/BuildSnapshotTest.java`
- `src/test/java/com/sassobullo/git4mc/schematic/SchematicExporterTest.java`

## Work

- Change compaction so only exact `Blocks.AIR` records are removed. Do not use `BlockState.isAir()` as a synonym for vanilla air.
- When clearing for a sparse restore, replace every state whose block is not exact vanilla air, including cave/void air, because omitted positions mean vanilla air on restore. Retained cave/void air records must then be placed by the snapshot.
- Review initialization and empty-region checks so cave/void air is not silently treated as permission to overwrite existing content.
- Add single-palette and multi-palette round-trip tests for all air types, with and without block-entity payloads.

## Acceptance criteria

- Capture/compact/export does not normalize cave, void, or modded air to vanilla air.
- Restore of a sparse snapshot puts exact vanilla air into omitted positions.
- Tests prove both directions of the behavior.

## Handoff notes

- This task must be coordinated with task 06 because dense export fills omitted positions.
- 2026-12-29: previous agent cancelled mid-work. Already in the tree: `isExactVanillaAir` helper; the clear loop and `compactAirBlocks` now use exact vanilla air (cave/void/modded air-like states are retained). Remaining: review `WorkspaceManager` `isAir()` uses (~lines 583, 690-691) for init/empty-region semantics, and add single-/multi-palette air round-trip tests.
- 2026-12-29 (completed): finished the review and tests. Toolchain: `JAVA_HOME=/workspace/git4mc-tools/jdk25`, `GRADLE_USER_HOME=/workspace/git4mc-tools/gradle-home`.

### Changes

- `BuildSnapshot.java` (verified the in-tree air paths; no further edits): `isExactVanillaAir(state)` is `state.getBlock() == Blocks.AIR`; capture excludes by block identity (`AIR_BLOCKS = List.of(Blocks.AIR)`), so cave/void/modded air-like states are captured as real records; `clearRegion` replaces every non-exact-vanilla-air state with exact vanilla air for sparse restore; `compactAirBlocks` drops a record only when every palette resolves its index to exact vanilla air and it carries no NBT payload; `validateCapturableBlockEntities` rejects capture of a block entity on a state that cannot host one.
- `WorkspaceManager.java`: `isRegionEmpty` now requires exact vanilla air at every position (`BuildSnapshot.isExactVanillaAir`) plus no block entity. This was the one genuinely wrong use.
- `BuildSnapshotTest.java`: added `caveAndVoidAirRoundTripRetainsAirLikeStatesAndClearsOmittedPositions`, `multiPaletteCompactionRetainsCaveAirAndPlacementFollowsEachPalette`, `captureRejectsBlockEntityOnCaveAir`, `restoreRejectsBlockEntityPayloadOnCaveAirState`, `compactionRetainsAirLikeRecordsWithBlockEntityPayloads`, plus `singlePaletteOf`/`blockAt` helpers.
- `SchematicExporterTest.java`: intentionally untouched. It has no independent air logic (it delegates to `BuildSnapshot.capture`/`exportTag`) and nothing in the suite contradicts the corrected sparse semantics. Dense export filling omitted positions is task 06.

### WorkspaceManager isAir()/air verdicts

- `isRegionEmpty` (~line 633): **fixed**. It gates `layFoundation` during initialization (~line 183 refuses when the region is not empty). With `isAir()`, cave/void air counted as empty, so a foundation could be laid over real content, and the foundation rollback (`Blocks.AIR` write, ~line 601) would then normalize the air-like states to vanilla air. A freshly generated workspace region is exact vanilla air (the 26.3 flat generator places only the configured layers), so fresh initialization is unaffected.
- `layFoundation` rollback `Blocks.AIR` write (~line 601): **correct as-is**. It writes exact vanilla air only at positions this same call overwrote with bedrock; it is not an air-like permission gate, and it is only reachable after `isRegionEmpty` passes.
- `isSafePosition` (~lines 741-742): **correct as-is**. `isAir()` is the right predicate for "physically free space" in a spawn/habitability check: cave air, void air, and modded air-like states all provide passable space, and the `isFaceSturdy` check below guards against falls. This is not a storage/overwrite-permission check, so treating air-like states as air here is intended.

### Tests

- `./gradlew test --tests 'com.sassobullo.git4mc.workspace.BuildSnapshotTest'` → 34 tests, 0 failures (29 baseline + 5 new).
- `./gradlew test` → 95 tests, 0 failures, 0 errors, 0 skipped (90 baseline + 5 new).
- The multi-palette test asserts retained positions and per-palette placement, not raw state indices: vanilla `StructureTemplate.save()` renumbers palette ids (`loadPalette`/`buildInfoList` regroup blocks by collision category, sort by position, then ids are assigned in that encounter order). Compaction semantics are unchanged by this; only the assertion style had to adapt.

### Remaining risk

- Vanilla engine short-circuit: `LevelChunk.setBlockState` skips air-flagged writes (`state.isAir()`) into a section whose `hasOnlyAir()` (`nonEmptyBlockCount == 0`) is true, and `Level.setBlock` then returns false. Cave/void air carry the `isAir` flag (both register with `Properties.air()`) and never increment `nonEmptyBlockCount`, so a snapshot whose records in a 16^3 section are exclusively air-flagged cannot land in an all-air destination section: the write is skipped, `verifyPlacedBlocks` detects the mismatch, and the restore fails loudly into its rollback path (no corruption). `clearRegion` already tolerates the same short-circuit only when the position already holds an air-flagged state. The test worlds are mocks writing straight to a map, so they cannot reproduce the chunk short-circuit. Practical exposure is small: captured cave/void air normally coexists with solid blocks in the same section, and `buildInfoList` places full-block-category records before other categories.
- No hostable air-like state exists in the vanilla/test registry (`AirBlock extends Block`, not `EntityBlock`), so the block-entity rejection tests prove the behavior with cave air; a modded air-like state that can host a block entity is not covered.
- Multi-palette files written through vanilla `StructureTemplate.save()` pair blocks by list index across palettes; if two palettes disagree on a position's collision category, vanilla's own renumbering could mispair them. That is upstream behavior outside this task's file scope; the mod's compaction/validation operate on the tag after `save()`.
- Dense export (`addMissingAirBlocks`) is deliberately unchanged here; filling omitted positions with explicit air records belongs to task 06.
