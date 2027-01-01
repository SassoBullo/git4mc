# Architecture

## Runtime

- Minecraft Java Edition **26.3**
- Java **25**
- Fabric Loader **0.20.1** and mod ID `git4mc`
- The Fabric metadata environment is `*`, so the mod also initializes on the integrated server used by singleplayer. All repository and world logic remains server-side; a dedicated server needs no client mod, while singleplayer uses the same jar in the client's `mods` directory.
- No system Git installation is required

## Current modules

1. **Commands and chest GUIs**: `Git4McCommands` and `Git4McGui` expose repository, Git, workspace, release, export, HTTP, and block operations.
2. **Server service**: `Git4McService` connects those interfaces to state in the current server save.
3. **Repository manager**: `RepoManager` and `SnapshotStore` use embedded JGit for commits, history, tags, status, and checkouts.
4. **Workspaces**: `WorkspaceManager` resolves one destination per repository — the assigned pool dimension and its metadata bounds for repositories with a `dimension-metadata.tsv` assignment (task 40), the `WorkspaceLayout` region of the shared `git4mc:workspace` dimension for legacy-only repositories.
5. **Snapshots**: `BuildSnapshot` captures and restores sparse vanilla structure-template NBT.
6. **Delivery**: exports are written as `.nbt` files and can optionally be served by the read-only HTTP listener.

The [subagent guide](agent-guide.md) contains the source-directory map and responsibility boundaries. The [task index](../tasks/README.md) tracks the separately assignable snapshot, transaction, HTTP, test, runtime, and publication work items; all tasks (01–15) are complete, and task 15 performed the final review and publication.

## Save-backed storage

The typical layout below `<world>/data/git4mc/` is:

```text
http.properties                 persisted HTTP configuration
dimension-metadata.tsv          per-repository dimension metadata, display icons, and foundation/base configuration (tasks 18/24/35)
block-ignores.tsv               per-repository block ignore filter for captures (task 30)
entity-presets.tsv              per-repository entity capture preset for captures (task 48)
repositories/
  .git4mc/
    active-repository          selected repository
    workspace-layout.tsv       stable repository-to-region assignments
  <repo>/
    .git/                      JGit metadata and local release tags
    build.snapshot             working-tree vanilla structure NBT
schematics/
  <repo>-<revision>-<hash>.nbt   exported structure templates
```

Optional files and directories are created on first use. Repository data, releases, snapshots, exports, and configuration survive restarts and are not stored in the mod jar or a client folder. `dimension-metadata.tsv` is the task 18 metadata store extended by task 24 and task 35: one tab-separated row per repository (pool index, name, origin, size, display-icon ID, foundation material) in v3 form; legacy v1 rows without the icon or material fields and v2 rows without the material field stay readable (their entries use the default icon/material), and malformed state fails explicitly rather than resetting. The material field carries the normalized foundation block ID (empty = the default `minecraft:bedrock`) or the reserved `git4mc:none` no-platform sentinel; the bounds fields carry the repository's configurable base (task 35 — see [Foundation and base configuration](#foundation-and-base-configuration-task-35)). `block-ignores.tsv` is the task 30 store (v1): a version header followed by one tab-separated row per repository with a non-empty list — the repository name plus the `;`-joined sorted block registry IDs — written atomically-only with in-memory rollback on failure; it is deliberately separate from the metadata store because the ignore list is pure capture policy while the metadata store owns dimension-pool identity, bounds, and icons. `entity-presets.tsv` is the task 48 store (v1): a version header followed by one tab-separated row per repository whose entity capture preset (`none`, `items`, or `all`) is not the default `none` — the repository name plus the preset name, rows sorted — written atomically-only with in-memory rollback on failure; a `none` row never round-trips, installations without the file default to `none`, and it is deliberately separate from the block-ignore store because the entity preset is a single mutually exclusive selection rather than a list.

