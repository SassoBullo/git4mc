# 51 — Make rain per repository dimension

**Status:** Open — client-test feedback received 2026-12-31.

## Source

> when weather in "rain" it doesn't rain

The user chose per-dimension weather: running `/weather rain` in a repository dimension should make rain there, while other dimensions keep their own weather.

## Goal

Diagnose and implement per-dimension rain behavior for git4mc pool repository dimensions without leaking weather into the overworld or other dimensions.

## Current behavior

- No git4mc weather/rain handling was found in the current Java sources.
- The report does not establish whether the issue is vanilla weather routing, dimension generation/rendering, or a git4mc lifecycle interaction.
- Visual rain requires client evidence; a console-only weather-state assertion is not sufficient.

## Desired behavior

- Determine the Minecraft 26.3 weather API and reproduce the report in a fresh isolated save under `/tmp/opencode/`.
- Make `/weather rain` in an assigned repository pool dimension produce rain in that dimension, with independent weather state in other dimensions.
- Preserve vanilla clear/thunder behavior and avoid changing weather outside git4mc dimensions unintentionally.
- Keep all level/weather access on the server thread and preserve pool dimension lifecycle and repository bounds.
- If vanilla `/weather` cannot provide the requested per-dimension behavior, report the engine constraint and return for an explicit git4mc-specific command/API decision rather than silently implementing global rain.

## Primary files

- `src/main/java/com/sassobullo/git4mc/Git4McCommands.java` if command routing is involved
- `src/main/java/com/sassobullo/git4mc/Git4McService.java` and workspace/dimension lifecycle classes as needed
- Pool dimension resources only if the diagnosis shows a resource cause
- New focused tests, isolated-save smoke evidence, and `wiki/architecture.md`/`wiki/commands.md` as applicable

## Work

1. Reproduce with `/weather rain`, `/weather clear`, and thunder in the overworld and a pool repository dimension; record exact commands, dimension IDs, save location, and observed server/client state.
2. Inspect the mapped 26.3 weather API and determine whether state is global or per `ServerLevel`.
3. Implement the smallest safe fix and add tests for dimension isolation, persistence/restart where supported, and no cross-dimension writes.
4. Run a fresh isolated-save smoke test and obtain real-client visual confirmation when possible.

## Acceptance criteria

- Rain is observed in the repository dimension after the approved weather command, and other dimensions do not inherit it.
- Clear/thunder and existing repository behavior remain correct.
- Fresh isolated-save evidence and tests are recorded; visual rain is not claimed from console output alone.
- Any engine limitation or need for a new command is explicitly handed back to the user instead of being hidden.

## Handoff notes

### Diagnosis summary (2026-12-31)

Static bytecode analysis only (diagnosis-only scope: no source changes, no Gradle builds, no game runs). Evidence from disassembly (`javap -c -p`) of `minecraft-common-deobf-26.3.jar` and `minecraft-clientonly-deobf-26.3.jar` under `/workspace/git4mc-tools/gradle-home/caches/fabric-loom/minecraftMaven/net/minecraft/*/26.3/`; work artifacts in `/tmp/opencode/weather-check/`.

**1. git4mc has no weather code.** Case-insensitive search of `src/main` for `weather`, `WeatherData`, `rain`, `thunder`, `setRain`, `clearWeather` found zero weather-related hits (the only `rain` matches are the substrings in "constraints"/"terrain"). The task file's "Current behavior" note is confirmed.

**2. Vanilla 26.3 weather is server-global. Confirmed engine constraint.**

