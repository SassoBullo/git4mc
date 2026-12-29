# 26 — Bundle pool dimension resources

**Status:** Complete (2026-12-29) — 64 pool dimension resources shipped, shared dimension type refreshed to the task 25 clock decision, focused consistency test added, isolated-server verification passed.

## Goal

Ship the 64 pre-registered pool dimensions `git4mc:workspace_00` through `git4mc:workspace_63`, exactly matching `DimensionMetadata` IDs, without routing repositories or migrating saves yet.

## Primary files

- `src/main/resources/data/git4mc/dimension/`
- `src/main/resources/data/git4mc/dimension_type/`
- `src/main/java/com/sassobullo/git4mc/workspace/DimensionMetadata.java`
- Focused resource/metadata tests
- `wiki/architecture.md`

## Work

- After the task 25 prototype, add dimension JSONs for all 64 pool IDs with exact zero-padded names.
- Reuse the prototype-approved dimension type and flat void generator initially; refresh `dimension_type/workspace.json` if required for Minecraft 26.3 while retaining the current `min_y=0` and `height=256` bounds.
- Add resource/metadata consistency coverage so every `DimensionMetadata.dimensionId(index)` has exactly one bundled dimension and no IDs are missing or duplicated.
- Verify a fresh isolated server starts and stops cleanly, all pool levels resolve, chunks remain lazy, and data survives restart. Keep the legacy `git4mc:workspace` dimension untouched for now.
- Do not route repositories, migrate saves, or add per-repository biome/time/worldborder settings in this task.

## Acceptance criteria

- All 64 pool dimension IDs resolve on a fresh isolated server and match the metadata model.
- Startup, shutdown, chunk persistence, and restart behavior are verified with a fresh save under `/tmp/opencode/`.
- Focused tests and the full Gradle test suite pass.
- No repository routing, save migration, or environment customization is introduced.

## Handoff notes

- **Status:** Complete (2026-12-29). Shipped the 64 pool dimension resources and
  refreshed the shared dimension type; no routing, selection, command, GUI,
  `WorkspaceManager`, or migration changes.
- **Shipped resources:**
  - `src/main/resources/data/git4mc/dimension/workspace_00.json` …
    `workspace_63.json` (64 files, byte-identical to the legacy
    `workspace.json`: `"type": "git4mc:workspace"` + the task 25-approved flat
    void generator — `minecraft:flat`, `the_void` biome, one air layer,
    empty `structure_overrides`), so each `DimensionMetadata.dimensionId(i)`
    path (`POOL_NAME_PREFIX` + `%02d`) has exactly one file.
  - `dimension_type/workspace.json` refreshed: added
    `"default_clock": "minecraft:overworld"` (the cheap shared-clock default
    from task 25; per-repo clocks remain a later environment task) and kept
    every existing key: `has_skylight`, `has_ceiling`,
    `has_ender_dragon_fight`, `coordinate_scale`, `min_y: 0`, `height: 256`,
    `logical_height: 256`, `infiniburn`, `ambient_light`,
    `monster_spawn_light_level: 15`, `monster_spawn_block_light_limit: 0`.
    Optional 26.3 keys deliberately left at defaults: `skybox`,
    `cardinal_light`, `attributes`, `timelines` (no per-repo environment
    customization in this task), `has_fixed_time` (false — the pool wants the
    cycling overworld clock).
  - **Correction to the task 25 claim:** the flat
    `monster_spawn_light_level`/`monster_spawn_block_light_limit` keys are
    NOT ignored in 26.3 — they are valid top-level codec keys. Re-audit:
    `DimensionType.createDirectCodec` embeds
    `DimensionType$MonsterSettings.CODEC` via `forGetter` with no `fieldOf`
    wrapper (javap bootstrap #13 = the `monsterSettings` getter), so the
    nested record's inner keys are flattened into the dimension-type JSON;
    all four vanilla 26.3 `dimension_type` JSONs use the flat keys (`the_end`
    uses plain int `15`, exactly like the shipped file). There is no nested
    `monster_settings` JSON key in 26.3. The keys were kept, not removed.
  - Expected side effect, documented: the legacy `git4mc:workspace`
    dimension shares the refreshed type, so it now reports the overworld
    clock (`execute in git4mc:workspace run time query time` →
    `Clock minecraft:overworld is at 294 tick(s)` instead of the previous
    "no default clock" error). Verified benign on the fresh save.
- **Tests:** new `DimensionPoolResourcesTest` (5 tests) scans
  `src/main/resources/data/git4mc/dimension/`: every `dimensionId(i)` has
  exactly one file, the directory set equals legacy + 64 zero-padded pool
  names (rejects mis-padding/stray files), each pool file parses, references
  `git4mc:workspace`, and reuses the legacy generator by structural equality;
  the type file declares the overworld clock and 0/256/256 bounds. Totals:
  before 20 suites / 174 tests → after **21 suites / 179 tests / 0 failures**;
  `./gradlew clean test jar` green, `build/libs/git4mc-0.1.1.jar` contains
  all 65 dimension files.
- **Runtime evidence** (isolated copy at `/tmp/opencode/git4mc-pool.uJXEpB/`,
  pointer `/tmp/opencode/git4mc-pool-latest-path`; fresh save
  `run/world`, port 25631, `offline-mode=true`,
  `pause-when-empty-seconds=0`; FIFO console, `console-1/2.log`,
  `commands.log`, `evidence-listings.txt`):
  - Session 1 (fresh save): `Done (4.080s)`; the startup/shutdown save lists
    contain 68 levels = 64 unique `git4mc:workspace_NN` + legacy
    `git4mc:workspace` + 3 vanilla (eager `ServerLevel` per pool stem, all 64
    created); no ERROR/codec/missing-dimension warnings in console,
    `latest.log`, or `debug.log`; the `git4mc` built-in pack participates in
    pack sorting with no metadata complaints. `git4mc help` and
    `git4mc repositories` behave on the fresh save. Laziness: `setblock` in
    `workspace_00`/`workspace_32`/`workspace_63` → "That position is not
    loaded"; `forceload add 0 0` in `workspace_03` → "Marked chunk [0, 0]";
    `setblock` + `if block … run say` → `POOL_03_DIAMOND_OK`. Clocks:
    `workspace_00` and legacy `workspace` both query
    `Clock minecraft:overworld`. Clean `stop` (136 save lines = 68 × 2).
  - Session 2 (restart, same save): forceload ticket persisted
    (`A force loaded chunk was found in git4mc:workspace_03`), diamond block
    persisted (`SESSION2_POOL_03_DIAMOND_OK`), clocks cycling
    (`workspace_00` at 857, `workspace_63` at 897 — shared overworld clock,
    query-spacing offset only), overwrite + `SESSION2_OVERWRITE_OK` pass,
    clean `stop`, all 64 pool IDs in the save lists again.
  - Save layout: `run/world/dimensions/git4mc/` holds all 65 folders
    (`workspace_00`…`workspace_63` + legacy `workspace`);
    `world/data/minecraft/world_clocks.dat` present. No stray processes after
    shutdown (FIFO holder removed). **Console scope only** — no real client
    exists in this environment.
- **Dependency/next:** tasks 27–29 (selection sync, teleport, routing) can now
  build on the shipped pool; `DimensionMetadata` assignment already produces
  exactly these IDs.
- **Remaining risk:** client-side dimension synchronization, sky rendering,
  and respawn-packet behavior remain unverified (no real client); startup
  creates 64 extra `ServerLevel` objects (cheap per task 17/25; fresh-save
  startup stayed at ~4 s here). Pool full at 64 repositories by design.
