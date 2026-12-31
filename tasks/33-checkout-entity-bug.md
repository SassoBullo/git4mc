# 33 — Checkout leaves stale entities and drops replaced blocks as entities

**Status:** Open (captured 2026-12-31) — source: GitHub issue #5 "checkout bug".

## Source (GitHub issue #5)

> Se torni ad un commit vecchio lascia le entità vecchie es redstone
>
> Quando viene ricaricato un commit diverso da quello esistente ed i blocchi vengono rimpiazzati (es. concreto viene rimpiazzata la redstone) certi blocchi cadono come entità

When returning to an old commit it leaves the old entities (e.g. redstone). When a commit different from the existing one is reloaded and blocks are replaced (e.g. concrete replacing redstone), certain blocks fall as entities.

## Goal

Fix checkout/restore so that (a) no stale entities remain from the previous state, and (b) block replacement during restore does not spawn unintended item or falling-block entities.

## Current behavior

- Checkout path: `Git4McService.checkoutRepository` → `CheckoutTransaction.run(previousWorld, data -> workspaces.restoreRegion(repo, data), postCheckout -> repositories.checkout(...))`.
- `WorkspaceManager.restoreRegion` → `BuildSnapshot.restore(level, region, data)`, which calls `clearRegion` then `place`.
- `clearRegion` discards non-player entities inside `bounds(origin, size)` (`AABB.encapsulatingFullBlocks(origin, origin.offset(size-1))`) and sets every non-vanilla-air block to AIR with `UPDATE_ALL`.

## Symptoms to reproduce

1. **Stale entities remain** after checkout (e.g. redstone-related item/falling entities). Candidate causes: the region AABB (`bounds`/`getEntities`) misses entities whose bounding box intersects but whose position is outside, entity discard is incomplete, or `place` re-introduces entities that should not be there.
2. **Blocks fall as entities** when replaced (e.g. concrete over redstone). Candidate causes: gravity blocks (sand, gravel, concrete powder, anvil, dragon egg, …) becoming `FallingBlockEntity`, or blocks dropping items, during the clear/place sequence or world physics.

## Primary files

- `src/main/java/com/sassobullo/git4mc/workspace/BuildSnapshot.java` (`restore`, `clearRegion`, `place`, `bounds`, entity capture/discard, gravity handling)
- `src/main/java/com/sassobullo/git4mc/workspace/WorkspaceManager.java` (`restoreRegion`, `withPlayersRelocated`)
- `src/main/java/com/sassobullo/git4mc/repo/CheckoutTransaction.java`
- Focused tests under `src/test/`

## Work

- Reproduce both symptoms on a fresh isolated save (per `AGENTS.md`, under `/tmp/opencode/`; never reuse `/workspace/git4mc/run/world`).
- Diagnose whether stale entities come from AABB coverage, incomplete discard, or re-placement; fix so the region ends with exactly the restored state's entities.
- Diagnose whether falling/dropping entities come from gravity blocks or physics during `clearRegion`/`place`; suppress drops/falling-block spawning for the duration of a restore (and restore normal behavior afterward).
- Preserve existing restore guarantees: player safety, cross-boundary entity-tree refusal, and in-memory backup rollback.
- Add regression tests (unit where feasible) and document the runtime reproduction.

## Acceptance criteria

- Checking out a different commit leaves no entities from the previous state inside the region.
- Block replacement during checkout/restore does not spawn item or falling-block entities.
- Player-safety, cross-boundary, and rollback guarantees are unchanged.
- Runtime reproduction is documented on an isolated fresh save; focused tests plus the full Gradle suite pass.

## Handoff notes

- _To be filled by the implementing agent: what changed, tests run, remaining risk._