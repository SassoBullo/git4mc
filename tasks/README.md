# git4mc subagent task files

This directory is a handoff queue, not a second user-facing wiki. Each file describes one focused work item so a future subagent can take one task without reconstructing the whole project.

## Start here

1. Read [`../AGENTS.md`](../AGENTS.md) for the compact operating contract.
2. Read [`../wiki/agent-guide.md`](../wiki/agent-guide.md) for the repository layout, invariants, and build commands.
3. Run `git status --short` and inspect existing changes before editing. The implementation currently has substantial uncommitted work; do not overwrite it.
4. Choose one open file below, read its acceptance criteria, and make only the changes needed for that item.
5. Update the file's **Handoff notes** with what changed, tests run, and any remaining risk. Do not mark it complete merely because code compiles.
6. Leave commits and pushes to `15-review-publish.md` unless the user explicitly requests them.

## Task index

| ID | Work item | Focus | Status |
| --- | --- | --- | --- |
| 01 | [Snapshot placement safety](01-snapshot-safety.md) | Validate before destructive writes, verify placements, and preserve rollback. | Complete |
| 02 | [Block-entity capture and restore](02-block-entities.md) | Resolve air block-entity handling and avoid duplicate or silent NBT loading. | Complete |
| 03 | [Air-state preservation](03-air-states.md) | Preserve cave, void, and modded air while restoring exact vanilla air. | Complete |
| 04 | [Entity restoration](04-entity-restoration.md) | Support entity-only snapshots and verified recursive rider restoration. | Complete |
| 05 | [Entity boundary and UUID safety](05-entity-boundaries.md) | Preflight UUID collisions and incomplete cross-boundary entity trees. | Complete |
| 06 | [Dense export and palettes](06-export-format.md) | Produce bounded dense exports with correct palette semantics. | Complete |
| 07 | [Atomic file writes](07-atomic-writes.md) | Remove non-atomic fallback writes from persistent state files. | Complete |
| 08 | [Release-load transaction](08-release-transaction.md) | Keep world and `build.snapshot` consistent when loading a release. | Complete |
| 09 | [HTTP loopback enforcement](09-http-loopback.md) | Reject non-loopback listeners in configuration and at bind time. | Complete |
| 10 | [Repository regression tests](10-repository-tests.md) | Cover live edits, refs, exact tags, and slash-containing release names. | Complete |
| 11 | [Export regression tests](11-export-tests.md) | Cover dense air records and hashed export filename collisions. | Complete |
| 12 | [Runtime UI verification](12-runtime-ui-verification.md) | Exercise real commands, chest clicks, prompts, placement, and relocation. | Complete (console scope; client-dependent steps statically reviewed only) |
| 13 | [Wiki consistency pass](13-wiki-consistency.md) | Bring behavior documentation in line with the finished implementation. | Complete |
| 14 | [Clean build and isolated smoke](14-build-smoke.md) | Run Java 25 tests/build and a fresh server-save smoke test. | Complete |
| 15 | [Final review and publish](15-review-publish.md) | Review the diff, exclude generated files and secrets, commit, and push. | Complete (2026-12-29) |
| 16 | [Singleplayer loader compatibility](16-singleplayer-compatibility.md) | Allow the integrated singleplayer server to load the mod and prepare the 0.1.1 release. | Complete (2026-12-29) |
| 17 | [Persistent repository dimension design](17-dimension-design.md) | Validate the MC 26.3 dimension registry/lifecycle approach and migration constraints. | Complete (2026-12-29) |
| 18 | [Dimension metadata model](18-dimension-metadata.md) | Persist stable per-repository dimension IDs and bounds without loading worlds. | Complete (2026-12-29) |
| 19 | [Per-player selection state](19-player-selection-state.md) | Add UUID-keyed selection state without changing world routing yet. | Complete (2026-12-29) |
| 20 | [Bare command opens GUI](20-root-gui.md) | Make player `/git4mc` open the GUI while preserving console help. | Complete (2026-12-29) |
| 21 | [`/g4m` command alias](21-g4m-alias.md) | Register the complete command tree under `/g4m` using shared logic. | Complete (2026-12-29) |
| 22 | [`-` cancel token](22-cancel-token.md) | Use `-` for cancellation and resolve the release-notes sentinel conflict. | Complete (2026-12-29) |
| 23 | [Block palette update](23-block-palette.md) | Use the requested six blocks in the requested order. | Complete (2026-12-29) |
| 24 | [Repository display icon](24-repository-icon.md) | Persist and display a per-repository icon block. | Complete (2026-12-29) |
| 25 | [Pool lifecycle and clock prototype](25-pool-prototype.md) | Validate pool lifecycle and 26.3 clock behavior in an isolated save. | Complete (2026-12-29) |
| 26 | [Pool dimension resources](26-pool-resources.md) | Bundle the 64 pre-registered pool dimensions matching metadata IDs. | Complete (2026-12-29) |
| 27 | [Player selection synchronization](27-player-selection-sync.md) | Reconcile UUID selection with join, respawn, dimension change, and disconnect. | Complete (2026-12-29) |
| 28 | [Player select and teleport](28-player-select-teleport.md) | Add per-player selection and teleport service behavior. | Complete (2026-12-29) |
| 29 | [Player routing and console compatibility](29-player-routing-console.md) | Route player commands/GUIs and define console and incompatible-save behavior. | Complete (2026-12-29) |
| 30 | [Block ignore filter](30-block-ignore-filter.md) | Per-repository ignore filter so selected blocks are not captured/committed (GitHub #1). | Open |
| 31 | [Commit description](31-commit-description.md) | Add a multi-line commit description/body (GitHub #2). | Open |
| 32 | [Commit author](32-commit-author.md) | Record and show the acting player as the commit author (GitHub #3). | Open |
| 33 | [Checkout entity bug](33-checkout-entity-bug.md) | Fix stale entities and blocks dropping as entities during checkout/restore (GitHub #5). | Open |
| 34 | [History HEAD marker](34-history-head-marker.md) | Mark the current HEAD commit in history/log (GitHub #6). | Open |
| 35 | [Foundation adjustment](35-foundation-adjustment.md) | Configurable foundation material, height, and dimensions (GitHub #7; overlaps ROADMAP 7–9). | Open |
| 36 | [Status reporting](36-status-reporting.md) | Fix always-uncommitted status and clarify clean/dirty wording (GitHub #8). | Open |
| 37 | [History/log consolidation](37-history-log-consolidation.md) | Keep `log`, drop the duplicate `history`, rename GUI wording (GitHub #9). | Open |
| 38 | [Delete repo and overworld exit](38-delete-repo-and-overworld-exit.md) | Safe repository deletion and a user-facing return to the overworld (GitHub #10). | Open |
| 39 | [Menu/gui consolidation](39-menu-gui-consolidation.md) | Keep `gui`, drop the duplicate `menu` (GitHub #11). | Open |

Tasks 01–16 are complete; task 15 performed the final review and published the initial work to `origin/main`, and task 16 prepared the singleplayer-compatible 0.1.1 packaging fix. Tasks 17–24 are the first feature batch and are complete: dimension design/metadata, per-player selection state, bare-root GUI, `/g4m` alias, cancel token, block palette, and repository icons. Tasks 25–29 are complete: pool prototype, 64 bundled pool dimension resources, player selection synchronization, the per-player select/teleport service API, and player/console command+GUI routing with the content-operation guard. The tree verifies with 26 test suites and 219 tests, 0 failures. The next release is intentionally incompatible with existing shared-workspace saves; use fresh saves for verification and do not require migration unless backward compatibility is later requested. Geometry, environment, and showroom work remains for later batches. Task 12's console-scope verification and task 14's clean-build smoke remain the functional verification baseline; real-client GUI, chat-prompt, block-placement, and teleport behavior remains pending the user's singleplayer run. Tasks 30–39 are Open and were captured on 2026-12-31 from the GitHub issue tracker (issues #1, #2, #3, #5, #6, #7, #8, #9, #10, #11); issue #4 was already resolved by the bare-root GUI work (tasks 20/29), so it has no task file. They cover command/GUI usability, commit metadata, the checkout entity bug, status reporting, foundation customization, and repository lifecycle. Task 35 overlaps `ROADMAP.md` items 7–9, and tasks 34/37/39 all touch the command tree and history GUI, so reconcile overlapping source edits before another agent continues in the same area.

## Status convention

- **Open**: not yet accepted by a subagent.
- **In progress**: actively being implemented; record the session or branch in the handoff notes.
- **Ready for review**: implementation and tests are present, but final verification remains.
- **Complete**: acceptance criteria are met and the handoff notes contain verification evidence.

The files are intentionally small enough to be read independently. Related tasks may share source files; coordinate through this index rather than creating another work queue.
