# 25 — Pool lifecycle and clock prototype

**Status:** Done (2026-12-29) — prototype verified on an isolated server; design note appended to `wiki/architecture.md`; no production code/resources changed.

## Goal

Validate the pre-registered dimension-pool lifecycle and Minecraft 26.3 clock behavior before shipping the production pool resources or changing player routing.

## Primary files

- `src/main/resources/data/git4mc/dimension/`
- `src/main/resources/data/git4mc/dimension_type/`
- `src/main/java/com/sassobullo/git4mc/Git4Mc.java`
- `wiki/architecture.md`
- A temporary prototype/save under `/tmp/opencode/`, never `/workspace/git4mc/run/world`

## Work

- Build a temporary prototype with at least two pool-like dimensions outside the final 64-resource set; use a fresh isolated save for all runtime checks.
- Verify server startup creates the levels, chunks load on demand, save/restart persists data, and the server-side teleport/respawn path works.
- Compare a dimension with no default clock against one with a cycling clock. Inspect the 26.3 clock API and document frozen/cycling behavior and shared clock state.
- Record whether independent per-repository time requires separate pre-registered `world_clock` entries. Do not implement environment customization yet.
- Do not ship the production pool resources, migrate saves, or change selection, teleport, command, or GUI routing in this task.

## Acceptance criteria

- The prototype records exact APIs, commands, logs, and results for level creation, persistence, restart, teleport/respawn, and clock behavior.
- The design note identifies any remaining blockers and the decisions required before task 26 and later environment work.
- No production pool resources or player-routing behavior are changed.
- Any code/resource probe is documented with its verification result; real-client sky/rendering verification remains explicitly pending if no client is available.

## Handoff notes

- **Status:** Done (2026-12-29). Prototype verified; design note appended to
  `wiki/architecture.md` ("Task 25 prototype: runtime results"). No source,
  resource, or test changes; `./gradlew cleanTest test` green (20 suites,
  174 tests, 0 failures/errors/skipped — unchanged baseline).
- **Dependency:** Tasks 17–18 established the pool design and metadata ID format.
- **Verification evidence:** isolated Fabric server + datapack prototype under
  `/tmp/opencode/git4mc-proto.bBz9wD/` (fresh save `server/run/world`, never
  `run/world`): `console-1..4.log` (four sessions: no-datapack baseline,
  datapack load, clock matrix with idle-pause disabled, restart persistence),
  `commands.log` (exact console syntax), `api-audit/` (javap dumps of 26.3
  `MinecraftServer.createLevels`, `tickServer` pause branch, `PackFormat`,
  `DimensionType`, `ServerClockManager`, `WorldClock`/`ClockState`,
  `Timeline`, teleport classes), `packs/` + `server/run/world/datapacks/proto`
  (prototype resources, isolated-save only).
- **Key results:** eager `ServerLevel` per registered stem, lazy chunks
  (`execute in` does not load; `forceload add` works per dimension); clock
  matrix — shared `minecraft:overworld` clock, independent custom clock at
  rate 1.0 in lockstep, "no default clock" for absent/`has_fixed_time` types
  (also true of shipped `git4mc:workspace` type), global gametime; idle pause
  (`pause-when-empty-seconds`, default 60) freezes all clocks, `0` disables;
  clock state (`world/data/minecraft/world_clocks.dat`), forceload tickets,
  and blocks persist across clean restart; 26.3 pack metadata needs
  `min_format`/`max_format` (vanilla shape: plain int 121, no `pack_format`);
  legacy `monster_spawn_light_level` dimension-type keys are ignored by the
  26.3 codec.
- **Decisions for task 26+:** pool dimension types must set an explicit
  `default_clock` (shared overworld clock is the cheap default; per-repo
  independence costs one `world_clock` entry per repo); refresh shipped
  dimension-type JSONs to 26.3 keys; any shipped datapack metadata must use
  the new format; headless harnesses should disable idle pause.
- **Remaining risk / pending:** client-side verification (frozen-time sky
  rendering, respawn/`ClientboundSetTimePacket` behavior, dimension-change
  visuals) is explicitly unverified — no real Minecraft client exists in this
  environment; server-side teleport path was audited statically only
  (`ServerPlayer.teleportTo`/`teleport(TeleportTransition)`,
  `PlayerList.sendLevelInfo`). Pool levels share overworld-derived level data
  (`DerivedLevelData`, gamerules/spawn) as predicted by task 17.
