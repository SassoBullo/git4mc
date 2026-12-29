# 06 — Dense export and palettes

**Status:** Complete

## Goal

Finalize dense vanilla-structure schematic exports without exceeding quotas or changing palette meaning.

## Primary files

- `src/main/java/com/sassobullo/git4mc/workspace/BuildSnapshot.java`
- `src/main/java/com/sassobullo/git4mc/schematic/SchematicExporter.java`
- `src/test/java/com/sassobullo/git4mc/workspace/BuildSnapshotTest.java`
- `src/test/java/com/sassobullo/git4mc/schematic/SchematicExporterTest.java`

## Work

- Keep repository snapshots sparse and gzip-compressed; make exported `.nbt` files dense with explicit vanilla-air records.
- Use the separate dense-export compressed and uncompressed limits for the fully expanded tag, including SNBT export where applicable.
- Correct common-air selection and appending for multi-palette input. A state index used by a block record must remain valid in every active palette.
- Decide consistently whether a modern `palettes` list makes a stale legacy `palette` irrelevant, matching vanilla, while still rejecting malformed active data.
- Make zero-sized template handling consistent between `write`, `decode`, and export validation, or reject it at the write boundary.

## Acceptance criteria

- Dense exports contain every position in the requested volume.
- Output size limits are checked after expansion, not only on sparse input.
- Multi-palette placement and export tests pass.
- Documentation describes the final format accurately.

## Handoff notes

- Coordinate air-state changes with task 03.
- **Decisions made**
  - *Palette semantics:* a modern `palettes` list makes a stale legacy `palette` irrelevant — the modern list is used when present and the legacy `palette` is consulted only when absent (mirrors vanilla `StructureTemplate.load` and task 01's placementPalettes); malformed active data is still rejected. A present-but-empty modern `palettes` list gets its own exact-vanilla-air palette rather than falling back to legacy.
  - *Zero-size handling:* rejected at the write boundary — `BuildSnapshot.write` now calls `validateBlockVolume` unconditionally, consistent with decode and export validation, all of which require positive dimensions.
- **Changes**
  - `BuildSnapshot.write`: zero-size rejection at the write boundary.
  - `BuildSnapshot.exportTag(byte[])` (+ package-private overload with an explicit uncompressed limit): validates sparse input, expands air, then enforces the uncompressed limit on the fully expanded tag ("Dense schematic export NBT is too large"), then re-validates structure.
  - `BuildSnapshot.exportSchematic(byte[])` (+ overload): compressed limit bounds gzip output; the uncompressed bound applies after expansion.
  - `writeTag` refactored to a shared `requireUncompressedLimit(tag, limitBytes, description)`.
  - `validateBlockVolume` made public; `SchematicExporter.validateBlockVolume` delegates to it (single source of truth; rejects zero/negative dimensions).
  - `commonAirState` rewritten to use `isExactVanillaAir` (smallest index that is exact vanilla air in EVERY palette); `appendCommonAirState` pads shorter palettes then appends one common air entry at the same new index in every palette; pairing rule documented (vanilla `loadPalette` assigns list-position ids).
  - Retained cave/void/modded air-like records survive dense export and are never normalized; only exact `Blocks.AIR` fills omitted positions.
- **Verification** (toolchain `JAVA_HOME=/workspace/git4mc-tools/jdk25`, `GRADLE_USER_HOME=/workspace/git4mc-tools/gradle-home`)
  - `./gradlew test --tests 'com.sassobullo.git4mc.workspace.BuildSnapshotTest'` → 49 tests, 0 failures.
  - `./gradlew test --tests 'com.sassobullo.git4mc.schematic.SchematicExporterTest'` → 4 tests, 0 failures.
  - `./gradlew test` → 112 tests, 0 failures, 0 errors, 0 skipped (baseline 103 + 9 new).
- **Remaining risk**
  - Dense-export quota constants (`MAX_EXPORT_NBT_BYTES` = 512 MiB, `MAX_EXPORT_COMPRESSED_BYTES` = 128 MiB) are asserted in tests but are policy values; a future quota change needs the constants and the `denseExportLimitsApplyToTheFullyExpandedTagNotTheSparseInput` test updated together.
  - The common-air append relies on vanilla pairing blocks by palette list index; if upstream vanilla changes `loadPalette`/`save` pairing, multi-palette placement could drift. Covered by `denseExportReusesCommonAirIndexAndPlacementRoundTripsPerPalette`.