Each repository occupies a stable, non-overlapping region — by default **64 × 256 × 64**, but since task 35 a pool-assigned repository's base is configurable per repository (footprint X/Z, platform height Y, platform Y level, and foundation material; see [Foundation and base configuration](#foundation-and-base-configuration-task-35)); the legacy shared-workspace path keeps the fixed size. Since task 40 a repository with a `dimension-metadata.tsv` assignment lives in its assigned pool dimension (`git4mc:workspace_00`…`workspace_63`, bundled by task 26) at exactly the metadata bounds, and every live content operation — capture, restore, reset, block placement, status recapture, checkout, release load, and live workspace export — resolves through that single destination; the legacy shared `git4mc:workspace` dimension serves only repositories without a metadata assignment, and the retired task-29 guard no longer refuses pool repositories. The bundled dimension data requires `min_y=0` and `height=256`. The pool dimension JSONs additionally disable biome features (`features: false`): the 26.3 `the_void` biome carries the hardcoded `minecraft:void_start_platform` feature, which would otherwise drop a 16×16 stone slab platform into the origin chunk of every generated pool dimension and contaminate builds, snapshots, and exports; the legacy `workspace.json` deliberately keeps its historical settings. Since task 51 every dimension — legacy and pool — generates the bundled `git4mc:workspace` biome instead of `minecraft:the_void`: it mirrors the_void field-for-field (same sky and water colors, empty carvers, empty natural-mob-spawn overlay, and the same feature list including `void_start_platform`, which is why the pool `features: false` divergence still applies) with `has_precipitation: true`, so MC 26.3's client rain renderer — which skips columns whose biome precipitation is NONE — draws the vanilla global weather inside repository dimensions. Biomes bake at generation time: regions generated before task 51 keep the_void and stay dry.

## Foundation and base configuration (task 35)

Every repository configures its **foundation/base** — the platform layer laid at the region bottom: its **material** (block id; default `minecraft:bedrock`), its **platform Y level** (the bounds origin Y where the foundation sits; default 0), and its **base size** (the bounds size: footprint X/Z default 64×64 plus platform height Y default 256). The configuration is operator-gated (level 2), persists in the metadata store's v3 material and bounds fields, and is exposed through the `/git4mc foundation` command family and the workspace menu's **Base configuration** entry. The material is registry-validated at the command/GUI boundary — only a normalized block id, or the reserved sentinel, is persisted — and an identifier that no longer resolves at operation time falls back to bedrock with a server-side warning instead of wedging initialization, reset, or teleport. The legacy shared-workspace path always lays bedrock; only pool-assigned repositories carry a material.

The reserved `git4mc:none` sentinel (`DimensionMetadata.NO_PLATFORM_MATERIAL`; user-facing token `none`) means **no platform**: no foundation layer is laid at all, the region bottom stays the dimension's natural state (the flat pool generators leave it as air), first use still requires an empty region, and safe-spawn falls back to the region centre (`Region.spawn()`) when no standable position exists. Switching to or from the sentinel never erases an existing floor and never rewrites history by itself: a material change never rewrites an existing foundation — the idempotent completeness scan recognises both the configured material and the legacy bedrock — and only an explicit reset (which re-lays the CURRENT material), a re-initialization, or the next workspace operation applies the change; a bounds change never moves, resizes, or erases an existing foundation or build.

The platform is **saved content**: captures, commits, releases, and schematic exports record the platform layer and restores lay it back — ROADMAP item 7 ("exclude the foundation from saved content") was rejected/withdrawn by user decision on 2027-01-01, and no exclusion logic exists anywhere (`PoolWorkspaceFlowTest.theFoundationIsSavedContentInCapturesAndExports` is the formal proof). Snapshot restore places a snapshot at its **recorded** size — validated against the level (coordinate overflow, the dimension Y range, and the world border) — so older commits/releases/exports of any recorded size stay loadable; capture keeps using the current bounds. Configured bounds are ceiling-checked at the store: the origin Y stays within the workspace dimension's Y range (floor 0, height 256 — the dimension type is deliberately not migrated, no Y < 0), every size component is positive, the footprint stays within 256 blocks per horizontal axis (`BuildSnapshot.MAX_FOOTPRINT`), and the block volume within 256 × 256 × 256 (`BuildSnapshot.MAX_BLOCK_VOLUME`); loaded rows are deliberately not re-validated, and the workspace manager re-validates every resolved region at operation time.

