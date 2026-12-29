package com.sassobullo.git4mc.repo;

import org.eclipse.jgit.api.Git;
import org.eclipse.jgit.lib.Constants;
import org.eclipse.jgit.lib.Repository;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.util.List;
import java.util.Objects;

/**
 * The file-system state which can be changed by a checkout.
 *
 * <p>A checkout can update the index and working tree before it fails to
 * update {@code HEAD}.  Keeping the original bytes (rather than resetting to
 * {@code HEAD}) is important because the working tree may already contain
 * uncommitted changes.  Lock files are included as well: a lock which existed
 * before the checkout must survive rollback, while a lock left behind by a
 * failed checkout must be removed.</p>
 */
final class CheckoutState {
    private final List<FileState> files;

    private CheckoutState(List<FileState> files) {
        this.files = List.copyOf(files);
    }

    /** Captures all files which a checkout may create, delete, or replace. */
    static CheckoutState capture(Git git) throws IOException {
        Objects.requireNonNull(git, "git");
        Repository repository = git.getRepository();
        Path gitDirectory = repository.getDirectory().toPath();
        Path workTree = repository.getWorkTree().toPath();
        return new CheckoutState(List.of(
                FileState.capture(gitDirectory.resolve(Constants.HEAD)),
                FileState.capture(gitDirectory.resolve("index")),
                FileState.capture(workTree.resolve(SnapshotStore.SNAPSHOT_FILE)),
                FileState.capture(gitDirectory.resolve(Constants.HEAD + ".lock")),
                FileState.capture(gitDirectory.resolve("index.lock"))));
    }

    /**
     * Restores every captured file, attempting all restorations even if one
     * fails.  The first failure is rethrown with any later failures suppressed
     * so {@link SnapshotStore#checkout(String, String)} can attach it to the
     * original checkout failure.
     */
    void restore(Git git) throws IOException {
        Objects.requireNonNull(git, "git");
        Throwable firstFailure = null;
        for (FileState file : files) {
            try {
                file.restore();
            } catch (IOException | RuntimeException | Error failure) {
                if (firstFailure == null) {
                    firstFailure = failure;
                } else if (firstFailure != failure) {
                    firstFailure.addSuppressed(failure);
                }
            }
        }
        if (firstFailure instanceof IOException failure) {
            throw failure;
        }
        if (firstFailure instanceof RuntimeException failure) {
            throw failure;
        }
        if (firstFailure instanceof Error failure) {
            throw failure;
        }
    }

    /** Exact existence and contents of one file at capture time. */
    private record FileState(Path path, byte[] contents, boolean exists) {
        static FileState capture(Path path) throws IOException {
            if (Files.exists(path)) {
                return new FileState(path, Files.readAllBytes(path), true);
            }
            return new FileState(path, null, false);
        }

        /**
         * Restores the captured bytes with a direct write. Unlike the
         * atomic-only replacement policy used for git4mc persistent state
         * files (task 07), this rollback path intentionally does not require
         * an atomic replace:
         *
         * <ul>
         *   <li>{@link CheckoutState#restore} always reports the first
         *       failure with later failures suppressed, so a rollback write
         *       can never masquerade as success — the risk the atomic-only
         *       policy exists to prevent.</li>
         *   <li>These files (HEAD, index, and JGit lock files) are managed by
         *       JGit's own lock-and-rename protocol, not by the temp-file plus
         *       atomic-move protocol used for git4mc state files.</li>
         *   <li>Rollback is best-effort recovery after an already-failed
         *       operation; requiring atomic-move support here could turn a
         *       recoverable failure into an unrecoverable one.</li>
         * </ul>
         *
         * Accepted residual risk: a write which fails partway through can
         * leave this file truncated. That failure is surfaced through the
         * suppressed-failure machinery rather than hidden.
         */
        void restore() throws IOException {
            if (exists) {
                Files.write(path, contents,
                        StandardOpenOption.CREATE,
                        StandardOpenOption.TRUNCATE_EXISTING,
                        StandardOpenOption.WRITE);
            } else {
                Files.deleteIfExists(path);
            }
        }
    }
}
