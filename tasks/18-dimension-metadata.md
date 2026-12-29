# 18 — Dimension metadata model

**Status:** Complete (2026-12-29) — metadata model implemented and unit-verified; see handoff notes.

## Goal

Add a small save-backed metadata model for stable per-repository dimension identity and workspace bounds, without creating or loading any `ServerLevel` yet.

## Primary files

- `src/main/java/com/sassobullo/git4mc/workspace/WorkspaceLayout.java`
- A new workspace metadata store/class (name at the implementer's discretion)
- Focused tests under `src/test/java/com/sassobullo/git4mc/workspace/`
- `ROADMAP.md` (item 10)

## Work

- Follow the approved task 17 design and define the metadata format below the save's `data/git4mc/` directory.
- Persist a deterministic, stable dimension ID for each repository and its initial bounds; leave biome, time, and worldborder settings for later tasks.
- Validate repository names, dimension IDs, and positive bounds; use atomic-only persistent writes.
- Keep the existing shared layout readable as migration input, but do not migrate worlds or change current workspace behavior in this task.

## Acceptance criteria

- Metadata save/load round trips preserve repository names, dimension IDs, and bounds.
- Existing repositories receive deterministic stable IDs; duplicate or invalid assignments are rejected.
- Invalid bounds and malformed state fail explicitly rather than silently resetting data.
- Focused unit tests pass, and no world loading, teleportation, or dimension migration is introduced.

## Handoff notes

- **Status:** Complete (2026-12-29). Save-backed metadata model only; no
  `ServerLevel` creation or loading, no datapack dimension JSONs, no
  `WorkspaceManager` routing change, no teleportation, no chunk migration, and
  no change to the current shared `git4mc:workspace` behavior.
- **Implementation:** new `src/main/java/com/sassobullo/git4mc/workspace/DimensionMetadata.java`
  with tests in `src/test/java/com/sassobullo/git4mc/workspace/DimensionMetadataTest.java`.
  State file `dimension-metadata.tsv` below the server save's `data/git4mc/`
  area (`DimensionMetadata.forStateDirectory`), header
  `# git4mc dimension metadata v1`, one 8-field tab-separated line per
  repository (pool index, name, origin xyz, size xyz) in deterministic
  repository-name order. Writes are atomic-only (temp file + `ATOMIC_MOVE`,
  failures propagate with in-memory rollback), matching the `WorkspaceLayout`
  pattern; malformed state fails explicitly with file/line errors, never a
  silent reset. API without world access: `assign` (idempotent, deterministic
  SHA-256 hash + forward probing over the 64-slot pool, explicit pool-full
  error, default bounds), `entryIfPresent`, `isAssigned`, `entries`, `clear`,
  plus `dimensionId(index)` and `hashPoolIndex(name)`.
- **Bounds model:** origin `(0, 0, 0)` and size `64 × 256 × 64` per repository
  (each pool dimension is its own world, so no shared-dimension stride offset
  is needed); positive sizes are validated in the record and on load.
- **Decisions recorded** (concisely in the `ROADMAP.md` decisions log and
  repeated here): future architecture is a pre-registered dimension pool, but
  this task does not ship the pool resources; intended pool is 64 dimensions
  `git4mc:workspace_00` … `git4mc:workspace_63` with deterministic hash-based
  assignment, forward probing, and explicit pool-full failure instead of
  fallback to the shared dimension; `workspace-layout.tsv` slots remain
  readable migration input only while the new metadata is the future
  authoritative repo→dimension mapping (old layout never rewritten or
  deleted); pool levels are accepted to share overworld-derived level data for
  now, deferring per-repository clocks, gamerules, spawn, biome, time, and
  worldborder settings; `dimension_type/workspace.json` was not refreshed and
  no dimension resources were added.
- **Verification:** with `JAVA_HOME=/workspace/git4mc-tools/jdk25`,
  `PATH="$JAVA_HOME/bin:$PATH"`, `GRADLE_USER_HOME=/workspace/git4mc-tools/gradle-home`:
  `./gradlew test --tests 'com.sassobullo.git4mc.workspace.DimensionMetadataTest'`
  (14 tests, pass) and full `./gradlew test` (153 tests, 0 failures/errors,
  pass). Coverage: save/load round trips and exact persisted line format,
  deterministic IDs (idempotent reassignment and identical index across
  separate stores), pool exhaustion (all 64 indices used, 65th assignment
  fails explicitly, durable state untouched), duplicate repository/index
  rejection, 13 malformed-state cases plus non-regular-file state, persist
  failure rollback with no leftover temp files, bounds and repository-name
  validation, and a legacy-layout compatibility test proving
  `workspace-layout.tsv` stays byte-identical and readable. No runtime smoke
  test was run; `run/world` was not touched.
- **Remaining risks (later lifecycle task 10c/10d):**
  - The 64 pool dimension JSONs do not exist yet; 10c must bundle them with
    names exactly matching `DimensionMetadata.dimensionId` and keep pool
    size/naming in sync with this v1 format.
  - The metadata is not wired into `Git4McService` or commands yet; until 10c
    integrates it, runtime behavior still runs entirely on the shared
    `git4mc:workspace` dimension.
  - Format v1 has no migration policy for future fields (variable bounds,
    environment settings); a version-bump strategy is needed when roadmap
    items 8/9 land.
  - Concurrency protection is JVM-local per state file (same pattern as
    `WorkspaceLayout`). Portable failure injection beyond malformed state is
    limited under root, so atomic-move failure relies on the shared
    `AtomicWritePolicyTest` simulation pattern rather than a dedicated test.
  - Pool-full probing assumes `POOL_SIZE = 64` with two-digit names; resizing
    the pool would be a format change.