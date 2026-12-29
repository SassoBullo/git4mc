# 19 — Per-player selection state

**Status:** Complete (2026-12-29) — selection model implemented and unit-verified; see handoff notes.

## Goal

Introduce a UUID-keyed repository selection model so one player can select a different repository from another player. Do not integrate teleportation or GUI routing in this task; later dimension work will consume the model.

## Primary files

- `src/main/java/com/sassobullo/git4mc/workspace/WorkspaceManager.java`
- A new selection/context class or store (name at the implementer's discretion)
- Focused tests under `src/test/java/com/sassobullo/git4mc/`
- `ROADMAP.md` (item 5 and multiplayer invariants)

## Work

- Define per-player selected-repository state keyed by player UUID, including persistence policy and stale/invalid repository handling.
- Provide a small API for selecting, clearing, and querying a player's repository without accessing a world.
- Keep existing command/GUI behavior unchanged in this task; integration with per-repository dimensions is a later task.
- Define how console commands will supply an explicit repository or documented server default later.

## Acceptance criteria

- Two players can select different repositories independently; selecting for one does not change the other's selection.
- Clearing or invalidating a selection has defined, tested behavior.
- Focused unit tests pass and no world loading, teleportation, or GUI behavior changes are introduced.
- The model is ready for the later per-repository dimension routing task.

## Handoff notes

- **Status:** Ready for review (2026-12-29) — implementation and focused tests complete. Full suite is green except `Git4McGuiPaletteTest`, which belongs to concurrently edited task 23 and fails identically in isolation (unrelated bootstrap NPE).
- **Implementation:** new `src/main/java/com/sassobullo/git4mc/workspace/PlayerRepositorySelection.java` — a standalone, thread-safe (`ConcurrentHashMap`) **runtime** store keyed by player `UUID`:
  - `select(UUID, String)` validates via `RepoManager.validateRepositoryName` before any mutation; invalid/null/blank/unsafe names throw `IllegalArgumentException` and leave the player's previous selection untouched; concurrent selects for one UUID resolve last-writer-wins.
  - `clear(UUID)` removes a selection; clearing an unknown player is a safe no-op (returns `false`).
  - `repositoryFor(UUID)` returns `Optional<String>`; unknown players return empty.
  - `snapshot()` returns an unmodifiable point-in-time copy in a deterministic order (unsigned most-significant UUID bits, then least-significant).
  - No world, file system, server, player entity, command, or GUI access and no persistence. `WorkspaceManager` and its persisted `active-repository` behavior are unchanged; `Git4McGui.java`/GUI docs (task 23) and `DimensionMetadata.java`/tests (task 18) were not touched.
- **Tests:** `src/test/java/com/sassobullo/git4mc/workspace/PlayerRepositorySelectionTest.java` (8 tests): two players select different repositories independently; no leakage between UUIDs (incl. one-bit-apart UUIDs); invalid names rejected without changing previous selection; clear-unknown no-op and query-unknown-empty; deterministic, unmodifiable snapshot across insertion orders; concurrent select/query consistency plus select/clear race convergence; structural reflection check that no declared field/constructor/method signature references a non-core-JDK type (proves no persistence/world/server dependency).
- **Verification (Java 25 toolchain per AGENTS.md):**
  - `./gradlew test --tests 'com.sassobullo.git4mc.workspace.PlayerRepositorySelectionTest'` → 8/8 pass.
  - `./gradlew test` → only `Git4McGuiPaletteTest` fails ("Components not bound yet" NPE; task 23's in-flight test, fails the same way when run alone).
  - Full suite minus that class (all 18 remaining test classes): BUILD SUCCESSFUL.
- **Decisions recorded:** short task-19 entry appended to the `ROADMAP.md` decisions log — selection is runtime state keyed by player UUID, not a new disk-persisted setting (independent persistence could violate the containing==selected invariant); the later lifecycle task must reconstruct or clear each player's selection from their current dimension on join, respawn, teleport, and disconnect; console commands are not per-player and keep an explicit repository argument or the server-global active repository until the integration task defines compatibility; `WorkspaceManager`'s persisted `active-repository` behavior is unchanged.
- **Dependency:** Task 17/18 establishes the dimension model; task 19 must precede teleport/GUI integration.
- **For the later lifecycle/integration task:** wire `PlayerRepositorySelection` into the server lifecycle (reconstruct/clear from the current dimension on join/respawn/teleport/disconnect), route GUI/command resolution through it (explicit repo argument → current repo dimension → player selection → "no repository selected"), and define the console-command compatibility path against `WorkspaceManager.activeRepository`.
- **Remaining risk:** the existing server-global `activeRepository` API still needs a deliberate migration or compatibility path during integration; if the store later becomes owned by `WorkspaceManager`, reconcile with concurrent dimension-lifecycle edits to that file. Task 23's `Git4McGuiPaletteTest` failure must be resolved by its owner before the next full-suite gate.