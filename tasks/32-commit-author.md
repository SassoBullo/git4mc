# 32 — Record and show the acting player as commit author

**Status:** Complete (2026-12-31) — source: GitHub issue #3 "Commit author".

## Source (GitHub issue #3)

> Tell who made the commit in the commit history

## Goal

Commit history should show who (which player) made each commit, not a single generic identity.

## Current behavior

- `SnapshotStore.identity(repository)` reads git config `user.name`/`user.email` and falls back to `"git4mc"` / `"git4mc@localhost"`. Unless git config is set, every commit gets the same generic author.
- `commitSnapshot(repo, message, data)` has no player parameter, so the acting player is not recorded.
- History display already prints `commit.author()` (`Git4McCommands.historyCommand`, `Git4McGui.openHistory`), but it is always the generic identity.

## Desired behavior

- When a player commits, record that player's name (and a stable identity/email) as the commit author/committer so history shows who made it.
- For console/non-player commits, keep a documented server identity.
- Do not rewrite existing commits; they keep their original author.

## Primary files

- `src/main/java/com/sassobullo/git4mc/repo/SnapshotStore.java` (`identity`, `commitSnapshot`, `PersonIdent`)
- `src/main/java/com/sassobullo/git4mc/Git4McService.java`
- `src/main/java/com/sassobullo/git4mc/Git4McCommands.java` (`commitRepository`, `promptForCommit`)
- `src/main/java/com/sassobullo/git4mc/Git4McGui.java` (`promptCommit`)
- `src/main/java/com/sassobullo/git4mc/repo/CommitInfo.java`
- `wiki/commands.md`, `wiki/gui.md`

## Work

- Thread the acting player's identity (name, plus a stable email such as `<uuid>@git4mc.local` or the player name) into `commitSnapshot` → `PersonIdent` author/committer.
- Define the console/non-player identity (keep the `git4mc` fallback or a configured server identity) and document it.
- Keep history/log and GUI display wired to `commit.author()` (already done) so the player name appears.
- Ensure existing commits are untouched (no history rewrite); only new commits record the player.
- Update the wiki.

## Acceptance criteria

- New commits record the acting player as author; `log`/history and the GUI history show that player.
- Console commits use a documented server identity.
- No existing commit is rewritten.
- Focused tests plus the full Gradle suite pass.

## Handoff notes

- **What changed:**
  - `SnapshotStore`: `commitSnapshot` gained a four-argument overload
    `commitSnapshot(repo, message, data, PersonIdent author)`; the explicit
    `author` becomes BOTH the commit author and committer. The original
    three-argument form now delegates with `null`, which selects the server
    identity exactly as before (git config `user.name`/`user.email` with the
    `git4mc`/`git4mc@localhost` fallback via `identity(repository)`). Only
    new commits are affected — no history rewrite anywhere in the path.
  - `RepoManager`: matching four-argument `commitSnapshot` overload; the
    three-argument form is unchanged.
  - `Git4McCommands`: new package-private static `playerIdentity(ServerPlayer)`
    builds the acting identity — display name (`player.getName().getString()`)
    plus a stable `<uuid>@git4mc.local` email. New private
    `actingIdentity(CommandSourceStack)` returns the player identity for a
    player source and `null` otherwise (reusing the existing `playerOf`
    check). `commitRepository` now takes the `PersonIdent` and passes it to
    `RepoManager.commitSnapshot`; the inline `commit <message>` handler passes
    `actingIdentity(c.getSource())` (player source → player identity; console
    and other non-player sources → `null` → server identity) and
    `promptForCommit` passes `playerIdentity(player)` (player-only flow).
    Task 31's `composeCommitMessage` flow is untouched — both call sites keep
    composing the message the same way and only gained the author argument.
  - `Git4McGui.promptCommit`: passes `Git4McCommands.playerIdentity(player)`
    (the GUI commit action is player-only, mirroring the command flow).
  - `Git4McService.commitActive(String)`: no callers; left on the
    three-argument form and its javadoc now documents that it records the
    server identity like a console commit. Annotated-tag taggers
    (`SnapshotStore` release flow) still use the server identity — release
    attribution was out of scope for this task.
- **Identity-format decision and rationale:** player author name is the
  in-game display name (what `log`/GUI history print); the email is
  `<uuid>@git4mc.local` rather than `<name>@git4mc.local` because the UUID
  is stable across renames, so a rename never splits a player's history into
  two identities (and two players with the same name never share an email).
  Console/non-player commits keep the documented server identity: git config
  `user.name`/`user.email` when configured, otherwise the existing
  `git4mc`/`git4mc@localhost` fallback — implemented as `null` author from
  the command layer so the single `identity(repository)` resolution in
  `SnapshotStore` stays the source of truth.
- **Tests:** `Git4McCommitPromptTest` (10 tests, was 7): the `commitSnapshot`
  mock/verifies moved to the four-argument signature, the mocked player got
  a `getName()` stub, and three new tests assert the identity handed to the
  commit layer — player inline commit (name + `<uuid>@git4mc.local`), console
  commit (`null` identity → server identity; console source stubbed with
  `isPlayer() == false` and the server-global active repository), and GUI
  commit (same player identity as the command flow). `SnapshotStoreTest`
  (new `commitSnapshotRecordsTheActingPlayerIdentityWithoutRewritingHistory`):
  store-level check against real JGit commits — the explicit identity lands
  as author AND committer (raw `RevCommit` check), `log()` shows the player
  name, an earlier console commit keeps its original author and id (no
  rewrite), and a `null` author matches the three-argument server identity.
- **Test results:** focused `Git4McCommitPromptTest` + `SnapshotStoreTest`
  pass; full `./gradlew test` — 28 suites, 237 tests, 0 failures, 0 errors,
  0 skipped (baseline was 233; +4 new tests).
- **Files touched:** `repo/SnapshotStore.java`, `repo/RepoManager.java`,
  `Git4McCommands.java`, `Git4McGui.java`, `Git4McService.java` (javadoc
  only), `Git4McCommitPromptTest.java`, `SnapshotStoreTest.java`,
  `wiki/commands.md`, `wiki/gui.md`, `tasks/README.md`, this file.
- **Remaining risk:** the player-identity path has never been runtime-verified
  against a real client (same standing limitation as the rest of the
  prompt/GUI surface); dispatcher/unit coverage only. The store-level test
  asserts the concrete `git4mc` fallback, which assumes no global git config
  in the test environment (true here; a developer machine with
  `~/.gitconfig user.name` set would fail that assertion — the fallback is
  config-dependent by design). `Git4McService.commitActive` and annotated-tag
  taggers still record the server identity; if release/tag attribution should
  follow the acting player later, thread `playerIdentity` through those flows
  the same way.