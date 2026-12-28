# Development setup

## Workspace locations

- Git repository: `/workspace/git4mc`
- Development SSH keys: `/workspace/git4mc-secrets`
- Local tools and JDK: `/workspace/git4mc-tools`
- GitHub remote: `git@github.com:SassoBullo/git4mc.git`

The development SSH key is a repository-specific deploy key. Never commit the private key or add it to this wiki.

## Toolchain

The Fabric 26.3 example mod currently uses Java 25, Fabric Loader 0.20.1, Loom 1.20-SNAPSHOT, and Fabric API 0.170.0+26.3. The Gradle wrapper is included in the repository.

## Build

From `/workspace/git4mc`, run:

```bash
/workspace/git4mc-tools/jdk25/bin/java -version
./gradlew build
```

If Java is not on `PATH`, set `JAVA_HOME=/workspace/git4mc-tools/jdk25` before running Gradle. Set `GRADLE_USER_HOME=/workspace/git4mc-tools/gradle-home` to keep downloaded Gradle dependencies in the workspace.

The initial scaffold build succeeds with these settings. JGit is bundled explicitly in the mod jar because Loom's `include` task does not accept JGit's timestamped version format. The `jgitBundle` configuration excludes SLF4J, which is supplied by the Minecraft server.

## Documentation workflow

Update the relevant wiki page whenever behavior, commands, storage formats, or dependencies change. Add a changelog entry for each implemented feature.
