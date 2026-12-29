# Development setup

## Toolchain

- Minecraft Java Edition **26.3**
- Java **25** for source, target, and bytecode
- Fabric Loader **0.20.1**, Fabric API **0.170.0+26.3**, and Loom **1.20-SNAPSHOT**
- JGit **7.8.1.202611041320-r**, bundled explicitly in the mod jar

The JGit bundle excludes SLF4J because the Minecraft server supplies it. The separate bundle also works around Loom's `include` handling of JGit's timestamped version.

## Workspace-local build

The Git repository is `/workspace/git4mc`; the workspace JDK and Gradle cache are `/workspace/git4mc-tools/jdk25` and `/workspace/git4mc-tools/gradle-home`.

```bash
cd /workspace/git4mc
export JAVA_HOME=/workspace/git4mc-tools/jdk25
export PATH="$JAVA_HOME/bin:$PATH"
export GRADLE_USER_HOME=/workspace/git4mc-tools/gradle-home
./gradlew build
./gradlew test
```

Adjust `JAVA_HOME` if another Java 25 installation is used. For a clean final validation, run `./gradlew clean test jar`.

## Isolated runtime smoke

Runtime smoke tests run on a fresh isolated save, never on `/workspace/git4mc/run/world`:

1. Create a working directory under `/tmp/opencode/` (for example `git4mc-runtime.<suffix>`) and copy the project into it without `.git`.
2. In the copy's `run/` directory, write `eula.txt` (`eula=true`) and `server.properties` with a free `server-port` and `offline-mode=true`; leave `run/world` absent so the server generates it fresh.
3. Drive the server console through a FIFO: start `./gradlew runServer --no-daemon` with stdin connected to a named pipe, then write commands to the pipe and wait for expected markers in the console log. Preserve the console log, a timestamped command log, and the `data/git4mc/` file listing as evidence.
4. Verify persistence with a clean `stop`, a restart against the same save, and a before/after comparison of the `data/git4mc/` file set and repository state.
5. Confirm no stray server processes remain, and keep the evidence directory for the task handoff.

Workspace-region block checks under `execute in git4mc:workspace` are unreliable until the region chunks are force-loaded (`execute in git4mc:workspace run forceload add <min> <min> <max> <max>`).

No real Minecraft client exists in this environment, so the isolated smoke exercises the console-runnable command surface only. Client-dependent behavior (chest GUI clicks and pagination, chat prompts, `/git4mc block` placement, teleportation) can be statically reviewed but not runtime-verified here; see the [subagent guide](agent-guide.md) verification status.

Two runtime observations are expected behavior, not failures:

- A checkout whose live `build.snapshot` conflicts with the target revision is refused with `Checkout conflict with files: …`. This is the designed JGit dirty-checkout guard; commit or resolve the conflict first.
- `build.snapshot` is recaptured live on status, checkout, and capture, so its bytes may drift across restarts even when persistence is intact (the file set, repositories, refs, releases, and entities are identical before and after). Do not report snapshot-byte drift as a persistence failure.

## Subagent handoffs

Future coding agents should first read the root [`AGENTS.md`](../AGENTS.md), then [the subagent guide](agent-guide.md), and choose a focused work item from [the task index](../tasks/README.md). Record tests and remaining risks in that task file. Use a fresh isolated server save for runtime smoke tests; do not reuse the project's generated `run/world` directory.

Update the relevant wiki page when commands, GUI behavior, storage formats, or dependencies change. Distinguish verified behavior from intended or pending fixes.
