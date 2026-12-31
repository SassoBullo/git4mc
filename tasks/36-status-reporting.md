# 36 — Fix status reporting and clarify clean/dirty messages

**Status:** Complete (2026-12-31) — source: GitHub issue #8 "Status".

## Source (GitHub issue #8)

> git4mc status non funziona: dice sempre uncommitted.
> Io voglio che se lo stato è uguale all'ultimo commit dica "nothing to commit".
> Se non è uguale dica qualcosa per indicarmi di fare un commit.

`git4mc status` does not work: it always says uncommitted. I want it to say "nothing to commit" when the state equals the last commit, and otherwise say something that indicates I should make a commit.

## Goal

(a) Fix `status` so an unchanged workspace reports clean; (b) use clear wording — "nothing to commit" when clean, and a prompt to commit when dirty.

## Current behavior

- `Git4McService.status(repo)` re-captures the world into `build.snapshot` (the working file) via `captureWorkspace`, then runs JGit `git.status()`.
- Wording: `Git4McCommands.statusText` → clean: "working tree clean", dirty: "uncommitted changes: <paths>"; `Git4McGui.statusText` → clean: "Working tree clean", dirty: "Uncommitted: <paths>".
- The user reports it always shows uncommitted even when nothing changed.

## Investigation lead (verified)

- The snapshot gzip encoding is **byte-deterministic**: Java's `GZIPOutputStream` embeds `MTIME = 0` (no timestamp), so identical input produces identical bytes. Gzip timestamps are therefore **not** the cause.
- Check further: (1) whether `BuildSnapshot.capture` / `StructureTemplate.save` produces stable bytes for an unchanged world (NBT ordering, entity UUID/timestamp fields, `DataVersion`, block-state properties); (2) whether JGit `Status` reports the rewritten working file as modified via stat-vs-content comparison; (3) whether the status-path `captureWorkspace` produces bytes identical to the committed blob. Reproduce, then fix so an unchanged workspace compares clean.

## Desired wording

- Clean → "nothing to commit" (or equivalent).
- Dirty → a message that changes exist and prompts a commit (e.g. "uncommitted changes: <paths> — use /git4mc commit to save them").

## Primary files

- `src/main/java/com/sassobullo/git4mc/Git4McService.java` (`status`)
- `src/main/java/com/sassobullo/git4mc/workspace/WorkspaceManager.java` (`captureWorkspace`)
- `src/main/java/com/sassobullo/git4mc/workspace/BuildSnapshot.java` (`capture`/`captureTemplate`/`writeTag` determinism)
- `src/main/java/com/sassobullo/git4mc/repo/SnapshotStore.java` (`status`)
- `src/main/java/com/sassobullo/git4mc/Git4McCommands.java` (`statusText`)
- `src/main/java/com/sassobullo/git4mc/Git4McGui.java` (`statusText`, `sendStatus`)
- Focused tests under `src/test/`; `wiki/`

## Work

- Reproduce "always uncommitted" (isolated save or a unit test that captures twice and compares bytes).
- Identify and fix the non-determinism/comparison bug so an unchanged workspace reports clean.
- Update `statusText` wording in both the command and GUI paths to the requested "nothing to commit" / "prompt to commit" messages.
- Ensure the fix does not break dirty detection (real edits must still show as uncommitted).
- Update the wiki.

## Acceptance criteria

- An unchanged workspace since the last commit reports clean ("nothing to commit").
- A workspace with real edits reports dirty with a prompt to commit.
- Both the command and GUI status use the clear wording.
- Focused tests (including a capture-determinism test) plus the full Gradle suite pass.

## Handoff notes

