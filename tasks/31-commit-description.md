# 31 — Commit description / multi-line message

**Status:** Open (captured 2026-12-31) — source: GitHub issue #2 "Commit description".

## Source (GitHub issue #2)

> Non posso aggiungere una descrizione al commit

I cannot add a description to the commit.

## Goal

Allow a commit to carry a description (body) in addition to a short subject/message.

## Current behavior

- `commit [message...]` accepts one greedy-string message; bare `commit` prompts through `Git4McTextInput` with "Commit message for '<repo>'" — a single chat line.
- `Git4McGui.promptCommit` is likewise a single prompt.
- `SnapshotStore.requireCommitMessage` only requires a non-blank message.
- Git commits support a subject plus a blank-line-separated body, but the current UX exposes only one line.

## Desired behavior

- Let players add a multi-line description. `Git4McTextInput` is single-line, so follow the established sequential-prompt pattern already used for releases (name → notes): prompt for the subject, then an optional description (with a `none`/`-` sentinel for "no description"), and store the composed message (subject + blank line + body) through `commitSnapshot`.
- Keep the inline `commit <message>` form working (treated as subject-only) and document it.

## Primary files

- `src/main/java/com/sassobullo/git4mc/Git4McCommands.java` (`promptForCommit`, `commitRepository`)
- `src/main/java/com/sassobullo/git4mc/Git4McGui.java` (`promptCommit`)
- `src/main/java/com/sassobullo/git4mc/repo/SnapshotStore.java` (`commitSnapshot`, `requireCommitMessage`)
- `src/main/java/com/sassobullo/git4mc/Git4McTextInput.java`
- `wiki/commands.md`, `wiki/gui.md`

## Work

- Decide the description UX (recommend subject prompt → optional description prompt with a `none`/`-` sentinel, mirroring the release-notes flow).
- Compose the final message as subject + "\n\n" + description when a description is supplied.
- Keep inline `commit <message>` behavior (subject only) and document the split.
- Ensure `requireCommitMessage` still validates a non-blank subject.
- Update help text and the wiki.

## Acceptance criteria

- Players can add a multi-line description to a commit through the prompt flow.
- Inline `commit <message>` continues to work as subject-only.
- Commits with descriptions store subject and body correctly (the subject is what `log`/history shows on its first line).
- Focused tests plus the full Gradle suite pass.

## Handoff notes

- _To be filled by the implementing agent: what changed, tests run, remaining risk._