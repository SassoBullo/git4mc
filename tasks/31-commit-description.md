# 31 — Commit description / multi-line message

**Status:** Complete (2026-12-31) — source: GitHub issue #2 "Commit description".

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

- **What changed:**
  - `Git4McCommands.promptForCommit`: now mirrors the release flow
    (`promptForRelease`) — prompt for the subject ("Commit message for
    '<repo>'", unchanged), then a second prompt "Commit description
    ('none' for no description)". The composed message goes through the
    existing `commitRepository` → `SnapshotStore.commitSnapshot` path
    unchanged.
  - `Git4McCommands.composeCommitMessage(subject, description)` (new,
    package-private static): returns `subject` when the description is
    `null` or `none` (case-insensitive), otherwise
    `subject + "\n\n" + description`. Shared by the command and GUI flows so
    they cannot drift apart.
  - `Git4McGui.promptCommit`: same two-step flow, composing via
    `Git4McCommands.composeCommitMessage`; success message and workspace
    reopen unchanged. Main-menu slot 16 lore updated to "Enter a commit
    subject and optional description in chat".
  - Inline `commit <message>`: behavior untouched (greedy-string argument is
    the subject only; no description prompt). Verified at dispatcher level
    including Brigadier whitespace behavior (single separator space consumed,
    rest verbatim).
  - `SnapshotStore`: no functional change. `commitSnapshot` already accepts
    multi-line messages (JGit `setMessage`), and `requireCommitMessage`
    still rejects null/blank messages; since `Git4McTextInput` rejects blank
    answers, the subject is guaranteed non-blank and stays the first line
    (what `log` shows). Only a javadoc note was added.
  - Help text (`Git4McCommands.sendHelp`): added a dark-gray line documenting
    the bare-commit prompt flow and the subject-only inline form. The
    existing `/git4mc commit [message...] | log` line is unchanged (the
    alias test asserts on it).
- **Sentinel/cancel decision and rationale:** the description prompt uses
  `none` (case-insensitive) for "no description", exactly like the
  release-notes prompt. `-`/`cancel` at the description prompt aborts the
  WHOLE commit — the already-entered subject is discarded and nothing is
  committed — because `Git4McTextInput` consumes cancel tokens itself and
  has no way to return to a previous prompt; this matches the release flow
  (cancel at notes aborts release creation). The user must re-run `commit`
  to try again. `-` never reaches `composeCommitMessage`. Documented in
  `wiki/commands.md`, `wiki/gui.md`, and the in-game help note.
- **Tests:** new `Git4McCommitPromptTest` (7 tests) drives the real
  dispatcher + real `Git4McTextInput` state machine (command flow) and the
  real private `Git4McGui.promptCommit` (GUI flow) against a mocked
  service/workspace/repo layer injected into the command service map
  (workspace capture needs a real world, so the commit itself is mocked at
  the `commitSnapshot` boundary where the composed message is asserted).
  Coverage: composition with a description; `none`/`NONE` subject-only;
  cancel at the description prompt aborts without capture/commit; inline
  form subject-only with no prompt; GUI composition and GUI `none`; direct
  `composeCommitMessage` unit checks.
- **Test results:** focused `Git4McCommitPromptTest` 7/7 pass; full
  `./gradlew test` — 28 suites, 233 tests, 0 failures, 0 errors, 0 skipped
  (baseline was 27 suites / 226 tests).
- **Files touched:** `Git4McCommands.java`, `Git4McGui.java`,
  `SnapshotStore.java` (javadoc only), new
  `src/test/java/com/sassobullo/git4mc/Git4McCommitPromptTest.java`,
  `wiki/commands.md`, `wiki/gui.md`, `tasks/README.md`, this file.
- **For task 32 (commit author):** the commit-message composition now lives
  in `Git4McCommands.composeCommitMessage` (pure static, no service
  dependency) and is called from both prompt flows just before
  `commitRepository`/`commitSnapshot`. If author support changes
  `commitSnapshot`'s signature or the `commitRepository` helper, both call
  sites (`Git4McCommands.promptForCommit`/`commitRepository`,
  `Git4McGui.promptCommit`) need the same treatment. `Git4McCommitPromptTest`
  mocks `RepoManager.commitSnapshot(repo, message, data)` with `any()`
  matchers and injects a mocked `Git4McService` into the private
  `Git4McCommands.SERVICES` map via reflection — a signature change will
  require updating that stub. Note `CommitInfo` already carries an `author`
  field (currently the configured git identity via
  `SnapshotStore.identity`).
- **Remaining risk:** the player-only prompt flow has never been
  runtime-verified against a real client (same standing limitation as the
  rest of the chat-prompt surface); the two-step flow is verified at
  dispatcher/unit level only. A description containing a line that looks
  like a sentinel is stored verbatim (only an exact `none` answer is the
  sentinel), matching the release-notes behavior.