package com.sassobullo.git4mc.repo;

import java.nio.file.Path;
import java.util.Objects;

/** Immutable description of a repository managed by {@link RepoManager}. */
public record RepoInfo(String name, Path directory) {
    public RepoInfo {
        Objects.requireNonNull(name, "name");
        Objects.requireNonNull(directory, "directory");
    }

    /** Alias for callers that prefer to call the directory a path. */
    public Path path() {
        return directory;
    }

    public String getName() {
        return name;
    }

    public Path getDirectory() {
        return directory;
    }

    public Path getPath() {
        return directory;
    }
}
