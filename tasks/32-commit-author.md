# 32 — Record and show the acting player as commit author

**Status:** Open (captured 2026-12-31) — source: GitHub issue #3 "Commit author".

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

- _To be filled by the implementing agent: what changed, tests run, remaining risk._