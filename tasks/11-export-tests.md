# 11 — Export regression tests

**Status:** Complete (2026-12-29) — full `./gradlew test`: 117 tests, 0 failures, 0 errors (baseline 112); focused `SchematicExportServiceTest`: 5 tests, 0 failures.

## Goal

Cover schematic export identity and dense-format behavior.

## Primary files

- `src/main/java/com/sassobullo/git4mc/Git4McService.java`
- `src/test/java/com/sassobullo/git4mc/schematic/SchematicExporterTest.java`
- `src/test/java/com/sassobullo/git4mc/workspace/BuildSnapshotTest.java`
- Add a focused service/export test if needed.

## Work

- Test that exports with the same readable repository/revision prefix but different revision keys or snapshot bytes receive different hashed filenames.
- Test exact-tag export with `export-release`/`exportReleaseSchematic`, ensuring a same-named branch cannot change the selected bytes.
- Verify dense exports include explicit air records, including positions omitted from sparse snapshots, and retain meaningful non-vanilla air states.
- Keep generated exports out of the Git repository.

## Acceptance criteria

- Filename hash inputs are covered by a regression test, not just inspected manually.
- Dense-air and exact-tag tests pass.
- Export documentation names the final command and filename behavior.

## Handoff notes

- Coordinate with tasks 06 and 10; avoid testing a private implementation detail without a clear behavioral assertion.

### Handoff notes (task 11 implementation)

- Added `src/test/java/com/sassobullo/git4mc/SchematicExportServiceTest.java` (5 tests, service boundary, mocked `MinecraftServer` + `@TempDir`, same pattern as `AtomicWritePolicyTest`):
  - `fileNameHashInputsCoverRevisionKeysAndSnapshotBytes`: asserts the hash inputs directly — `workspace`/`ref:x`/`release:x` revision keys with colliding readable parts produce distinct names, different snapshot bytes (and different repositories) produce distinct names, identical inputs stay deterministic.
  - `releaseExportReadsExactTagBytesWhileSameNamedBranchShadowsRefReads`: a branch named `v1` at a newer commit shadows the short name for general reads, but `exportReleaseSchematic` still writes the exact `refs/tags/v1` bytes; the ref export gets the branch bytes; both names share the `demo-v1-` prefix but differ; exports verified under `exportDirectory()` and outside the Git repository directory.
  - `activeRepositoryExportOverloadUsesTheSameRevisionKeyAsExplicitRef`: seeds repository + workspace-layout slot + `active-repository` state file before service construction (a stale selection without a layout assignment is ignored by design), then proves `exportActiveSchematic(ref)` resolves identically to `exportSchematic(repo, ref)` while the release overload stays on exact tag bytes.
  - `differentSnapshotBytesUnderTheSameReadablePrefixProduceDifferentNames`: same repo/ref text, different committed bytes → distinct `demo-HEAD-*` names, both files survive side by side with correct contents.
  - `serviceExportDensifiesSparseSnapshotSoEveryPositionIsRecorded`: the genuinely missing dense-coverage piece — a committed sparse 2×1×2 snapshot (2 records) exported through `exportSchematic`, then the written file decoded: all 4 positions present exactly once, omitted positions are explicit exact-vanilla-air records, retained block unchanged, and `BuildSnapshot.decode` succeeds with the expected size.
- Test seam: `Git4McService.fileName` changed from `private` to package-private (with a javadoc noting why). No behavior change; production callers still go through `writeSchematic`. The seam test asserts distinctness/determinism of the hash inputs (behavioral), not implementation internals.
- Dense-coverage audit verdict: task 06 already covers explicit air records for omitted positions, cave/void/modded air-like retention, common-air index reuse/appending across palettes, and compressed/uncompressed quotas enforced after expansion (`BuildSnapshotTest.denseExport*`, `SchematicExporterTest.exportStructureDensifies*`/`exportSnbtWritesDenseRecords*`). No duplication added; only the service-level sparse→export→decode round trip was missing and was added.
- Documentation: `wiki/releases-schematics.md` now documents the `<repository>-<revision>-<hash>.nbt` filename behavior (hash over repository + revision key + exported bytes) and the exact-tag/branch-shadowing rule, and drops the stale "remaining regression coverage" pointer to this task. `wiki/commands.md` keeps `export-schematic`/`export-release` as the final command names and adds the filename behavior sentence.
- Tests run: focused `./gradlew test --tests 'com.sassobullo.git4mc.SchematicExportServiceTest'` (5/5 pass), then full `./gradlew test`: **117 tests, 0 failures, 0 errors, 0 skipped** (baseline 112 + 5 new). Toolchain: JDK 25 at `/workspace/git4mc-tools/jdk25`, `GRADLE_USER_HOME=/workspace/git4mc-tools/gradle-home`.
- Remaining risk: the workspace-revision-key variant (`workspace` vs `ref:workspace` with identical bytes) is only covered at the `fileName` seam because a live workspace capture needs a real level; the public-API tests cover `ref:` and `release:` keys end to end. Export filenames are content-addressed, so an unchanged export path is overwritten in place by design (covered by `AtomicWritePolicyTest`).
