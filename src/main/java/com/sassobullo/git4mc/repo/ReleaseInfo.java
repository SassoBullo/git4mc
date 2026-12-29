package com.sassobullo.git4mc.repo;

import java.util.Objects;

/**
 * Immutable information about a release. Releases are represented by Git tags;
 * {@code message} contains the annotated tag message (the release notes).
 */
public record ReleaseInfo(String name, String message, String commitId) {
    public ReleaseInfo {
        Objects.requireNonNull(name, "name");
        Objects.requireNonNull(message, "message");
        Objects.requireNonNull(commitId, "commitId");
    }

    public String releaseName() {
        return name;
    }

    public String tag() {
        return name;
    }

    public String tagName() {
        return name;
    }

    public String notes() {
        return message;
    }

    public String getName() {
        return name;
    }

    public String getReleaseName() {
        return name;
    }

    public String getMessage() {
        return message;
    }

    public String getNotes() {
        return message;
    }

    public String getCommitId() {
        return commitId;
    }

    public String commitId() {
        return commitId;
    }
}
