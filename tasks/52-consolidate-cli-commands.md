# 52 — Consolidate duplicate CLI commands

**Status:** Ready for review — implemented 2026-12-31; full-suite rerun pending (tasks 41/42).

## Source

> in the cli (chat commands) there are multiple commands that do the same thing

The user chose canonical names `init`, `select`, `repositories`, and `active`, and clarified that `repositories`—not `repos`—is canonical.

## Goal

Remove duplicate command literals while preserving one canonical command for each operation and keeping `/g4m` a complete alias of `/git4mc`.

## Current behavior

- `repositories` and `repos` both list repositories.
- `init` and `create` both initialize a repository.
- `select` and `use` both select a repository.
- `active` and `status` both report status.
- Earlier tasks already removed `history` and `menu`; the bare root and `gui` also have intentionally different console/player behavior and should not be conflated with these aliases.

## Desired behavior

- Keep `init`, `select`, `repositories`, and `active` as the canonical names.
- Remove `create`, `use`, `repos`, and `status` as command literals, including their visible help and suggestions, rather than leaving duplicate user-facing commands.
- Preserve `/g4m` as the complete alias with exactly the same canonical subcommands, permissions, suggestions, and behavior as `/git4mc`.
- Preserve intentional distinct forms such as `load-release <name>` versus `load-release <repo> <name>`, `http status` (a different operation), and bare-root versus `gui` behavior.
- Coordinate with task 45's commit syntax and task 46's `ignore` → `gitignore` rename because both edit the same command tree.

## Primary files

- `src/main/java/com/sassobullo/git4mc/Git4McCommands.java`
- `src/test/java/com/sassobullo/git4mc/Git4McCommandsAliasTest.java` and related command tests
- `wiki/commands.md`, `wiki/agent-guide.md`, and the next changelog entry when prepared

## Work

1. Audit the complete command tree for any additional true duplicates without removing intentional overloads or the required root alias.
2. Remove the four duplicate literals and update help, suggestions, and tests for both roots.
3. Reconcile edits with tasks 45 and 46 before running the full suite.
4. Document removed commands as a breaking change in the next unreleased changelog section; do not alter published release sections.

## Acceptance criteria

- Canonical commands work under both roots and removed aliases no longer parse or appear in suggestions/help.
- `/g4m` remains a complete alias and all operator/routing behavior is unchanged.
- No intentional overload or console/player behavior is accidentally removed.
- Focused tests and the full Gradle suite pass.

## Handoff notes

- Implemented 2026-12-31 (phase 2). Removed the `create`, `use`, `repos`, and `status` literals (tree, help, suggestions) under both roots; canonical names are `init`, `select`, `repositories`, `active`; help lines canonicalized (`select <repo> | repositories | active`, `select teleports only you`). `/g4m` remains a complete alias through the shared tree builder. Intentional distinct forms preserved: `load-release <name>` vs `load-release <repo> <name>`, `http status`, bare-root vs `gui` behavior.
- Evidence: `Git4McCommandsAliasTest` (dropped the `repos` assertion; new `duplicateAliasesAreRemovedFromBothRoots`), `Git4McStatusWordingTest` (`status`→`active`), `Git4McPlayerRoutingTest` (`use`→`select`; 4 tests green in the 2026-12-31 focused re-run). Note: the implementation-time full run (321 tests) had exactly one failure — a test typo `g4mc` instead of the `g4m` alias — fixed on 2026-12-31 with `Git4McCommitPromptTest` re-run green; the full-suite rerun is pending.
- Pending: full-suite rerun after reconciliation; the breaking-change changelog entry and `wiki/commands.md`/`wiki/agent-guide.md` updates are deferred to the task-42 documentation reconciliation (published sections stay untouched).
- 2027-01-01 reconciliation: the `wiki/commands.md` canonical-name pass was applied — the duplicate-alias sentences on the `init`/`repositories`/`select`/`active` rows replaced with task-52 notes, the `release` row's stale `create` example updated to a current literal, the resolution section's `select`/`use` wording fixed, and the verification paragraph notes the removed duplicates. `wiki/agent-guide.md` and the changelog entry remain deferred to the final pass.
