# 27 — Player selection synchronization

**Status:** Complete (2026-12-29) — `PlayerSelectionSync` wires the task 19 store to join/respawn/teleport/disconnect via existing Fabric events; 9 focused tests added; isolated clean-startup check passed.

## Goal

Wire the existing runtime `PlayerRepositorySelection` store to player dimension lifecycle events so selection always reflects the repository containing the player, without changing command or GUI routing yet.

## Primary files

- `src/main/java/com/sassobullo/git4mc/Git4Mc.java`
- `src/main/java/com/sassobullo/git4mc/workspace/PlayerRepositorySelection.java`
- `src/main/java/com/sassobullo/git4mc/workspace/DimensionMetadata.java`
- A focused selection-synchronization class
- Focused tests and `wiki/agent-guide.md`/`wiki/architecture.md`

## Work

- Add server-thread synchronization for join, respawn, dimension change/teleport, and disconnect using available Fabric lifecycle APIs and explicit hooks where needed.
- Resolve a pool dimension to its repository through `DimensionMetadata`; select that repository for the player UUID, or clear the selection for the overworld/display dimension, the legacy workspace, an unassigned pool dimension, or an unknown dimension.
- On disconnect, remove the runtime selection; on reconnect, derive it from the player's current dimension. Do not persist selection independently.
- Leave the persisted server-global `activeRepository` and all command/GUI behavior unchanged in this task. Console behavior remains for task 29.

## Acceptance criteria

- Two players in different pool dimensions have independent selections; one player's dimension change does not affect the other.
- Join, respawn, manual dimension change, and disconnect produce the defined selection state without world writes or stale UUID entries.
- Unknown/unassigned dimensions fail safely with a clear selection state rather than selecting the wrong repository.
- Focused tests and the full Gradle test suite pass; no command/GUI routing changes are introduced.

## Handoff notes

- **Status:** Complete (2026-12-29). Added root-package `PlayerSelectionSync` (sibling of `Git4McTextInput`; the `workspace/` package stays world/server-free) and wired it in `Git4Mc.onInitialize`; no command/GUI routing, `WorkspaceManager`, persisted `activeRepository`, `DimensionMetadata` storage format, or shipped resource changed.
- **Implementation:** `PlayerSelectionSync` owns a static `PlayerRepositorySelection` store (runtime-only, never persisted). `register()` hooks `ServerPlayConnectionEvents.JOIN/DISCONNECT`, `ServerEntityLevelChangeEvents.AFTER_PLAYER_CHANGE_LEVEL`, `ServerPlayerEvents.AFTER_RESPAWN`, and `ServerLifecycleEvents.SERVER_STOPPED` (→ `clearAll()`). The pure decision logic is `resolveRepository(Identifier, List<Entry>)` (dimension selects a repository only on an exact, unambiguous `dimensionId()` match; everything else clears) plus `sync(...)`/`applyResolution(...)` which select-or-clear and fail safe to a cleared selection on any metadata/service error. All world/level reads happen on the server thread inside the event handlers; the store itself stays thread-safe and world/file-free.
- **Event/API choices actually available in 0.170.0+26.3 (jar evidence):**
  - `fabric-networking-api-v1 6.4.6+4db312d15d` → `ServerPlayConnectionEvents.JOIN/DISCONNECT` (join derives selection from the current dimension; disconnect removes the UUID).
  - `fabric-entity-events-v1 6.0.8+12f409e25d` → `ServerEntityLevelChangeEvents.AFTER_PLAYER_CHANGE_LEVEL` (player, origin, current) and `ServerPlayerEvents.AFTER_RESPAWN` (old, new, alive). Verified via `javap` that `AFTER_PLAYER_CHANGE_LEVEL` is injected at the tail of `ServerPlayer.triggerDimensionChangeTriggers`, which every 26.3 dimension-change path funnels through (`Entity.teleportTo(ServerLevel,…)` → `TeleportTransition` → `ServerPlayer.teleport` → `triggerDimensionChangeTriggers`), so `/tp`, `/execute in … tp`, portals, ender eyes, and `WorkspaceManager` relocation are all covered without mixins or a per-tick diff. `PlayerList.respawn` constructs a new `ServerPlayer` rather than teleporting, which is why `AFTER_RESPAWN` is also wired; `Player.getUUID()` is the stable GameProfile UUID across respawns.
  - No mixin was added; the existing Fabric events fully cover join, respawn, teleport, and disconnect, so the tick-diff fallback was unnecessary.
- **Ownership/lifetime decision:** static `Git4McTextInput`-style holder; state resets on `SERVER_STOPPED` via `clearAll()`, so nothing leaks across server restarts or singleplayer re-entry. Tasks 28/29 read the store through the plain static accessor `PlayerSelectionSync.selection()` — no dependency on the service or command wiring, so there is no circular dependency. Metadata for resolution is obtained lazily via the existing `Git4McCommands.service(server).dimensionMetadata()`; a failing service degrades to a cleared selection instead of breaking event dispatch.
- **Tests:** new `PlayerSelectionSyncTest` (9 tests) covers independent per-player selections, join in assigned/unassigned-pool/overworld/legacy/unknown dimensions, respawn and manual dimension change, disconnect removing the UUID with no stale entries, server-stop reset, the pure resolver's ambiguity/degenerate-input safety, fail-safe metadata errors, and store reachability. Totals: before 21 suites / 179 tests → after **22 suites / 188 tests / 0 failures / 0 errors**; `./gradlew test` green.
- **Isolated-server check:** fresh save at `/tmp/opencode/git4mc-sync.ec7b462d/` (pointer `/tmp/opencode/git4mc-sync-latest-path`), port 25657, `offline-mode=true`, `pause-when-empty-seconds=0`. `git4mc initialized` logged (proves `PlayerSelectionSync.register()` resolved every event reference — a missing/misnamed field would throw `NoSuchFieldError` there); `Done (3.389s)`; 68-level startup and shutdown save lists (136 total); zero ERROR/Exception lines; server idle in the normal tick loop; clean `stop` → `git4mc service stopped`. The startup ordering (chunk-save then "service started") matches the known-good task-26 baseline exactly. No stray processes after shutdown.
- **Dependency:** Task 26 provides the actual pool dimension IDs; task 19 provides the runtime selection store.
- **Remaining risk:** No real client exists in this environment, so client-scope dimension synchronization, respawn-packet behavior, and sky/rendering on pool dimensions remain unverified (server-side only). Teleport-event coverage was proven statically against the 26.3 bytecode and the Fabric 0.170.0 mixins rather than by an in-game join; a runtime player-join smoke test is not possible here. If a future Minecraft/Fabric release reroutes dimension changes away from `triggerDimensionChangeTriggers`/`PlayerList.respawn`, the event coverage would need re-verification.