Repository creation asks for the configuration: the player `/git4mc init` flow and the GUI **Initialize repository** flow run a chain of anvil prompts — name → foundation material (`none` for no platform) → base size — and the shared `createRepositoryWithFoundation` step creates the repository, persists the configuration through the metadata store (which assigns the pool entry on the first write), and only then initializes the workspace, so the first foundation lay already uses it. Empty answers keep the defaults; closing the anvil at any prompt cancels the whole creation with nothing persisted; an already-assigned repository re-inits plainly (no prompts), and console/non-player sources keep their default behavior.

## Snapshots and security

Repository snapshots use sparse vanilla structure data rather than full chunk copies: only exact vanilla-air records are omitted, so cave air, void air, and modded air-like states are retained. The task 30 per-repository block ignore filter extends the same vanilla `fillFromWorld` exclusion mechanism: configured block registry IDs are omitted from **new captures** (block entities with them), so commits, releases, and live-workspace exports leave them out while the live world keeps them and older snapshots that still contain an ignored block restore normally. An ignore entry that no longer resolves to a block is skipped with a server-side warning at capture time instead of failing it. The task 48 per-repository entity capture preset (`none`/`items`/`all`) applies the same capture-only policy to entity records: matching entity records — dropped item entities under `items`, every non-player entity under `all` — are omitted from new captures after the entity safety filter has validated the full vanilla capture, so retained rider trees stay complete; players are never captured under any preset, live entities are never touched, and old snapshots containing entities restore normally. Schematic exports use a separate dense format path with their own size quotas (see [Releases and schematics](releases-schematics.md)). Restore validates the incoming snapshot at its recorded size (task 35: every recorded size within the ceilings stays loadable — see [Foundation and base configuration](#foundation-and-base-configuration-task-35)) and preflights entity UUIDs and cross-boundary rider trees before any destructive write; players are excluded from snapshots and destructive operations relocate them before clearing. The clear and placement writes can still spawn entities as synchronous vanilla side effects — a replaced redstone wire drops its item through neighbor updates, a removed support spawns a falling block — so the clear, the post-restore placement, and the rollback each sweep the side-effect debris they did not deliberately place once the destination state is in place (task 33, GitHub issue #5): a completed restore leaves the region holding exactly the snapshot's blocks and entities. Commands and sensitive GUI actions require operator level 2. HTTP is disabled by default; the listener is loopback-only (`127.0.0.1`) and enforced in configuration and at bind time.

## Per-repository dimensions (design study — task 17, historical)

Design-only record for roadmap item 10, written before any pool runtime existed. The study changed no runtime code; the shared `git4mc:workspace` dimension was the only production behavior at the time. The recommendation below is now implemented: tasks 18/24/25–29 shipped the metadata pool, assignment, and routing, and task 40 wired the live content operations into the assigned pool dimensions.
Evidence below was gathered by inspecting the deobfuscated Minecraft 26.3 jar
(`minecraft-common-deobf-26.3.jar` in the Loom cache), the Fabric API
`0.170.0+26.3` modules, and the existing `run/` save and logs.

### Recommendation: pre-registered dimension pool

Ship a fixed pool of datapack dimensions (for example `git4mc:workspace_00` …
`git4mc:workspace_NN`) in the mod's bundled data, reusing the mechanism that
already loads `data/git4mc/dimension/workspace.json`: `fabric-resource-loader-v1`
registers every mod's `data/` folder as an auto-enabled server datapack
(`ModResourcePackCreator`/`BuiltinModPackSource`; `run/logs/debug.log` shows
`auto-enabled git4mc` in the pack sort). Map repositories to pool dimensions in
mod state below `data/git4mc/`, following the existing `WorkspaceLayout`
assignment patterns.

Why this fits the 26.3 lifecycle (all references verified in the 26.3 jar):

- `Registries.LEVEL_STEM` (datapack folder `dimension`) and
  `Registries.DIMENSION_TYPE` (folder `dimension_type`) are world-start
  registries: `RegistryDataLoader.WORLD_REGISTRIES`/`DIMENSION_REGISTRIES`,
  loaded once by `WorldLoader.load`. `/reload` (`ReloadCommand` →
  `MinecraftServer.reloadResources`) only re-reads `RELOADABLE_REGISTRIES`
  (recipes, loot tables, advancements, …), never dimension definitions.
- `MinecraftServer.createLevels()` iterates the whole stem registry at world
  start and constructs a `ServerLevel` per stem, storing it in the private
  `levels` map. Every pool dimension therefore exists as a `ServerLevel` from
  startup; chunks still load on demand (no tickets ⇒ unloaded), so unused pool
  entries are cheap objects. `saveAllChunks` iterates `getAllLevels()`, so
  persistence and restart are vanilla behavior. The runtime log line
  `Saving chunks for level 'ServerLevel[world]'/git4mc:workspace` confirms the
  loop covers datapack dimensions.
- Save paths are automatic: `LevelStorageSource$LevelStorageAccess.getDimensionPath`
  → `DimensionType.getStorageFolder` → `<world>/dimensions/<namespace>/<path>`
  (already observed at `run/world/dimensions/git4mc/workspace/`). Per-dimension
  `SavedData` (`ServerLevel.getDataStorage()`) covers `WorldBorder`
  (`WorldBorder.TYPE`) and any mod saved data, giving per-repo world borders.
- Client synchronization needs no client mod: dimension types, `world_clock`,
  and `timeline` registries are synced at configuration
  (`SynchronizeRegistriesTask` → `ClientboundRegistryDataPacket`;
  `RegistrySynchronization.NETWORKABLE_REGISTRIES`), and dimension changes
  travel in `ClientboundRespawnPacket` via `ServerPlayer.createCommonSpawnInfo`
  (`CommonPlayerSpawnInfo` carries the dimension-type holder, dimension key,
  seed, sea level, …). The `LEVEL_STEM` registry itself is not networked — the
  client never needs the server generator.
- Teleportation reuses the existing `ServerPlayer.teleportTo(ServerLevel, …)`
  pattern from `WorkspaceManager`; per-player selection (task 19) resolves a
  repo from `player.level().dimension()`. Since task 27, `PlayerSelectionSync`
  keeps that resolution live: Fabric `ServerPlayConnectionEvents.JOIN/DISCONNECT`,
  `ServerEntityLevelChangeEvents.AFTER_PLAYER_CHANGE_LEVEL` (fired at the tail
  of `ServerPlayer.triggerDimensionChangeTriggers`, which every 26.3
  dimension-change path funnels through), and `ServerPlayerEvents.AFTER_RESPAWN`
  select or clear the player's runtime selection, and `SERVER_STOPPED` resets
  the store. Tasks 28/29 read it via `PlayerSelectionSync.selection()`.
- Fabric's `ServerLevelEvents.LOAD`/`UNLOAD` (`fabric-lifecycle-events-v1`)
  fire around `MinecraftServer.levels` map puts (the module mixin wraps
  `Map.put` on the `levels` field), so pool levels can be observed without
  private access.

Trade-offs: the pool caps the repository count (choose a size and an explicit
overflow error); all pool `ServerLevel`s are created even when unused; and
vanilla gives non-overworld levels `DerivedLevelData` (game time shared with
the overworld) with `tickTime=false`, so per-repo time is not free — see below.

### Why not dynamically created dimensions

- New dimension JSON cannot take effect without a restart: stems and dimension
  types are world-start registries and are not reloadable.
- Building a `ServerLevel` directly is possible in principle (its constructor
  is public: `ServerLevel(MinecraftServer, Executor, LevelStorageAccess,
  ServerLevelData, ResourceKey<Level>, LevelStem, boolean, long,
  List<CustomSpawner>, boolean tickTime)`, and `LevelStem` is a public record),
  but inserting it requires the private `MinecraftServer.levels` map (mod-owned
  mixin/reflection), and any new dimension *type* still could not be
  registered mid-game, so dynamic creation would depend on pre-registered
  types anyway.
- The one genuine advantage — a per-repo custom `ServerLevelData` (independent
  game time, game type, spawn) — is unavailable for pool levels because
  `ServerLevel.serverLevelData` is `private final` and vanilla passes
  `DerivedLevelData`. If per-repo gamerules/spawn become a hard requirement,
  revisit dynamic creation; otherwise accept overworld-shared level data.
- `fabric-dimensions-v1` is not a runtime registration API: it modifies
  dimension *generation* attributes (`DimensionEvents.MODIFY_ATTRIBUTES`,
  `DimensionType` codec extensions, worldgen mixins).

### Time in 26.3 (replaces plain dayTime)

26.3 adds a clock system on top of `ServerLevelData.gameTime`:
`Registries.WORLD_CLOCK` (folder `world_clock`, datapack, world-start and
network-synced), `ServerClockManager` (a `SavedData` keyed by
`Holder<WorldClock>`; per-clock `ClockState` = totalTicks/rate/paused; runtime
API `setTotalTicks`/`addTicks`/`setPaused`/`setRate`/`moveToTimeMarker`;
instances exist only for registry entries present at `init`),
`DimensionType.defaultClock` + `hasFixedTime`, `Level.getDefaultClockTime()`
(no clock ⇒ 0), and `ClientboundSetTimePacket` sync (gameTime plus all clock
states). Design mapping: cycling repos use a cycling `default_clock`
(for example `minecraft:overworld`, shared with the overworld clock); frozen
repos use a `has_fixed_time` type without a clock. Caveat: clock state is
shared by every dimension referencing the same clock holder, so truly
independent per-repo clocks need one pre-registered clock entry per repo — a
pool-sizing decision for task 18. Exact frozen-time client rendering must be
confirmed in the prototype.

### Migration constraints for existing shared-workspace saves (task 10d)

- Existing regions sit at chunk-aligned origins `(slot % 256 × 128, 0,
  slot / 256 × 128)` (`WorkspaceLayout.regionForSlot`), 64 × 256 × 64, with the
  bedrock foundation at Y=0.
- Two candidate strategies: (a) exact Anvil relocation — extract the region's
  chunks from `dimensions/git4mc/workspace/` (`region/`, `entities/`,
  `points_of_interest/`) into the new dimension folder; chunk NBT is
  chunk-local so origins being chunk-aligned avoids coordinate rewriting, but
  region files span 32×32 chunks, so per-chunk extraction is required; or
  (b) reuse the tested snapshot machinery — capture each old region (or read
  its `build.snapshot`) and `BuildSnapshot.restore` into the new dimension
  under the existing relocate-players-first pattern. Option (b) preserves
  blocks and non-player entities and reuses validated code; option (a) is
  byte-exact but new IO code.
- The shared dimension and `workspace-layout.tsv`/`active-repository` state
  must stay intact and readable until a migration is verified; new
  repo→dimension assignments should be recorded separately. Old snapshots keep
  their per-snapshot size tags and remain loadable.

### Decisions needed before task 18 and the prototype plan

Blockers/decisions: pool size, naming, and overflow policy; the time model
(shared vs per-repo clocks; frozen rendering); whether `WorkspaceLayout`
slots survive as the migration mapping or are replaced by direct
repo→dimension metadata; acceptance of overworld-shared level data
(gamerules/spawn) for pool dimensions; whether to refresh
`dimension_type/workspace.json` to 26.3 fields (`default_clock`, `timelines`,
`has_fixed_time`, `skybox`, `cardinal_light`, `attributes` — the current
pre-26.3 file still parses with defaults, proven by the runtime logs).

Minimal prototype (fresh isolated save under `/tmp/opencode/`, never
`run/world`): add two pool dimension JSONs; assert `server.getLevel` resolves
them after startup; observe `ServerLevelEvents.LOAD`; place blocks, restart,
and confirm on-demand chunk reload; teleport a player and confirm client
respawn; compare `getDefaultClockTime()` and client sky for a
`default_clock: minecraft:overworld` type vs a `has_fixed_time` type. Pure
logic (assignment state files, ID mapping) is unit-testable with the existing
`WorkspaceLayoutTest` patterns; no world dependency.

### Task 25 prototype: runtime results (2026-12-29, verified)

Prototype ran on an isolated Fabric server copy (project copied to
`/tmp/opencode/git4mc-proto.bBz9wD/server`, fresh save `run/world`, never
`run/world` of the repo) with a temporary datapack
`run/world/datapacks/proto`: four pool-like dimensions (`git4mc:proto_a` …
`proto_d`, flat void generators) over four dimension types (`proto_noclock`,
`proto_cycling` with `default_clock: minecraft:overworld`, `proto_frozen`
with `has_fixed_time: true`, `proto_independent` with
`default_clock: git4mc:proto_clock`) plus one custom clock entry
`git4mc:proto_clock` (`{}`, same shape as vanilla `world_clock/overworld.json`).
No production resources, routing, command, GUI, or `WorkspaceManager` code
was touched; all probes lived in the isolated save. Evidence:
`/tmp/opencode/git4mc-proto.bBz9wD/` (`console-1..4.log`, `commands.log`,
`api-audit/` javap dumps, `server/run/world`).

Confirmed 26.3 behaviors (server-console observations plus javap audit of
`minecraft-common-deobf-26.3.jar`):

- **Eager levels, lazy chunks.** `MinecraftServer.createLevels()` builds a
  `ServerLevel` for every `LEVEL_STEM` entry at startup (all four proto
  dimensions plus the mod's `git4mc:workspace` appear in the startup/shutdown
  save list); chunks stay unloaded until tickets exist. `execute in <dim>`
  alone does not load chunks (`setblock` → "That position is not loaded");
  `execute in <dim> run forceload add 0 0` works in datapack dimensions and
  makes block edits succeed. Pool levels are cheap until used, matching the
  task 17 study.
- **Clock matrix** (`time query gametime`, `execute in <dim> run time query
  time`, `time of <clock> query time`):
  - `default_clock: minecraft:overworld` → dimension shares the global
    overworld clock; queries report `Clock minecraft:overworld is at N`.
  - Custom clock (`git4mc:proto_clock`) → independent clock instance; ticks
    at rate 1.0 in lockstep with the overworld clock (constant 201-tick
    offset across two sessions), selectable as another dimension's
    `default_clock`.
  - No `default_clock` → `There is no default clock in dimension <key>` on
    clock queries. This also applies to the shipped `git4mc:workspace`
    dimension type (no `default_clock` field) — pool types must set one
    explicitly if day/night should work.
  - `has_fixed_time: true` without a clock → same "no default clock" error;
    the flag does not create a clock. Client-side frozen-sky rendering
    remains unverified (no client available).
  - `time query gametime` is global: every dimension reports the same
    server-wide game time (differences in logs are only query spacing).
- **Idle pause freezes all time.** `tickServer` skips world ticking once
  `emptyTicks >= pause-when-empty-seconds * 20` with no players (only
  `tickConnection()` runs; `autoSave()` fires at the pause point). Default
  60 s explains any "frozen clocks" in headless runs;
  `pause-when-empty-seconds=0` in `server.properties` disables the pause
  branch entirely (`threshold <= 0` short-circuit) and keeps clocks cycling
  with no players. Relevant for console-driven verification harnesses.
- **Persistence across clean restart** (stop → start, same save): clock
  state (`world/data/minecraft/world_clocks.dat`, `ServerClockManager`
  `SavedData`), forceload tickets, and placed blocks all survived
  (`PROTO_A_GOLD_OK`/`SESSION4_GOLD_OK` at `git4mc:proto_a 0 64 0`,
  `PROTO_B_DIAMOND_OK`/`SESSION4_DIAMOND_OK` at `git4mc:proto_b 8 64 8`);
  per-dimension storage is `world/dimensions/<namespace>/<path>/region/`.
- **Pack metadata format changed.** 26.3 `DATA_PACK_FORMAT_MAJOR=121`,
  `MINOR=0`; `PackFormat` is now a `(major, minor)` record. A datapack
  declaring `pack_format: 121` alone fails with
  "Pack declares support for version newer than 81, but is missing mandatory
  fields min_format and max_format" and loads via fallback. Vanilla-shaped
  metadata — `"min_format": 121, "max_format": 121"` (plain ints, no
  `pack_format`) — loads without warnings. Task 26 pool resources must use
  this shape if they ship a `pack.mcmeta` of their own.
- **Dimension-type codec keys.** Verified present in 26.3: `has_skylight`,
  `has_ceiling`, `has_ender_dragon_fight`, `coordinate_scale`, `min_y`,
  `height`, `logical_height`, `infiniburn`, `ambient_light`,
  `monster_settings`, `skybox`, `cardinal_light*`, `attributes`,
  `timelines`, `default_clock`, `has_fixed_time`. The flat
  `monster_spawn_light_level`/`monster_spawn_block_light_limit` keys used by
  the shipped `dimension_type/workspace.json` are valid 26.3 top-level keys —
  task 26 re-audited the codec and corrected the earlier "silently ignored"
  claim (see the task 26 note below); there is no nested `monster_settings`
  JSON key. `timelines` binds `Timeline` objects (clock-driven environment
  attribute tracks) to a clock; optional for pool types.
- **Clock control API for later tasks.** `ServerClockManager` exposes
  `setTotalTicks`, `addTicks`, `setPaused`, `setRate`,
  `moveToTimeMarker(clock, marker)`, `getInstance`, and
  `createFullSyncPacket()` (included in `ClientboundSetTimePacket` sync);
  `ClockTimeMarker`/`ClockTimeMarkers` registries exist per clock.
- **Teleport path for task 28 (static audit).**
  `ServerPlayer.teleportTo(ServerLevel, …)` delegates to
  `Player.teleportTo`/`teleport(TeleportTransition)`;
  `ServerPlayer.teleport(TeleportTransition)` performs the dimension change
  and `PlayerList.sendLevelInfo` sends the level/time sync (including
  `ServerClockManager.createFullSyncPacket`). `DimensionType` now carries
  `getTeleportationScale(from, to)` for coordinate scaling. Server-side path
  is sound; client respawn/sky rendering still requires a real client.

Decisions carried into task 26+: (1) every pool dimension type needs an
explicit `default_clock` (shared `minecraft:overworld` is the cheap default;
per-repo independence requires one `world_clock` entry per repo — pool sizing
impact); (2) refresh shipped dimension-type JSONs to 26.3 keys
(`monster_settings`, optional `timelines`); (3) datapack metadata for any
shipped pack must use `min_format`/`max_format`; (4) headless verification
harnesses should set `pause-when-empty-seconds=0` or query within the first
60 s; (5) client-side sky/rendering and respawn-packet verification remains
explicitly pending — no real Minecraft client exists in this environment.

### Task 26: pool resources shipped (2026-12-29, verified)

- Shipped `data/git4mc/dimension/workspace_00.json` … `workspace_63.json`
  (64 files, byte-identical to the legacy `workspace.json`: shared
  `git4mc:workspace` type + the prototype-approved flat void generator), so
  every `DimensionMetadata.dimensionId(i)` resolves to exactly one bundled
  file. `DimensionPoolResourcesTest` (5 tests; suite totals 174 → 179) pins
  the file set, zero-padded names, type references, generator equality, and
  the type-file clock/bounds.
- Refreshed `dimension_type/workspace.json`: added
  `"default_clock": "minecraft:overworld"` (the shared-clock decision; per-repo
  clocks stay a later environment task), kept `min_y: 0` / `height: 256` and
  all other existing keys, and left the optional 26.3 keys (`skybox`,
  `cardinal_light`, `attributes`, `timelines`, `has_fixed_time`) at defaults —
  no per-repo environment customization. Side effect, expected and verified:
  the legacy `git4mc:workspace` dimension shares the type and now reports the
  overworld clock instead of "no default clock".
- **Codec correction:** decision (2) above is wrong about `monster_settings`
  being a JSON key. `DimensionType`'s codec embeds
  `DimensionType$MonsterSettings.CODEC` via `forGetter` without a `fieldOf`
  wrapper, flattening its inner keys, so the flat
  `monster_spawn_light_level`/`monster_spawn_block_light_limit` keys are valid
  26.3 top-level keys (all four vanilla 26.3 `dimension_type` JSONs use them;
  `the_end` uses plain int `15`). The task 25 "silently ignored" claim was
  incorrect; the keys were kept.
- Runtime verification on a fresh isolated save
  (`/tmp/opencode/git4mc-pool.uJXEpB/`, two console-driven sessions): all 64
  pool levels created eagerly (68-level startup/shutdown save lists), chunks
  lazy ("That position is not loaded" without tickets), `forceload add` +
  block edits + clock cycling persisted across a clean restart, legacy
  dimension and `git4mc help`/`repositories` healthy, zero codec/resource
  warnings; the mod's built-in pack loads through the existing Fabric
  mechanism (no `pack.mcmeta` change needed — decision (3) applies only to
  standalone datapacks). Console scope only; client-side sync remains
  unverified. Routing, selection, commands, GUI, and `WorkspaceManager` are
  untouched — the pool stays dormant until tasks 27+.

### Task 27: selection follows the dimension lifecycle

`PlayerSelectionSync` (root package, `Git4McTextInput` pattern) wires the
runtime `PlayerRepositorySelection` store to the dimension lifecycle with
existing Fabric 0.170.0+26.3 events only (no mixins, no tick diff): join and
disconnect via `ServerPlayConnectionEvents`, dimension change/teleport via
`ServerEntityLevelChangeEvents.AFTER_PLAYER_CHANGE_LEVEL`, respawn via
`ServerPlayerEvents.AFTER_RESPAWN` (26.3 `PlayerList.respawn` builds a new
`ServerPlayer` instead of teleporting), and `SERVER_STOPPED` clears the
store. Resolution is pure: a dimension selects a repository only on an exact,
unambiguous `DimensionMetadata.Entry.dimensionId()` match; the overworld,
legacy `git4mc:workspace`, unassigned pool, and unknown dimensions clear the
selection, and metadata/service failures fail safe to cleared. The store is
runtime-only (never persisted), reachable for tasks 28/29 through
`PlayerSelectionSync.selection()`, and command/GUI routing is unchanged.
Verified by 9 focused tests (22 suites / 188 tests total) and a clean
isolated-server startup/shutdown; client-scope behavior remains unverified
(no real client in this environment).

### Task 28: per-player select+teleport service API

`WorkspaceManager` gained the per-player pool API that task 29 wires to
commands/GUIs: `selectAndTeleport(ServerPlayer, String)` selects a repository
for exactly that player and teleports only that player into the repository's
pool dimension, and `teleportToDefaultDestination(ServerPlayer)` is the
defined no-selection destination (border-adjusted overworld respawn, selection
cleared). Both are exposed as `Git4McService` pass-throughs; the service
constructs the manager with the save-backed `DimensionMetadata` store, while
the legacy constructors remain and the per-player API fails explicitly
without a store. The pure decision (repository → pool dimension ID + bounds +
preferred spawn + initialize-needed) is the world-free record
`workspace/PoolDestination`; the pool index occupies the legacy `Region` slot
field so the existing region helpers apply unchanged, and the pool path never
reads the legacy slot layout file.

Initialization keeps the legacy safe semantics: bedrock foundation at the
bounds origin level, never clearing blocks or entities, refusing to lay a
foundation over somebody else's build, and idempotent re-select (task 35
later made the pool-path foundation configurable — the material defaults to
bedrock and the `git4mc:none` sentinel lays nothing; see [Foundation and base
configuration](#foundation-and-base-configuration-task-35)). Region
chunks are force-loaded (`BuildSnapshot.loadRegionChunks`) before any block
check. Pool levels resolve via `server.getLevel(ResourceKey.create(DIMENSION,
dimensionId))` — the same lookup as the legacy dimension; they exist eagerly
since task 26.

Consistency rule with task 27's sync: the runtime selection is written only
after a successful teleport, so no failure (missing level, failed assignment,
unsafe destination, refused initialization, teleport rejection) can leave the
store claiming the player is in a repository they are not standing in. On a
first-use failure with no foundation landed, the refused assignment is rolled
back; once the foundation landed it is never released.

Verified by 21 focused tests (`PoolDestinationTest` 5, `PlayerSelectTeleportTest`
16; suite totals 188 → 209, 24 suites, 0 failures). Test-mock gotcha: the
first-use emptiness scan performs ~2M block reads, which OOMs plain Mockito
mocks (one retained stack trace per invocation); pool-level mocks must be
`withSettings().stubOnly()` with write counters instead of `verify`. Live
player teleport remains unverified (no real client in this environment).
