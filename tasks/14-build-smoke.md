# 14 — Clean build and isolated smoke

**Status:** Complete (2026-12-29) — `./gradlew clean test jar` BUILD SUCCESSFUL (117 tests, 0 failures, 0 errors, 0 skipped); fresh isolated save under `/tmp/opencode/` passed the full console smoke, export/download byte comparison, and restart persistence; both server sessions shut down cleanly (exit 0) with no stray processes.

## Goal

Validate the final Java 25 artifact and a fresh server save after all functional tasks are complete.

## Primary files

- `build.gradle`
- `gradle.properties`
- `wiki/development.md`
- Isolated smoke directory under `/tmp/opencode/`, not the project's ignored `run/` directory.

## Work

- Run a clean Java 25 compile, full test suite, and jar build using the workspace toolchain.
- Start an isolated server with a new `run/world`; do not use `/workspace/git4mc/run/world` or the older smoke save.
- Exercise repository init/select, capture/commit, checkout, release load/export, schematic export, and HTTP download where enabled.
- Verify files land below the fresh save's `data/git4mc/` directory and survive a clean restart/shutdown.
- Distinguish non-fatal environment noise (service discovery timeouts or missing system Git config) from actual mod failures.

## Acceptance criteria

- `BUILD SUCCESSFUL` for the clean test/build run is recorded with the exact command.
- Fresh-save smoke covers export and download or explicitly records why a step could not be run.
- Server shutdown is clean and generated files remain ignored.

## Handoff notes

- Build command: set `JAVA_HOME=/workspace/git4mc-tools/jdk25`, prepend its `bin` to `PATH`, and set `GRADLE_USER_HOME=/workspace/git4mc-tools/gradle-home`.

### Handoff notes (task 14 clean build and isolated smoke, 2026-12-29)

- Clean build (exact command, with the required toolchain exports above): `./gradlew clean test jar` → **BUILD SUCCESSFUL**. Test XML totals across 12 result files: **tests=117 failures=0 errors=0 skipped=0**. Artifact: `build/libs/git4mc-0.1.0.jar`. `clean` was used only for this final validation.
- Isolated smoke: evidence directory `/tmp/opencode/git4mc-runtime.aQ9bnn` (path also in `/tmp/opencode/git4mc-runtime-latest-path`), preserved as evidence. It contains a project copy launched with `./gradlew runServer --no-daemon` (FIFO-driven console via `server.in`, `start-server.sh`, `send-cmd.sh`), a brand-new `run/world`, `run/eula.txt`, and `run/server.properties` with `server-port=25597`, offline mode. `/workspace/git4mc/run/world` and older smoke saves were never touched. Note: the server ran through Gradle `runServer` from the project copy, not by manually copying the built jar into `run/mods`.
- Commands exercised and observed: `git4mc help`, `repositories` (empty → `init smoke` → listed), `active`, `init beta` + `select smoke`/`select beta`, capture/commit (`foundation` `2606bc5cb603`, `upgrade` `16908981aba9`, `dirty-sync` `d8d3f851ab25`, `entities` `ee8d6a4cc202`), `log`, `release v1`/`ents`/`"release/1.0"`, `load-release v1`/`ents`/`"release/1.0"`, `checkout HEAD~1` (dirty-tree conflict is the designed guard; succeeded after committing), `checkout master`, `export-schematic` (default workspace, `smoke master`, `smoke`), `export-release v1` and quoted `export-release "release/1.0"` (sanitized filename `release_1.0`), `http enable 41080`/`status`/`disable`. Full command list with timestamps: `commands.log`.
- Export/download byte comparison: workspace export `2900217` bytes; curl download byte-identical (`cmp` clean); headers captured in `http-headers.txt` (`200`, `Content-disposition: attachment`, `Content-type: application/octet-stream`, correct `Content-length`, `X-content-type-options: nosniff`, `Cache-control: no-store`). Master and `release/1.0` exports at the same commit were byte-identical (same MD5), and the release HTTP download matched the on-disk file byte-for-byte. After `http disable`, curl was refused (connection failed) — listener stopped.
- Persistence: all persistent state lives under the fresh save's `data/git4mc/` (`repositories/`, `schematics/`, `.git4mc` layout). File sets before shutdown (`pre-restart-files.txt`) and after restart (`post-restart-files.txt`) were identical. After a clean restart, repositories, active selection (`smoke`), commit history, releases, disabled-HTTP config, schematics, the cow, and the zombie rider all survived; `select beta`/`select smoke` both worked.
- Persistence caveat (honest): the smoke `build.snapshot` MD5 differed across the restart (`6c7bc8d3…` → `96b83350…`). This is live recapture/drift of the working snapshot file, not a persistence failure — the file set, repositories, refs, releases, and entities were identical before/after. Beta stayed empty (`d41d8cd9…` empty snapshot).
- Noise vs failure: JGit's `/usr/bin/git config --system` probe exiting 128 (`/etc/gitconfig` missing) and `Can't keep up!` tick warnings during heavy operations are non-fatal environment noise; no mod failure followed either. Services-discovery warnings were the only known noise class and did not appear in the preserved session-1 log.
- Clean shutdown: both sessions exited `0` (`server.exit`); `stop` ran through the FIFO console; no stray Minecraft/server processes remained afterwards (checked via `/proc`; only the pre-existing Gradle daemon was visible).
- Generated files remain ignored: `/workspace/git4mc/.gitignore` covers `run/`, `.gradle/`, and `.git4mc/`, and `git status --short` in `/workspace/git4mc` shows only the pre-existing uncommitted implementation plus the task/wiki files — no generated content.
- No production files were edited in this phase (no genuine runtime bug found); no commit, push, stash, checkout, or revert was performed.
- Remaining risk: see task 12 — client-dependent GUI/chat/teleport behavior was not verified at runtime because no real Minecraft client exists in this environment.
