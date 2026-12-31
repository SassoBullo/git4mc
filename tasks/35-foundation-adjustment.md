# 35 — Configurable foundation: material, height, and dimensions

**Status:** Open — DEFERRED by user decision (2026-12-31): implement the WHOLE task later; do not split or partially implement. Source: GitHub issue #7 "Regolazione base". Design-heavy; overlaps `ROADMAP.md` items 7–9 — when picked up, reconcile with the ROADMAP decisions log (fixed 16-block expansion step, shrink-to-content-bounds with margin, foundation-as-support) and the pool-content machinery item first.

## Source (GitHub issue #7)

> Voglio poter cambiare materiale, altezza e dimensioni della base

I want to be able to change the material, height, and dimensions of the base.

## Goal

Let a repository configure its foundation/base: the material (not just bedrock), the height (Y level), and the dimensions (region footprint/size), persisted per repository and exposed through commands/GUI.

## Current behavior

- `WorkspaceManager.layFoundation` / `layFoundationBlocks` place a bedrock layer at the region origin Y (`foundationY = region.origin().getY()`).
- Region size is fixed: `WorkspaceLayout.REGION_WIDTH = 64`, `REGION_HEIGHT = 256`, `REGION_LENGTH = 64`, `REGION_STRIDE = 128`.
- The foundation is structural support and (per `ROADMAP.md` item 7) is currently captured into snapshots.
- There is no per-repository configuration of foundation material/height or region dimensions.

## Relationship to ROADMAP

This task overlaps `ROADMAP.md` items **7** (foundation excluded from saved content), **8** (region expansion commands), and **9** (auto-shrink/re-center). "Dimensions of the base" ≈ region size (expansion/variable bounds); "height" ≈ foundation Y level or region height; "material" ≈ foundation block. Read those items and the decisions log first and align — do not duplicate or conflict with the planned design. Given the scope, consider splitting into sub-tasks (material/height vs dimensions) during implementation.

## Primary files

- `src/main/java/com/sassobullo/git4mc/workspace/WorkspaceLayout.java` (region constants, bounds)
- `src/main/java/com/sassobullo/git4mc/workspace/WorkspaceManager.java` (`layFoundation`, `layFoundationBlocks`, `initializeWorkspace`, `initializePoolRegion`, `resetWorkspace`)
- `src/main/java/com/sassobullo/git4mc/workspace/DimensionMetadata.java` (per-repository bounds/settings persistence)
- `src/main/java/com/sassobullo/git4mc/workspace/BuildSnapshot.java` (snapshot size compatibility)
- `src/main/java/com/sassobullo/git4mc/Git4McCommands.java`, `Git4McGui.java` (configuration UX)
- `ROADMAP.md` items 7–9; `wiki/`

## Work

- Read `ROADMAP.md` items 7–9 and the decisions log; reconcile this task with the planned foundation/expansion/shrink design.
- Decide per-repository persistence for foundation material, foundation height (Y), and region dimensions (bounds); bump the metadata state format if needed while keeping older versions readable.
- Implement configurable foundation laying (material + Y level) instead of hardcoded bedrock at the origin Y.
- Implement variable region dimensions (at least the "dimensions" part) with snapshot size compatibility: old snapshots must remain loadable (per-snapshot size or migration).
- Add operator-gated configuration UX (command + GUI prompt).
- Update the wiki.

## Acceptance criteria

- Players can configure the foundation material, height, and region dimensions per repository, persisted across restarts.
- The fixed 64×256×64 assumption is replaced or extended without breaking existing repositories or snapshots.
- Snapshot compatibility is preserved (older commits/releases/exports remain loadable).
- Configuration is operator-gated.
- Focused tests plus the full Gradle suite pass. (Because of the scope, coordinate with `ROADMAP.md` items 7–9 and decide whether to split.)

## Handoff notes

- _To be filled by the implementing agent: what changed, tests run, remaining risk._