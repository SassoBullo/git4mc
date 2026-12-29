package com.sassobullo.git4mc.repo;

import java.time.Instant;
import java.util.Objects;

/** Immutable information about a commit in a managed repository. */
public record CommitInfo(String id, String message, String author, Instant timestamp) {
    public CommitInfo {
        Objects.requireNonNull(id, "id");
        Objects.requireNonNull(message, "message");
        Objects.requireNonNull(author, "author");
        Objects.requireNonNull(timestamp, "timestamp");
    }

    public String hash() {
        return id;
    }

    public String commitId() {
        return id;
    }

    public String getId() {
        return id;
    }

    public String getHash() {
        return id;
    }

    public String getCommitId() {
        return id;
    }

    public String getMessage() {
        return message;
    }

    public String getAuthor() {
        return author;
    }

    public Instant getTimestamp() {
        return timestamp;
    }

    public Instant time() {
        return timestamp;
    }
}