Completed 2026-12-31 (issue #8: "git4mc status non funziona: dice sempre uncommitted").

### Repro

- The previous smoke had a gap that hid the bug: `run/logs/latest.log` shows `status` ran BEFORE the commit ("uncommitted changes: build.snapshot" — correct for a commit-less repo) and was never re-run after the commit.
- A standalone JGit 7.8.1 repro (identical-byte rewrite via temp file + `ATOMIC_MOVE`) proved JGit compares content, not stat info — the "JGit stat cache" candidate is disproven.
- The real repro is capture-side: two `BuildSnapshot.capture` calls on an unchanged world containing entities produce different bytes, because entity runtime state advances every tick. `status` re-captures and diffs, so the tree looks dirty forever.

### Root cause (confirmed)

Entity serialization writes volatile per-tick state verbatim. Verified via javap on the deobfuscated MC 26.3 jar (`Entity.saveWithoutId` plus the per-type save methods):

- `Entity`: `Motion`, `fall_distance`, `Fire`, `Air`, `OnGround`, `PortalCooldown`, `invulnerable_time` (when > 0), `TicksFrozen` (when > 0), `HasVisualFire` (when true).
- `ItemEntity` / `ExperienceOrb`: `Age` increments every tick.
- `AgeableMob`: `Age` / `ForcedAge` / `AgeLocked` (aging progress).
- `AbstractArrow`: `life` increments, `shake` decays.

Ruled out by inspection/experiment: gzip layer (`GZIPOutputStream` writes `MTIME = 0`, byte-deterministic), NBT map ordering (stable `String.hashCode`), entity iteration order (hash-stable), `StructureTemplate.save` determinism, `loadRegionChunks` (fully synchronous), capture/commit write paths (atomic temp + `ATOMIC_MOVE` only), and pool/legacy routing mismatch (issue #8 was filed 2026-12-29 20:31 UTC, before pool commit 6a30b20 at 22:35 UTC; the pre-pool status path is identical). Issue #5's user flow (redstone dropped as item entities into the workspace) is exactly the volatile-entity scenario; the workspace dimension is flat `the_void` air, so entities only enter via player actions.

### Fix

- `BuildSnapshot`: new `VOLATILE_ENTITY_NBT_KEYS` set and `normalizeCapturedEntities`, called in `captureTemplate` after `filterCapturedEntities` and before `validateStructure`. It strips the per-tick keys from every retained entity record and recursively through nested passenger `Passengers` NBT (passenger compounds are full entity NBT compounds — verified against vanilla `saveWithoutId` and the existing `serializedEntityCount` walk). Removal is behaviour-safe: every corresponding load reads a fresh-state default when the key is absent (verified via javap: `Motion` → `Vec3.ZERO`, `Air` → max air supply, all others → `0`/`false`). Deliberate trade-off: transient runtime progress (item age, baby growth, arrow flight, burning, breathing) is not captured — a baby ageable mob normalizes to adult on restore (load default `Age = 0`); identity data (position, rotation, UUID, custom name, persistent payloads) is retained.
- Wording: `Git4McCommands.statusText` clean → "nothing to commit", dirty → "uncommitted changes: <paths> — use /git4mc commit to save them"; `Git4McGui.statusText` mirrors it capitalised ("Nothing to commit" / "Uncommitted changes: …"). `/git4mc` and `/g4m` share one command tree, so both roots get the wording.

### Dependency on pool work

The fix is capture-level (`BuildSnapshot.capture`) and routing-independent: every capture path benefits. The `status` recapture gate (`workspaces.layout().isAssigned` — legacy slot) and task 29's content-operation guard for pool-assigned repositories are pre-existing pool-era behaviour, unchanged by this task.

### Tests

- New `BuildSnapshotTest.captureOfUnchangedWorldIsByteIdenticalWhenOnlyEntityRuntimeStateChanges`: captures a world with a live zombie (re-stubbing `getEntitiesOfClass` to scan `liveEntities` like the `getEntities` stub), mutates `Motion`/`Fire`/`Air`/`PortalCooldown` to simulate ticking, re-captures → byte-identical; the normalized snapshot also restores (the zombie is re-inserted). Verified to FAIL without the fix (469 vs 490 bytes).
- New `BuildSnapshotTest.normalizeCapturedEntitiesStripsPerTickRuntimeStateRecursively`: every volatile key is stripped at the root AND inside nested passengers; identity keys (`id`, `UUID`, `Health`, `CustomName`) survive; a tag without entity records is a no-op.
- New `Git4McStatusWordingTest` (4 tests): command and GUI, clean → "nothing to commit" (old wording asserted absent), dirty → changed paths plus the `/git4mc commit` prompt.
- Existing `SnapshotStoreTest.statusReflectsWorkingTreeAndCommits` keeps covering commit → clean and edit → dirty at the store level.
- Focused run: `./gradlew test --tests 'com.sassobullo.git4mc.workspace.BuildSnapshotTest' --tests 'com.sassobullo.git4mc.Git4McStatusWordingTest'` → 51 + 4 tests, 0 failures.
- Full suite: `./gradlew test` → 29 suites / 243 tests, 0 failures, 0 errors (baseline was 28 suites / 237 tests; +1 suite `Git4McStatusWordingTest`, +2 `BuildSnapshotTest` determinism/normalization tests, +4 wording tests).

### Files touched

- `src/main/java/com/sassobullo/git4mc/workspace/BuildSnapshot.java` (normalization)
- `src/main/java/com/sassobullo/git4mc/Git4McCommands.java` (`statusText`)
- `src/main/java/com/sassobullo/git4mc/Git4McGui.java` (`statusText`)
- `src/test/java/com/sassobullo/git4mc/workspace/BuildSnapshotTest.java` (2 tests + `assertArrayEquals` import)
- `src/test/java/com/sassobullo/git4mc/Git4McStatusWordingTest.java` (new, 4 tests)
- `wiki/commands.md`, `wiki/gui.md` (wording + verification status)
- `tasks/36-status-reporting.md`, `tasks/README.md` (this note + index row)

### Remaining risk

- No runtime smoke on a fresh isolated save was run for this task (consistent with tasks 31/32/34/37/39, which completed on dispatcher/unit-level evidence); a real-client pass of the issue #8 flow (drop items → commit → status) is recommended.
- Entities captured mid-transient-state (burning, swimming, portal cooldown, knockback invulnerability) restore to fresh state; a baby ageable mob restores as adult. Both are deliberate normalization trade-offs documented above.
- The volatile key set covers vanilla MC 26.3 keys; a mod that writes its own per-tick entity NBT keys outside the set would still make status noisy.