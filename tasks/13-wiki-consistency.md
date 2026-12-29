# 13 — Wiki consistency pass

**Status:** Complete (2026-12-29) — final consistency pass done; all acceptance criteria met. Wiki, task index, and root docs are link-checked and match the implemented behavior; verification status is stated honestly (console scope runtime-verified; client-dependent behavior statically reviewed only).

## Goal

Keep the English wiki useful to both players and future subagents, with behavior and implementation status clearly distinguished.

## Primary files

- `AGENTS.md`
- `wiki/README.md`
- `wiki/agent-guide.md`
- `wiki/architecture.md`
- `wiki/development.md`
- `wiki/commands.md`
- `wiki/gui.md`
- `wiki/releases-schematics.md`
- `tasks/README.md`

## Work

- The initial agent guide, source map, and task index are being added as part of this handoff. Review links and make any needed corrections.
- Update remaining behavior documentation for dense exports, hashed filenames, exact release export, and final loopback-only HTTP behavior.
- Command syntax for slash-containing release names is now documented in `wiki/commands.md` (task 10 resolved: quoted-phrase syntax required).
- Mark unverified or pending behavior rather than presenting intended safety fixes as completed facts.
- Keep the wiki in English and avoid generated files, secrets, and session-specific temporary paths in permanent documentation.

## Acceptance criteria

- Wiki index, agent guide, task index, and behavior pages link to one another correctly.
- Commands and GUI documentation match the implemented command tree.
- Pending runtime verification is visible to future subagents.

## Handoff notes

- Current additions: root `AGENTS.md`, `wiki/agent-guide.md`, and `tasks/README.md` plus focused task files.
- Task 09 (HTTP loopback), task 10 (repository tests), task 07 (atomic writes), and task 08 (release-load transaction) are complete; `AGENTS.md`, `wiki/agent-guide.md`, `wiki/architecture.md`, `wiki/changelog.md`, and `wiki/releases-schematics.md` already reflect loopback enforcement, and `wiki/commands.md` documents quoted release names. `AGENTS.md` and the changelog now describe atomic-only writes and the transactional release load.
- Finish the behavior-specific consistency pass after tasks 06 and 11 are complete.

### Handoff notes (task 13 final wiki consistency pass, 2026-12-29)

Completed after tasks 01–12 and 14 (all complete; 117 tests green; console-scope runtime smoke passed). Code was treated as the source of truth; no `src/` file was touched and no Gradle run was performed (docs-only).

Per-page verdicts:

