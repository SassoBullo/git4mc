package com.sassobullo.git4mc.repo;

/**
 * Unchecked exception raised when a repository cannot be accessed or a Git
 * operation fails.
 */
public class RepoException extends RuntimeException {
    private static final long serialVersionUID = 1L;

    public RepoException(String message) {
        super(message);
    }

    public RepoException(String message, Throwable cause) {
        super(message, cause);
    }

    public RepoException(Throwable cause) {
        super(cause);
    }
}