- **State holder:** `net.minecraft.world.level.saveddata.WeatherData` is a `SavedData` (`CODEC`, `SavedDataType<WeatherData> TYPE`; fields `clearWeatherTime`, `rainTime`, `thunderTime`, `raining`, `thundering`). Exactly one instance exists, held by `net.minecraft.server.MinecraftServer` as `private final WeatherData weatherData`, created in the constructor via `getDataStorage().computeIfAbsent(WeatherData.TYPE)` — the server-wide root `SavedDataStorage` (contrast: `ServerLevel` keeps per-dimension `SavedData` such as `Raids.TYPE` in its own `getDataStorage()`). Accessors: `MinecraftServer.getWeatherData()`, `MinecraftServer.setWeatherParameters(int, int, boolean, boolean)`. Across both jars, only `MinecraftServer`, `ServerLevel`, and `WeatherData` itself reference `saveddata/WeatherData`. The former vanilla home `ServerLevelData` no longer has any weather fields in 26.3.
- **Per-level access is delegation, not ownership:** `ServerLevel.getWeatherData()` compiles to `return this.server.getWeatherData();`. There is no per-level `WeatherData` anywhere in 26.3.
- **/weather command routing:** `net.minecraft.server.commands.WeatherCommand.setClear/setRain/setThunder(CommandSourceStack, int)` all call `source.getServer().setWeatherParameters(...)` — the global instance. The source level is used only by `getDuration(CommandSourceStack, int, IntProvider)` for `source.getLevel().getRandom()` duration sampling. No per-dimension routing exists in the command.
- **Per-level derived render state:** `Level` holds `protected float rainLevel/oRainLevel/thunderLevel/oThunderLevel` with public `setRainLevel(float)`/`setThunderLevel(float)`; `Level.isRaining()` = `canHaveWeather() && getRainLevel(1.0f) > 0.2`; `Level.canHaveWeather()` = `dimensionType().hasSkyLight() && !dimensionType().hasCeiling() && dimension() != END`. `ServerLevel.tick(BooleanSupplier)` calls `private void advanceWeatherCycle()` every tick ("weather" profiler section): it reads **and writes back** the shared global `WeatherData` timers (gated by the per-level `GameRules.ADVANCE_WEATHER`), then interpolates the level-local `rainLevel`/`thunderLevel` toward the global `isRaining()`/`isThundering()` at ±0.01/tick. The `ServerLevel` constructor seeds `rainLevel = 1` via `private void prepareWeather(WeatherData)` when it is already raining globally. Since every sky-light level reads/writes the same instance, all sky-light dimensions necessarily converge to identical weather. Note: `doWeatherCycle false` only stops timer advancement — `rainLevel` still tracks global `isRaining()`, so the gamerule cannot isolate a dimension.
- **Client sync is dimension-filtered at send time:** when a level's local rain/thunder level changes, `advanceWeatherCycle()` sends `ClientboundGameEventPacket(Type.RAIN_LEVEL_CHANGE | THUNDER_LEVEL_CHANGE, level)` via `PlayerList.broadcastAll(Packet, ResourceKey<Level>)`, which only sends to players whose `player.level().dimension()` matches. Caveat: on rain start/stop boolean flips, `START_RAINING`/`STOP_RAINING` plus the accompanying level packets go through the single-arg `broadcastAll(Packet)` — all players in all dimensions (a vanilla quirk that would matter for per-dimension weather).
- **Client rendering is per-current-dimension:** `ClientPacketListener.handleGameEvent(ClientboundGameEventPacket)` maps `RAIN_LEVEL_CHANGE` → `ClientLevel.setRainLevel(param)` and `THUNDER_LEVEL_CHANGE` → `setThunderLevel(param)` on the single active `ClientLevel` (the packet carries no dimension id; filtering happens server-side by recipient choice). 26.3's new GPU rain renderer `WeatherEffectRenderer.extractRenderState(ClientLevel, float, Vec3, WeatherRenderState)` (called from `LevelExtractor`) drives rain columns from `ClientLevel.getRainLevel(...)`; intensity ≤ 0 renders nothing. `handleRespawn` constructs a fresh `ClientLevel` per dimension change, whose `rainLevel` starts at 0, and the server only re-sends levels on change (see risks).
- **Lightning/precipitation gameplay is per-level:** `ServerLevel.tickThunder(LevelChunk)` is gated by the level's own `isRaining()`/`isThundering()`; the new `WeatherAttributes` (`RAIN`/`THUNDER` `EnvironmentAttributeMap`s, `WeatherAccess.from(Level).rainLevel()/thunderLevel()`) also read the level-local fields.

**3. Consequence for git4mc dimensions.** Every workspace dimension uses the `git4mc:workspace` dimension type (`src/main/resources/data/git4mc/dimension_type/workspace.json`: `has_skylight: true`, `has_ceiling: false`, not END), so `canHaveWeather()` is true for the shared `git4mc:workspace` and all 64 pooled `git4mc:workspace_00`…`workspace_63` dimensions (`DimensionMetadata.POOL_SIZE`, `dimensionId(int)`). Today a single global `/weather rain` therefore rains in the overworld **and all 65 sky-light git4mc dimensions simultaneously**. In vanilla this convergence is unobservable (the overworld is the only sky-light vanilla dimension); git4mc's multi-dimension setup is what makes the global state fully visible. Side observation from static reading: every ticking sky-light level mutates the shared timers, so the natural weather cycle would advance roughly once per tick per loaded sky-light dimension (~65× with a full pool) — not runtime-verified.

