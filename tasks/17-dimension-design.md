# 17 — Persistent repository dimension design

**Status:** Complete (2026-12-29) — design study recorded; see handoff notes.

## Goal

Determine a safe way to provide persistent per-repository dimensions in Minecraft 26.3 before changing the workspace implementation. This is the first task for roadmap item 10.

## Primary files

- `ROADMAP.md` (item 10 and build order)
- `src/main/resources/data/git4mc/dimension/`
- `src/main/resources/data/git4mc/dimension_type/`
- `src/main/java/com/sassobullo/git4mc/workspace/WorkspaceManager.java`
- `src/main/java/com/sassobullo/git4mc/workspace/WorkspaceLayout.java`
- `src/main/java/com/sassobullo/git4mc/Git4Mc.java`
- `wiki/architecture.md`

## Work

- Inspect the mapped Minecraft/Fabric APIs for dimension registration, `ServerLevel` creation/loading, save paths, datapack reloads, and client dimension synchronization.
- Compare a pre-registered dimension pool with dynamically created persistent dimensions; recommend one approach with concrete API references.
- Document restart, load-on-demand, teleportation, and migration constraints for the existing shared `git4mc:workspace` dimension.
- Identify what must be decided before tasks 18 and 10c; do not implement world migration or remove the shared dimension in this task.

## Acceptance criteria

- A short design note records the recommended approach, exact registry/API references, and the reasons for choosing it.
- Persistence, loading, restart, teleportation, and existing-save migration behavior are explicitly covered.
- Blockers and a minimal prototype/test plan are recorded.
- No production world behavior is changed without a separate approved implementation task; any code probe is documented with its results.

## Handoff notes

- **Status:** Design complete (2026-12-29). Investigation only; no production
  code, resources, or world behavior were changed, and no code probe was added.
  The design note is recorded in `wiki/architecture.md` under
  "Per-repository dimensions (design study — task 17, not implemented)".
- **Recommendation:** pre-registered dimension pool (bundled datapack
  dimensions, e.g. `git4mc:workspace_00..NN`, repository→dimension assignment
  in mod state below `data/git4mc/`). Dynamic runtime creation was rejected:
  `Registries.LEVEL_STEM`/`DIMENSION_TYPE` are world-start registries
  (`RegistryDataLoader.WORLD_REGISTRIES`/`DIMENSION_REGISTRIES`, loaded by
  `WorldLoader.load`) that `/reload` (`MinecraftServer.reloadResources`) never
  re-reads, and injecting a hand-built `ServerLevel` requires the private
  `MinecraftServer.levels` map. The pool reuses the vanilla lifecycle:
  `MinecraftServer.createLevels()` creates a `ServerLevel` per stem at startup,
  chunks load on demand, `saveAllChunks` covers every level, and save paths
  follow `DimensionType.getStorageFolder` → `<world>/dimensions/<ns>/<path>`.
- **Investigated (evidence):**
  - Deobfuscated MC 26.3 jar
    (`…/caches/fabric-loom/minecraftMaven/net/minecraft/minecraft-common-deobf/26.3/minecraft-common-deobf-26.3.jar`)
    via `javap`/`jar tf`: `MinecraftServer.createLevels` bytecode (per-stem
    `DerivedLevelData`, public `ServerLevel` constructor with `tickTime`
    flag, private `levels` map), `RegistryDataLoader` static lists
    (RELOADABLE excludes dimension registries; SYNCHRONIZED includes
    `DIMENSION_TYPE`/`WORLD_CLOCK`/`TIMELINE` but not `LEVEL_STEM`),
    `LevelStorageAccess.getDimensionPath`, `SavedDataStorage`, `WorldBorder`
    as per-level `SavedData`, `DerivedLevelData.getGameTime` delegating to the
    overworld, and the 26.3 clock system (`ServerClockManager`, `WorldClock`,
    `DimensionType.defaultClock`/`hasFixedTime`, `ClientboundSetTimePacket`,
    `CommonPlayerSpawnInfo`/`ClientboundRespawnPacket`).
  - Fabric API `0.170.0+26.3` bundle: `fabric-resource-loader-v1`
    (`ModResourcePackCreator`/`BuiltinModPackSource` — how the mod's `data/`
    becomes an auto-enabled datapack), `fabric-lifecycle-events-v1`
    (`ServerLevelEvents.LOAD/UNLOAD` fire via a mixin wrapping `Map.put` on
    `MinecraftServer.levels`), `fabric-dimensions-v1` (worldgen dimension
    attribute modification only — not runtime level registration). No
    first-class Fabric runtime-dimension API exists.
  - Existing save/logs: `run/world/dimensions/git4mc/workspace/{data,region}`,
    `run/logs/debug.log` lines "auto-enabled git4mc" (pack sorting) and
    "Saving chunks for level 'ServerLevel[world]'/git4mc:workspace" (pool
    levels will be created and saved by the vanilla loop).
  - Current code: `WorkspaceLayout` (SHA-256 slot probing, chunk-aligned
    128-stride origins, `workspace-layout.tsv`), `WorkspaceManager`
    (teleport/relocate patterns), bundled `dimension`/`dimension_type` JSON.
- **Covered in the design note:** persistence (vanilla chunk + `SavedData`
  per dimension), load-on-demand (levels exist at startup, chunks lazy),
  restart behavior, teleportation (`teleportTo` + per-player selection via
  `player.level().dimension()`), time model (26.3 clocks; shared clock state
  per holder; frozen/cycling mapping), and migration constraints for existing
  shared-workspace saves (Anvil chunk relocation vs `BuildSnapshot` restore;
  shared dimension kept intact until verified).
- **Acceptance criteria:** all met — recommended approach with exact
  registry/API references and reasons recorded; persistence/loading/restart/
  teleportation/migration explicitly covered; blockers and a minimal
  prototype/test plan recorded; no production behavior changed and no code
  probe run (static inspection plus existing logs/save only).
- **Verification:** no Gradle build/test run (documentation-only change; no
  source or resource edits). Investigation commands were read-only `jar tf`,
  `javap`, `grep`, and log/save inspection as listed above.
- **Dependency:** this design must be approved before task 18 and the later
  dimension lifecycle/migration tasks (10c/10d).
- **Remaining risk:**
  - 26.3 clock semantics for frozen dimensions (no `default_clock` ⇒
    `getDefaultClockTime()` returns 0; exact client sky rendering unverified)
    need the prototype before task 18 finalizes the time model.
  - Pool levels share overworld `DerivedLevelData` (game time, game type,
    spawn) and `tickTime=false`; per-repo gamerules/spawn would require
    dynamic creation (mixin-dependent) — accepted limitation unless task 18
    decides otherwise.
  - Pool size/overflow policy and whether per-repo independent clocks require
    one pre-registered `world_clock` entry per repo are open decisions.
  - Migration strategy (Anvil relocation vs snapshot restore) is deliberately
    undecided here; task 10d owns it.
  - The bundled `dimension_type/workspace.json` uses pre-26.3 field names and
    parses with defaults; task 18 should decide whether to migrate to the 26.3
    field set.