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

All 16 tasks are complete; task 15 performed the final review and published the initial work to `origin/main`, and task 16 prepared the singleplayer-compatible 0.1.1 packaging fix. Task 12's console-scope verification and task 14's clean-build smoke remain the functional verification baseline; task 16 verifies loader metadata and artifact packaging, but real-client GUI, chat-prompt, block-placement, and teleport behavior remains pending the user's singleplayer run (recorded in the task handoff notes and the [subagent guide](../wiki/agent-guide.md) verification status).

## Status convention

- **Open**: not yet accepted by a subagent.
- **In progress**: actively being implemented; record the session or branch in the handoff notes.
- **Ready for review**: implementation and tests are present, but final verification remains.
- **Complete**: acceptance criteria are met and the handoff notes contain verification evidence.

The files are intentionally small enough to be read independently. Related tasks may share source files; coordinate through this index rather than creating another work queue.