- `wiki/README.md` — links all resolve; fixed the stale "remaining work item" task-index description; the closing sentence now points at the agent-guide verification status.
- `wiki/agent-guide.md` — links all resolve (incl. `../tasks/15-review-publish.md`); repository-map line for `tasks/` no longer says "remaining"; dense-export invariant aligned with the authoritative `AGENTS.md` statement (explicit record per position, exact vanilla air fill, separate quotas); new **Verification status** section: 117 unit tests green on clean build, console-scope runtime smoke passed (tasks 12/14), client-dependent behavior statically reviewed only and pending real-client verification; the three runtime gotchas (dirty-checkout refusal by design, workspace-dimension chunk force-loading, `build.snapshot` live-recapture drift) are recorded there.
- `wiki/architecture.md` — module list and storage layout verified against source; fixed the export filename in the layout (`<repo>-<revision>-<hash>.nbt`, was missing the hash); task-queue sentence no longer calls the work "remaining" (01–14 complete, 15 open); "Snapshots and security" now states sparse-vs-dense formats, air-state retention, entity UUID/boundary preflight, and player exclusion/relocation.
- `wiki/development.md` — dependency versions verified against `gradle.properties` (MC 26.3, Loader 0.20.1, Loom 1.20-SNAPSHOT, Fabric API 0.170.0+26.3, JGit 7.8.1.202611041320-r); kept the force-loading gotcha and the generic `/tmp/opencode/` smoke convention (no session-specific evidence paths live in permanent docs); added the no-client honesty note and the dirty-checkout and `build.snapshot`-drift gotchas.
- `wiki/commands.md` — full command tree compared against `Git4McCommands.register`: every literal, alias (`gui`/`menu`, `init`/`create`, `select`/`use`, `active`/`status`, `log`/`history`), required/optional argument, argument type (word vs quotable string vs greedy string vs block state vs integer port), permission level (root `LEVEL_GAMEMASTERS` = operator 2), and player-only leaf (`gui`/`menu`, bare `commit`/`release` prompts, `block`) now match; the release-name claim was grounded (the name argument is the only child of `release`, so alias-colliding names such as `create` parse as names); the checkout row documents the designed dirty-tree refusal; the stale "remaining implementation work" link text was fixed; a **Verification status** section distinguishes exactly what was runtime-verified at console scope from the player-only surface that is statically reviewed only — including that the two-argument `load-release`/`export-release` forms and bare `http enable` were not individually observed at runtime.
- `wiki/gui.md` — main-menu slot table verified against `Git4McGui.openMainMenu`/`openEmptyMainMenu`/`openWorkspace` (slots 10–24, empty-state items, GUI-only Teleport, direct Export current workspace); slot 21 command equivalents now include `export-release`; pagination detail added (45 entries per six-row page, prev/next at bottom-row ends, Back in slot 49); click rules expanded to match `GitChestMenu.clicked` (every click consumed, only pickup/button-0 activates, player-inventory clicks cancelled, quick-move disabled, resync on cancelled clicks) and `Git4McTextInput` (prompt closes the menu, answer consumed from chat, case-insensitive `cancel`, blank rejected, disconnect cancels via `Git4Mc` DISCONNECT wiring, permission re-checked per callback); **Verification status** section added (client-dependent parts statically reviewed only).
- `wiki/releases-schematics.md` — claims verified against `SnapshotStore`/`BuildSnapshot`/`SchematicExporter`/`Git4McService`/`SchematicHttpConfig` (exact `refs/tags/<name>` reads, dense path and 512 MiB/128 MiB quotas, palette/air-index pairing rule, hashed filenames, loopback enforcement, zero-size rejection); added the entity boundary/UUID-preflight/rider sentence and a short console-scope runtime-verification note.
- `wiki/changelog.md` — Unreleased rewritten to cover every behavior change since 0.1.0 with duplicates removed: exact-tag release export, initialization refusing non-empty regions (the `isRegionEmpty` exact-vanilla-air fix), sparse-vs-dense formats with quotas, air-state preservation, hashed export filenames, entity UUID/boundary safety and verified rider restore, atomic-only writes, transactional release load, loopback HTTP plus base delivery feature, quoted slash-containing release names, and the verification line (117 tests, console-scope smoke, client-dependent pending).
- `tasks/README.md` — task index now carries a Status column: 01–12 and 14 Complete, 13 Complete, 15 Open; added a note that client-dependent behavior remains pending real-client verification.
- `AGENTS.md` and root `README.md` — re-checked and already correct/reconciled (task 06/11 updates present); left unchanged.

Link integrity: every relative link in `wiki/`, `tasks/README.md`, `AGENTS.md`, and the root `README.md` was checked against the filesystem; no broken, missing, or anchor-stale links remain. Hygiene: English only; no generated files, secrets, or session-specific temporary paths in permanent docs (evidence directories such as the task 12/14 smoke paths stay in the task files only).

For task 15 (review/publish):

- The diff to review is the pre-existing uncommitted implementation plus the wiki/task documentation; HEAD was `b67f5fb` before this pass. Nothing was committed, pushed, stashed, checked out, or reverted by task 13.
- Task files intentionally keep `/tmp/opencode/...` evidence paths and console logs; permanent docs only carry the generic convention.
- The honest verification boundary to preserve in the published state: console scope runtime-verified; chest GUI clicks/pagination/Back, non-primary click consumption, chat prompts (incl. cancel/disconnect), `/git4mc block` beneath player, and teleport/player return statically reviewed only, pending real-client verification. Do not let review restate client-dependent behavior as runtime-verified.
