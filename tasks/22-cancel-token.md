# 22 — `-` cancel token

**Status:** Complete (2026-12-29) — implemented and unit-tested; real-client verification remains.

## Goal

Make `-` the displayed cancellation token while retaining `cancel` as a hidden compatibility token, and resolve the existing release-notes use of `-`.

## Primary files

- `src/main/java/com/sassobullo/git4mc/Git4McTextInput.java`
- `src/main/java/com/sassobullo/git4mc/Git4McCommands.java`
- `src/main/java/com/sassobullo/git4mc/Git4McGui.java`
- Focused tests and `wiki/gui.md`/`wiki/commands.md` as appropriate.

## Work

- Change the prompt text to `Type your answer in chat, or '-' to cancel.` and accept both `-` and the existing case-insensitive `cancel` token.
- Update the blank-input message so it no longer contains the old/incomplete cancellation wording.
- Replace the release-notes "`-` for no notes" sentinel in both the command and GUI paths with a non-conflicting explicit token (recommended `none`), preserving releases with empty notes.
- Do not change unrelated prompt behavior or disconnect cleanup.

## Acceptance criteria

- `-` cancels a pending prompt; `cancel` still cancels; normal text is passed to the callback unchanged.
- No release-notes or other prompt uses `-` for a non-cancel value.
- A release can still be created with no notes using the replacement token, in both command and GUI flows.
- Focused tests or an explicitly recorded prompt smoke check pass; real-client chat verification remains separately tracked.

## Handoff notes

- **Status:** Implemented (2026-12-29); focused prompt-token tests pass and the full suite is green (139 tests, 0 failures/errors). Real-client chat verification remains separately tracked (same residual as tasks 20/21).
- **Dependency:** Built on top of the tasks 20/21 uncommitted state of `Git4McCommands.java`, `Git4McCommandsRootTest`/`Git4McCommandsAliasTest`, and the `wiki/commands.md` alias rows; none of that work was reverted or redone. Task 23 (which also edits `Git4McGui`) can proceed on this prompt behavior.
- **Implementation:**
  - `Git4McTextInput`: the prompt hint is now `Type your answer in chat, or '-' to cancel.` (new package-private `CANCEL_TOKEN = "-"` constant); cancellation accepts the exact `-` plus case-insensitive `cancel` through the new package-private `isCancelToken(String)` helper; the blank-answer rejection now reads `Please enter a non-empty answer or '-' to cancel.`; the class javadoc documents the displayed vs. hidden tokens. Disconnect cleanup (`cancel`/`clear`), vanilla passthrough without a pending prompt, and callback error handling are unchanged.
  - `Git4McCommands.promptForRelease` and `Git4McGui.promptRelease`: the release-notes prompt is now `Release notes ('none' for no notes)` and both paths resolve `notes.equalsIgnoreCase("none")` to empty notes (previously `notes.equals("-")`); releases with empty notes remain creatable and ordinary notes pass through unchanged. A grep over all prompt call sites confirmed no other prompt used `-` for a non-cancel value (the remaining prompts are repository name, commit message, checkout ref, release name, block state, and HTTP port). Unrelated prompt behavior, command aliases, and GUI navigation were not touched.
- **Docs:** `wiki/gui.md` (prompt paragraph + verification status) and `wiki/commands.md` (release row + verification status) now describe the `-` display token, the hidden case-insensitive `cancel` compatibility token, the blank-answer reminder naming `-`, and `none` (case-insensitive) for no notes in both flows.
- **Tests:**
  - New `Git4McTextInputTest` (7 tests): exact-token matrix for `isCancelToken` (near-misses like `--`, `cancelled`, `- cancel` stay ordinary input); hint line text; `-` cancels; `cancel`/`CANCEL`/`cAnCeL` still cancel; normal text (including an embedded `-`) reaches the callback byte-for-byte; a blank answer is rejected with the `-` reminder and the prompt stays pending (a later valid answer still completes it); chat without a pending prompt is left to vanilla. Drives the real `Git4McTextInput` state machine with a mocked `ServerPlayer` and real `PlayerChatMessage.unsigned` messages.
  - New `Git4McReleasePromptTest` (4 tests): the command flow (`/git4mc release` dispatcher → name prompt → notes prompt) creates an empty-notes release with `none`, preserves ordinary notes, and `-` cancels instead of becoming notes (no release created); the GUI flow invokes the private `Git4McGui.promptRelease` — the exact method the "Create release" menu action runs, since a chest click needs a real client — with case-insensitive `NONE`, verifies empty notes, and verifies the release list reopens. Menu `ItemStack` construction reuses the `BuildSnapshotTest.bindItemComponents` pattern (datapack component baking never runs in unit tests).
- **Verification commands:**
  ```bash
  export JAVA_HOME=/workspace/git4mc-tools/jdk25
  export PATH="$JAVA_HOME/bin:$PATH"
  export GRADLE_USER_HOME=/workspace/git4mc-tools/gradle-home
  cd /workspace/git4mc
  ./gradlew test --tests 'com.sassobullo.git4mc.Git4McTextInputTest' --tests 'com.sassobullo.git4mc.Git4McReleasePromptTest'  # 11 tests, 0 failures
  ./gradlew test                                                          # 139 tests, 0 failures/errors
  ```
- **Remaining risk:** `none` is now the no-notes sentinel, so a release whose intended notes are literally `none` (case-insensitive) cannot be expressed through the prompt — the same class of tradeoff as the old `-` sentinel, per the roadmap decision. Real-client chat verification (prompt rendering, chat consumption, cancel/disconnect behavior in-game) remains pending per the tasks 20/21 residual. No runtime smoke test was run against `run/world` (per AGENTS.md); the flows are covered at unit/dispatcher level instead.