### Feasibility assessment

- **What vanilla provides:** nothing per-dimension. One `WeatherData` instance on `MinecraftServer`, hard-wired `ServerLevel.getWeatherData()` delegation, global `/weather`. No gamerule, datapack option, or API isolates weather per dimension in 26.3.
- **The "no client mod" hard constraint is satisfiable by every real option:** the client side of the pipeline is already per-dimension — sync packets are recipient-filtered by dimension and render state lives on the current `ClientLevel`. Dedicated-server players would never need a client mod for per-dimension weather.
- **Possible without mixins/client mods:** not cleanly. The only non-mixin surface is the public `Level.setRainLevel/setThunderLevel` on a `ServerLevel`, but `advanceWeatherCycle()` overwrites and re-broadcasts from global state every tick, so an external per-tick override races vanilla's own broadcasts (clients receive global values between overrides; visible flicker). Not recommended.
- **Requires server-side mixins (still no client mod):** redirect `ServerLevel.getWeatherData()` to a per-dimension `WeatherData` (e.g., stored via `WeatherData.TYPE` in each dimension's own `SavedDataStorage`, which gives persistence for free). The existing per-level `advanceWeatherCycle`/`prepareWeather`/`tickThunder`/dimension-filtered broadcast machinery then yields independent weather with vanilla sync and rendering unchanged. Additionally required: (a) a git4mc-specific command/API, because vanilla `/weather` writes the global instance (decide whether vanilla `/weather` keeps affecting only the overworld or is also intercepted); (b) handling of the unfiltered flip-time `START_RAINING`/`STOP_RAINING` + level `broadcastAll(Packet)` leak (players elsewhere would momentarily receive a workspace level value; likely needs a mixin over the `advanceWeatherCycle` broadcast section or an accepted flicker); (c) a decision on the dimension-change re-sync quirk below.
- **Not verified / remaining risk:** all findings are static bytecode analysis; no game was run (per diagnosis-only scope). Specifically unverified: actual in-game rendering in the void/flat workspace dimensions (the original "doesn't rain" report may additionally involve render/generation factors — rain columns are heightmap-driven and the workspace is `the_void`/flat air); the real-world flicker/leak behavior of the flip-time global broadcast; tick-rate interactions with a full 64-dimension pool; and the dimension-change re-sync quirk (fresh `ClientLevel.rainLevel = 0`, server broadcasts only on change → entering or re-entering a dimension with stable rain may not render until the weather changes; this quirk exists in vanilla too but is unobservable there). Mixin targets (`ServerLevel.getWeatherData`, `advanceWeatherCycle`, `WeatherCommand`) are Mojang-internal and may shift between versions.

### Decisions required from the user

- **Option A — accept global weather; drop/defer the task.** Document that `/weather` is server-global in 26.3: rain in a repository dimension means rain in every sky-light dimension. Zero code, zero risk; does not meet the stated per-dimension-independence goal, but does mean rain *is* visible in repository dimensions today.
- **Option B — git4mc-specific weather: server-side mixin + custom command/API.** Per-dimension `WeatherData` via a `ServerLevel.getWeatherData()` redirect, a `/git4mc weather …`-style command scoped to a repository/dimension, overworld keeping vanilla `/weather`. Meets the goal and respects the no-client-mod constraint, but is mixin maintenance work plus a new command surface (wiki/commands.md, tests, isolated-save smoke evidence with real-client visual confirmation per the acceptance criteria).
- **Option C — defer entirely.** Keep the task open pending 0.3.0 scope decisions; revisit if vanilla ever grows per-level weather.

**Recommendation:** first clarify what the user actually needs. If the complaint is only "no rain visible in repository dimensions," Option A likely already resolves it (global rain rains there too) and the task can close as "vanilla behavior, constraint documented." If per-dimension *independence* is a hard requirement, Option B is the only approach that delivers it — scope it as mixin work plus a new command, starting with a minimal spike (mixin + one command + isolated-save smoke test with visual confirmation) before committing. Do not silently implement anything global-as-per-dimension; per the task file, the engine constraint is reported here for an explicit decision.

### User decision (2026-12-31) and implementation-scope investigation

**Decision:** the user chose **option A — "global weather + visibility fix"**: vanilla global weather STAYS (no per-dimension independence, **no mixins, no new commands, no client mod**). The remaining job is to investigate and fix why rain does not appear in a repository dimension after the user sets weather to rain (e.g. `/weather rain` in the overworld, then teleport into a repository dimension).

**Outcome: the re-sync hypothesis was REFUTED by bytecode evidence; the real root cause is a client-side biome-precipitation gate. Per the assignment's stop condition, NO code was implemented; the confirmed root cause and a proposed minimal fix are recorded below for the main agent/user to approve.** All evidence below is static bytecode analysis of the mapped 26.3 jars (`javap -c -p`; work artifacts in `/tmp/opencode/weather-fix/`), same method as the diagnosis above.

**1. git4mc still has zero weather code (re-verified).** Case-insensitive search of `src/main/java` for `weather`/`rain`/`thunder`/`gamerule`/`ADVANCE_WEATHER` finds no weather-related code (only "constraints"/"terrain" substrings). There is nothing on the Java side to fix.

**2. Vanilla 26.3 DOES re-sync weather on dimension change — the "nothing re-syncs on entry" hypothesis is false.**

- `changeDimension` no longer exists under that name in 26.3. The dimension-change path is `ServerPlayer.teleport(TeleportTransition)` (the 26.3 successor; `Entity.teleportTo(ServerLevel, x, y, z, relatives, yaw, pitch, boolean)` builds `new TeleportTransition(level, pos, Vec3.ZERO, yaw, pitch, relatives, DO_NOTHING)` and calls `teleport(transition)` — verified in `Entity` bytecode).
- On the dimension-change branch (`newLevel.dimension() != level().dimension()`), `ServerPlayer.teleport` sends `ClientboundRespawnPacket`, then — **unconditionally** (no hidden branch; verified in raw bytecode offsets 303–342) — calls `PlayerList.sendLevelInfo(this, newLevel)`, `sendAllPlayerInfo`, `sendActivePlayerEffects`.
- `PlayerList.sendLevelInfo(ServerPlayer, ServerLevel)` (bytecode offsets 55–121) re-sends weather when the destination level is raining: `if (level.isRaining())` → `ClientboundGameEventPacket(START_RAINING, 0)` + `ClientboundGameEventPacket(RAIN_LEVEL_CHANGE, level.getRainLevel(1.0f))` + `ClientboundGameEventPacket(THUNDER_LEVEL_CHANGE, level.getThunderLevel(1.0f))`, sent in that order after the respawn packet on the same connection/tick. (`Level.isRaining()` = `canHaveWeather() && getRainLevel(1.0f) > 0.2` — verified.)
- Per-tick sync also works for players already standing in a dimension: `MinecraftServer.tickChildren` iterates `getAllLevels()` (= `levels.values()`, no player-presence filter) and every `ServerLevel.tick` runs `advanceWeatherCycle`, which interpolates the level-local `rainLevel`/`thunderLevel` ±0.01/tick toward the shared global `WeatherData.isRaining()`/`isThundering()` (outside the `doWeatherCycle` gamerule gate) and broadcasts `RAIN_LEVEL_CHANGE`/`THUNDER_LEVEL_CHANGE` via `PlayerList.broadcastAll(packet, dimension())` — recipient-filtered by `player.level().dimension()` (verified). So case (i) (player inside the repository dimension while `/weather rain` is typed elsewhere) receives correct levels within ≤100 ticks (5 s ramp, threshold crossed after ~20 ticks/1 s).
- Client side: `ClientPacketListener.handleRespawn` constructs a fresh `ClientLevel` whose `rainLevel` starts at 0 (`ClientLevelData` has no weather fields in 26.3 — verified), and `handleGameEvent` maps `RAIN_LEVEL_CHANGE` → `level.setRainLevel(param)` / `THUNDER_LEVEL_CHANGE` → `setThunderLevel(param)`. The respawn packet precedes the weather packets, so the fresh level receives the re-synced values. The re-sync-on-entry gap therefore does not exist in 26.3.
- Residual (benign) vanilla quirks, for the record: `sendLevelInfo` only sends weather when the destination `isRaining()` (rainLevel > 0.2), so teleporting within ~1 s of `/weather rain` shows rain up to ~1 s later via the per-tick broadcast (self-healing, same as the overworld); flip-time `START_RAINING`/`STOP_RAINING` + companion level packets go through the single-arg unfiltered `broadcastAll(Packet)` (all dimensions — vanilla quirk, harmless while weather is global); client `START_RAINING` sets rainLevel 0.0 and `STOP_RAINING` sets 1.0, corrected by the immediately following `RAIN_LEVEL_CHANGE` in the same tick (`setRainLevel` writes both `oRainLevel` and `rainLevel`, so no interpolation flash).

**3. Confirmed root cause of "no rain in repository dimensions": the `the_void` biome has `has_precipitation: false`, and 26.3's rain renderer skips no-precipitation columns.**

- `WeatherEffectRenderer.extractRenderState(ClientLevel, partialTick, cameraPos, WeatherRenderState)` (called from `LevelExtractor`): `intensity = level.getRainLevel(partialTick)`; `intensity <= 0` → nothing. Otherwise, for every column in the weather radius around the camera it calls `ClientLevel.getPrecipitationAt(columnPos)` and **skips the column when the result is `Biome.Precipitation.NONE`** (bytecode: `getPrecipitationAt` → `== NONE` → `goto` next column; `SNOW` → snow column list; else rain column list).
- `ClientLevel.getPrecipitationAt(pos)`: unloaded chunk → `NONE`; otherwise the chunk's biome → `Biome.getPrecipitationAt(pos, seaLevel)`, which returns `NONE` when `!biome.hasPrecipitation()`, else `SNOW`/`RAIN` by temperature.
- `minecraft:the_void` (`data/minecraft/worldgen/biome/the_void.json` in the common jar) has **`"has_precipitation": false`** (temperature 0.5, downfall 0.5).
- Every git4mc workspace dimension generates `minecraft:the_void` through its flat generator (`src/main/resources/data/git4mc/dimension/workspace.json` and `workspace_00..63.json`: `"biome": "minecraft:the_void"`, one air layer), and the dimension type `git4mc:workspace` keeps `has_skylight: true` / `has_ceiling: false` (so server-side weather state and `canHaveWeather()` are all correct — re-verified, including that the concurrent task-40 edits only changed `features: true→false`).
- Consequence: **zero rain columns render in every repository dimension no matter what the weather state is** — the client rainLevel is correct (sections 2), but the renderer gates each column on biome precipitation. This deterministically explains both reported shapes: case (i) (standing in a repository dimension while rain starts) and case (ii) (teleporting in after `/weather rain`). It is also why the overworld shows rain but repository dimensions do not: only the overworld has precipitation-capable biomes. This is a client rendering gate driven by synced biome data — no server packet (rainLevel/thunder) can override it, which is why the planned "re-send weather after teleport" fix would not have worked.

**4. Teleport entry points (step 1d mapping): all funnel through the vanilla path; no bypass.**

- Commands: `/git4mc overworld` → `Git4McService.teleportToDefaultDestination` → `WorkspaceManager.teleportToDefaultDestination`; select/teleport → `Git4McService.selectAndTeleport` → `WorkspaceManager.selectAndTeleport` (task 28).
- GUI: repository click/teleport buttons and the overworld button (`Git4McGui` call sites) → the same two `Git4McService` methods.
- Destructive-op relocation/rollback (`WorkspaceManager` private `teleport(...)` helper, relocate-on-delete/clear paths) uses the same `player.teleportTo(ServerLevel, ...)`.
- Every one of these ends in `Entity.teleportTo(ServerLevel, …)` → `TeleportTransition` → `ServerPlayer.teleport(TeleportTransition)` → the vanilla respawn + `sendLevelInfo` weather re-sync described above. `PlayerSelectionSync` only re-resolves the selection on `AFTER_PLAYER_CHANGE_LEVEL`; it never teleports.

**Proposed minimal fix (NOT implemented — needs main-agent/user approval; no mixin, no client mod, no new command):**

1. Add a custom biome resource `src/main/resources/data/git4mc/worldgen/biome/workspace.json` mirroring `minecraft:the_void` but with `"has_precipitation": true` (keep `"temperature": 0.5` so precipitation resolves to RAIN, not SNOW), keeping the_void's look/behavior attributes: `"minecraft:visual/sky_color": "#7ba4ff"` and the empty `minecraft:gameplay/natural_mob_spawns` overlay (preserves the no-mobs-in-void semantics), empty feature phases, no carvers.
2. Switch `"biome": "minecraft:the_void"` → `"biome": "git4mc:workspace"` in all 65 dimension JSONs (`data/git4mc/dimension/workspace.json` + `workspace_00..63.json`).
3. The biome reaches clients through vanilla datapack-registry sync (the same mechanism by which the `git4mc:workspace` dimension type already works) — server-side only, satisfying the no-client-mod constraint.

**Caveats / risks of the proposed fix (why it was not applied blindly):**

- **No retroactive effect:** biomes are baked into chunks at generation time, so already-generated repository regions keep `the_void` and will NOT show rain; only newly generated chunks/dimensions get the precipitation biome. Existing user repositories would need regeneration (or a future "regenerate workspace" operation — out of current scope).
- **Concurrent-edit conflict:** all 64 pooled dimension JSONs are currently modified in the working tree by the task-40 agent (`features: true→false`, uncommitted). The biome switch must be applied after that agent finishes, or coordinated, to avoid clobbering.
- **Content/visual side effects** (sky color, mob spawns, fog) must mirror `the_void` exactly and be confirmed in the real client — in-game rain rendering CANNOT be verified in this environment (headless); task 41's checklist line 26 already carries the real-client confirmation ("rain must actually render after weather changes and after teleporting into a repository dimension") — note for the main agent: task 41 already reflects the reduced 2026-12-31 scope, no further checklist edit is needed from this task.
- Server-side state was never the problem: no gamerule, packet, or teleport-ordering change is required, and git4mc needs no Java code change for this fix.

**Tests:** none added — the investigation stopped at the refutation stop-condition before any implementation, and there is no git4mc Java surface to unit-test for a resource-level biome fix. Rain visibility itself cannot be unit-verified here (no real client); verification is the task-41 real-client checklist.

**Wiki:** the proposed fix changes no command/GUI/storage behavior — no wiki edit is needed from this task (the main agent reconciles docs; if the biome fix is approved, a one-line note in `wiki/architecture.md` about the workspace biome would be reasonable).

**Files touched by this investigation:** none in `src/` (no code changes); this handoff section appended to the task file only.

### Implementation (2027-01-01, main agent — approved fix applied)

**Approval:** the user accepted the proposed biome fix together with its generation-time caveat ("ok you can continue", 2027-01-01, following the 2026-12-31 option-A decision).

**Applied exactly as proposed:**

1. New `src/main/resources/data/git4mc/worldgen/biome/workspace.json` — mirrors `minecraft:the_void` field-for-field (same `attributes`: `#7ba4ff` sky color and the empty `minecraft:gameplay/natural_mob_spawns` overlay; same `carvers`, `downfall` 0.5, `effects.water_color` `#3f76e4`, same 11-slot feature list including `minecraft:void_start_platform`; `temperature` 0.5 so precipitation resolves to RAIN) with the single change `"has_precipitation": true`. The mirrored `void_start_platform` feature is why the pool dimensions keep task 40's `"features": false` divergence; the legacy dimension's `features: true` behavior is unchanged because `the_void` carried the same feature.
2. `"biome": "minecraft:the_void"` → `"biome": "git4mc:workspace"` in all 65 dimension JSONs (`workspace.json` + `workspace_00..63.json`); verified 65 switched files and 0 remaining `the_void` references. The concurrent task-40 `features` edits are preserved underneath.
3. No Java code, no mixin, no new command, no client mod — the biome reaches clients through vanilla datapack-registry sync, as proposed.

**Tests:** `DimensionPoolResourcesTest` extended — class javadoc task-51 paragraph plus `everyDimensionFileGeneratesThePrecipitatingWorkspaceBiome` (all 65 files reference `git4mc:workspace`) and `workspaceBiomeMirrorsTheVoidWithPrecipitationEnabled` (precipitation enabled, temperature/downfall 0.5, sky/water color parity, empty carvers, empty spawn categories, 11-slot feature parity). Focused run 2027-01-01: BUILD SUCCESSFUL — the pre-existing generator-parity tests still pass because the pool expectation derives from the legacy file.

**Remaining risk / verification:** rain rendering cannot be verified headless — task 41's real-client checklist carries it (the checklist already reflects the reduced scope). The caveat stands: biomes bake at generation time, so regions generated before this change keep `the_void` and stay dry; task 41 mandates a fresh isolated save, where every repository dimension generates with the new biome. Absence of rain in an older save's pre-existing regions is the documented caveat, not a regression.

**Wiki:** no command/GUI/storage behavior changes; the one-line `wiki/architecture.md` workspace-biome note is folded into the final documentation reconciliation.
