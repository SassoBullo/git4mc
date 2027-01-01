# 45 — Add CLI commit descriptions with `|`

**Status:** Ready for review — implemented 2026-12-31; full-suite rerun and real-client verification pending (tasks 41/42).

## Source

> no commit description with cli

The user chose a delimiter-based CLI form rather than keeping descriptions prompt-only.

## Goal

Allow an inline CLI commit to supply both a subject and a description using the vertical-bar delimiter, while preserving existing subject-only commits and the bare commit prompt.

## Current behavior

- `Git4McCommands` registers `commit` with a greedy `message` argument and treats the entire inline value as the subject.
- The bare command prompts for a subject and optional description, then uses `composeCommitMessage` to compose `subject + "\n\n" + description`.
- There is no inline description syntax.

## Desired behavior

- Support the approved form `/git4mc commit <subject> | <description>`, for example `/git4mc commit "initial commit" | "first build"`, under both `/git4mc` and `/g4m`.
- Keep the existing inline subject-only form working and keep the bare subject/description prompt flow available until task 49 changes its input UI.
- Compose descriptions through the existing commit-message composition path so Git receives a blank-line-separated body and `log` continues to show the subject first.
- Use backslash escaping for literal pipes: `\|` represents a literal `|`; split only on unescaped `|` characters and document the resulting subject/description grammar, including whitespace and empty fields.
- Preserve repository routing, player/server identity handling, operator permission level 2, and validation of a non-blank subject.
- Explicitly define empty-description and literal-`none` behavior for the CLI without changing the separate release-notes `none` contract.

## Primary files

- `src/main/java/com/sassobullo/git4mc/Git4McCommands.java`
- `src/main/java/com/sassobullo/git4mc/repo/SnapshotStore.java` only if validation/composition requires it
- Command/prompt tests and `wiki/commands.md`

## Work

1. Inspect Brigadier's greedy-argument value and implement a parser that splits only on unescaped `|` delimiters and recognizes `\|` as a literal pipe, with documented error cases.
2. Reuse the existing subject/description composition rather than creating a second message format.
3. Add dispatcher tests for both roots, quoted/escaped delimiters, subject-only compatibility, empty descriptions, invalid input, permissions, and player/console routing.
4. Update in-game help and the commands wiki; coordinate command-tree edits with tasks 46 and 52.

## Acceptance criteria

- The documented `|` form creates a commit with the requested subject and body under both command roots.
- Existing subject-only inline commits and bare prompt commits still work.
- Delimiter-containing text has deterministic, documented behavior and malformed input does not commit anything.
- Focused tests and the full Gradle suite pass; real-client prompt behavior remains a separate verification item.

## Handoff notes

- Implemented 2026-12-31 (phase 2). `Git4McCommands` now parses the commit greedy argument through `InlineCommitMessage`/`parseInlineCommitMessage`/`unquoteSurrounding`: split on the first unescaped `|`; `\|` is a literal pipe; fields are trimmed; one layer of matching surrounding quotes is stripped; a blank description (or a literal `none` description) composes subject-only through the existing `composeCommitMessage`; a blank subject fails before committing. Both roots share the executor; the help line keeps the exact `/git4mc commit [message...] | log` form with the `|` grammar documented in the `Commit:` description paragraph.
- Evidence: `Git4McCommitPromptTest` (8 new inline-parser tests covering quoting, escaping, empty/`none` descriptions, blank subjects, subject-only compatibility) — class green on the 2026-12-31 rerun after the `g4mc`→`g4m` typo fix; the implementation-time full run (321 tests) had only that unrelated failure.
- Pending: full-suite rerun after reconciliation; `wiki/commands.md` grammar documentation deferred to the final documentation reconciliation (the file is edited concurrently by the task-48 agent); real-client prompt behavior remains task 41's.
- 2027-01-01 reconciliation: `wiki/commands.md` commit row now documents the `|` grammar (with the task-49 anvil subject prompt and chat description); the stale `composeCommitMessage` javadoc sentence ("the inline form bypasses the helper") was fixed — the inline form feeds this helper through `parseInlineCommitMessage`.
