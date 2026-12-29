# 16 — Singleplayer loader compatibility

**Status:** Complete (2026-12-29) — the Fabric metadata environment is now `*`, version 0.1.1 builds cleanly with 117 tests and 0 failures, and the packaged jar metadata was verified. Real-client singleplayer behavior remains for the user to exercise after replacing the local jar.

## Goal

Make the server-side mod load on Minecraft's integrated singleplayer server without changing its server-side feature boundaries, then prepare the 0.1.1 release.

## Primary files

- `gradle.properties`
- `src/main/resources/fabric.mod.json`
- `wiki/architecture.md`
- `wiki/agent-guide.md`
- `wiki/changelog.md`
- `tasks/README.md`

## Work

- Diagnose why `/git4mc` was absent from a real singleplayer launch.
- Change only the Fabric loader-side metadata so the physical client initializes the mod; retain server-side command, GUI, workspace, repository, release, and export logic.
- Bump the artifact version to 0.1.1 and document the packaging rule.
- Run the full clean Java 25 test/build and verify the generated jar.

## Acceptance criteria

- The Fabric log initializes `git4mc` in a physical client/integrated server rather than silently skipping it.
- The source metadata and packaged `fabric.mod.json` use `"environment": "*"`.
- The version is 0.1.1 and the clean build is green.
- Documentation and the task queue record the fix and its verification boundary.

## Handoff notes

### Handoff notes (task 16 singleplayer loader compatibility, 2026-12-29)

- User-reported evidence: `/workspace/logs.txt` showed Prism listing `git4mc-0.1.0` as present, while Fabric's `Loading 285 mods` list omitted it and no `git4mc initialized` or service-started line appeared. The launch used `KnotClient` with the jar's former `"environment": "server"` value, so Loader discovered the file but did not initialize it in singleplayer.
- Change: `fabric.mod.json` now uses `"environment": "*"`. This is loader-side packaging only; no client-only entrypoint, rendering, input, or network code was added. Dedicated-server behavior and the server-side feature boundary are unchanged.
- Version: `gradle.properties` changed from 0.1.0 to 0.1.1.
- Documentation: architecture, agent guide, changelog, and task index record the universal loader environment and the reason a server-only value breaks integrated singleplayer.
- Clean build with `JAVA_HOME=/workspace/git4mc-tools/jdk25`, its `bin` prepended to `PATH`, and `GRADLE_USER_HOME=/workspace/git4mc-tools/gradle-home`: `./gradlew clean test jar` → **BUILD SUCCESSFUL**. Test XML totals: **117 tests, 0 failures, 0 errors, 0 skipped**.
- Artifact: `build/libs/git4mc-0.1.1.jar`, 4,009,979 bytes, SHA-256 `ecfd7b78ca16e1a7adf58787a1ef1b2c165298ac6df058f372ec51b61319997c`. The packaged `fabric.mod.json` was extracted and verified as id `git4mc`, version `0.1.1`, environment `*`, with the existing Minecraft 26.3 / Java 25 / Fabric Loader 0.20.1 dependencies.
- The commit SHA cannot be recorded inside its own commit; report the resulting commit, pushed branch, and tag in the publishing response.
- Remaining risk: this workspace has no real Minecraft client. The metadata/build fix is verified, but chest clicks, chat prompts, block placement, teleportation, and integrated-server runtime behavior still require the user's singleplayer run.