package com.sassobullo.git4mc.repo;

import org.eclipse.jgit.api.Git;
import org.eclipse.jgit.api.errors.GitAPIException;
import org.eclipse.jgit.lib.PersonIdent;

import java.io.IOException;
import java.nio.file.DirectoryStream;
import java.nio.file.FileVisitResult;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.SimpleFileVisitor;
import java.nio.file.attribute.BasicFileAttributes;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Objects;
import java.util.Optional;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ConcurrentMap;
import java.util.function.Consumer;
import java.util.regex.Pattern;

/**
 * Creates and opens the repositories stored below a server-save directory.
 *
 * <p>A repository named {@code example} is stored in {@code root/example}; its
 * Git directory is therefore {@code root/example/.git}. No process-wide Git
 * installation is needed. All methods which access the file system are
 * synchronized on a lock shared by managers using the same root, which also
 * makes a {@link SnapshotStore} safe to use from several server threads.</p>
 */
public final class RepoManager {
    /** Name of the file containing a repository's build snapshot. */
    public static final String SNAPSHOT_FILE_NAME = "build.snapshot";

    private static final Pattern SAFE_NAME = Pattern.compile("[A-Za-z0-9._-]+");
    private static final ConcurrentMap<Path, Object> ROOT_LOCKS = new ConcurrentHashMap<>();

    private final Path root;
    private final Object mutex;
    private final SnapshotStore snapshotStore;

    /**
     * Creates a manager and ensures that {@code root} exists.
     *
     * @throws RepoException if the root cannot be created or is not a directory
     */
    public RepoManager(Path root) {
        Objects.requireNonNull(root, "root");
        this.root = root.toAbsolutePath().normalize();
        try {
            Files.createDirectories(this.root);
        } catch (IOException e) {
            throw new RepoException("Could not create repository root " + this.root, e);
        }
        if (!Files.isDirectory(this.root)) {
            throw new RepoException("Repository root is not a directory: " + this.root);
        }
        this.mutex = ROOT_LOCKS.computeIfAbsent(this.root, ignored -> new Object());
        this.snapshotStore = new SnapshotStore(this);
    }

    public Path root() {
        return root;
    }

    public Path getRoot() {
        return root;
    }

    /** Returns the snapshot facade associated with this manager. */
    public SnapshotStore snapshotStore() {
        return snapshotStore;
    }

    /** Alias for {@link #snapshotStore()}. */
    public SnapshotStore snapshots() {
        return snapshotStore;
    }

    /** JavaBean-style alias for {@link #snapshotStore()}. */
    public SnapshotStore getSnapshotStore() {
        return snapshotStore;
    }

    /**
     * Validates and returns a repository name.
     *
     * <p>Names are deliberately restricted to one safe path component. In
     * particular, path separators, blank names, and dot-prefixed names are not
     * accepted. This excludes the special {@code .} and {@code ..} components
     * as well as reserved names such as {@code .git}.</p>
     *
     * @throws IllegalArgumentException if the name is unsafe
     */
    public static String validateRepositoryName(String name) {
        if (name == null || name.isBlank()) {
            throw new IllegalArgumentException("Repository name must not be null or blank");
        }
        if (name.startsWith(".")) {
            throw new IllegalArgumentException("Repository name must not start with '.'");
        }
        if (name.indexOf('/') >= 0 || name.indexOf('\\') >= 0) {
            throw new IllegalArgumentException("Repository name must be a single path component");
        }
        if (!SAFE_NAME.matcher(name).matches()) {
            throw new IllegalArgumentException(
                    "Repository name may contain only letters, digits, '.', '_' and '-'");
        }
        return name;
    }

    /** Returns whether {@code name} is a safe repository name. */
    public static boolean isValidRepositoryName(String name) {
        try {
            validateRepositoryName(name);
            return true;
        } catch (IllegalArgumentException e) {
            return false;
        }
    }

    /**
     * Returns the directory for a repository name without requiring that the
     * repository has already been created.
     */
    public Path repositoryDirectory(String name) {
        String validName = validateRepositoryName(name);
        Path directory = root.resolve(validName).normalize();
        // The validation above makes this check redundant, but keep the
        // invariant explicit so future name changes cannot introduce traversal.
        if (!directory.getParent().equals(root)) {
            throw new IllegalArgumentException("Repository name escapes the repository root");
        }
        return directory;
    }

    /** Lists initialized repositories in deterministic name order. */
    public List<RepoInfo> listRepositories() {
        synchronized (mutex) {
            List<RepoInfo> repositories = new ArrayList<>();
            try (DirectoryStream<Path> entries = Files.newDirectoryStream(root)) {
                for (Path entry : entries) {
                    String name = entry.getFileName().toString();
                    if (!isValidRepositoryName(name)
                            || !Files.isDirectory(entry)
                            || !Files.exists(entry.resolve(".git"))) {
                        continue;
                    }
                    repositories.add(new RepoInfo(name, entry));
                }
            } catch (IOException e) {
                throw new RepoException("Could not list repositories below " + root, e);
            }
            repositories.sort(Comparator.comparing(RepoInfo::name));
            return List.copyOf(repositories);
        }
    }

    /**
     * Initializes a repository and creates an empty {@code build.snapshot} if
     * one does not already exist. Calling this for an existing repository is
     * idempotent and does not truncate its snapshot.
     */
    public RepoInfo createRepository(String name) {
        String validName = validateRepositoryName(name);
        synchronized (mutex) {
            Path directory = repositoryDirectory(validName);
            try {
                if (Files.exists(directory) && !Files.isDirectory(directory)) {
                    throw new RepoException("Repository path is not a directory: " + directory);
                }
                Files.createDirectories(directory);
                if (Files.exists(directory.resolve(".git"))) {
                    // Opening an existing repository both verifies it and
                    // ensures that no Git resource is left open.
                    try (Git ignored = Git.open(directory.toFile())) {
                        // The try-with-resources block is the resource scope.
                    }
                } else {
                    try (Git ignored = Git.init().setDirectory(directory.toFile()).call()) {
                        // Initialization is complete when the command returns.
                    }
                }
                ensureSnapshotFile(directory);
                return new RepoInfo(validName, directory);
            } catch (GitAPIException | IOException e) {
                throw new RepoException("Could not create repository '" + validName + "'", e);
            } catch (RepoException e) {
                throw e;
            } catch (RuntimeException e) {
                throw new RepoException("Could not create repository '" + validName + "'", e);
            }
        }
    }

    /**
     * Task 38 (GitHub issue #10): permanently deletes a repository's
     * directory — its Git data (including history, refs, and releases), its
     * working-tree {@code build.snapshot}, and every other file below
     * {@code root/<name>} — recursively and irreversibly.  The caller is
     * responsible for the confirmation and safety checks a delete needs
     * (operator permission, explicit confirmation, players relocated or
     * blocked); this method only removes the repository directory.  Deleting
     * a repository which does not exist — or whose directory holds no Git
     * data — fails explicitly and changes nothing.
     *
     * @throws RepoException if the repository does not exist or the deletion
     *         fails partway (the directory may then be partially removed;
     *         the failure propagates so the caller reports it)
     */
    public void deleteRepository(String name) {
        String validName = validateRepositoryName(name);
        synchronized (mutex) {
            Path directory = repositoryDirectory(validName);
            if (!Files.isDirectory(directory) || !Files.exists(directory.resolve(".git"))) {
                throw new RepoException("Repository does not exist: " + validName);
            }
            try {
                deleteDirectoryRecursively(directory);
            } catch (IOException e) {
                throw new RepoException("Could not delete repository '" + validName + "'", e);
            }
        }
    }

    /**
     * Deletes a directory tree bottom-up.  Symlinks are never followed
     * (the default {@link java.nio.file.FileVisitOption} set), so a link
     * inside a repository is removed as a link and its target survives.
     */
    private static void deleteDirectoryRecursively(Path directory) throws IOException {
        Files.walkFileTree(directory, new SimpleFileVisitor<>() {
            @Override
            public FileVisitResult visitFile(Path file, BasicFileAttributes attrs)
                    throws IOException {
                Files.delete(file);
                return FileVisitResult.CONTINUE;
            }

            @Override
            public FileVisitResult postVisitDirectory(Path dir, IOException exc)
                    throws IOException {
                if (exc != null) {
                    throw exc;
                }
                Files.delete(dir);
                return FileVisitResult.CONTINUE;
            }
        });
    }

    /** Opens and verifies a repository, returning its immutable description. */
    public RepoInfo openRepository(String name) {
        String validName = validateRepositoryName(name);
        synchronized (mutex) {
            Path directory = repositoryDirectory(validName);
            ensureRepositoryExists(validName, directory);
            try (Git ignored = Git.open(directory.toFile())) {
                return new RepoInfo(validName, directory);
            } catch (IOException e) {
                throw new RepoException("Could not open repository '" + validName + "'", e);
            } catch (RepoException e) {
                throw e;
            } catch (RuntimeException e) {
                throw new RepoException("Could not open repository '" + validName + "'", e);
            }
        }
    }

    private static void ensureSnapshotFile(Path directory) throws IOException {
        Path snapshot = directory.resolve(SNAPSHOT_FILE_NAME);
        if (Files.exists(snapshot)) {
            if (!Files.isRegularFile(snapshot)) {
                throw new RepoException("Snapshot path is not a regular file: " + snapshot);
            }
            return;
        }
        Files.createFile(snapshot);
    }

    /** Package-private existence check used by {@link SnapshotStore}. */
    void ensureRepositoryExists(String name, Path directory) {
        if (!Files.isDirectory(directory) || !Files.exists(directory.resolve(".git"))) {
            throw new RepoException("Repository does not exist: " + name);
        }
    }

    /** Package-private shared lock used by {@link SnapshotStore}. */
    Object mutex() {
        return mutex;
    }

    // Snapshot operations are also available directly on the manager. This is
    // convenient for callers that do not need to retain a separate facade.
    public Path writeSnapshot(String repo, byte[] data) {
        return snapshotStore.writeSnapshot(repo, data);
    }

    public byte[] readSnapshot(String repo, String ref) {
        return snapshotStore.readSnapshot(repo, ref);
    }

    public byte[] readReleaseSnapshot(String repo, String releaseName) {
        return snapshotStore.readReleaseSnapshot(repo, releaseName);
    }

    public CommitInfo commitSnapshot(String repo, String message, byte[] data) {
        return snapshotStore.commitSnapshot(repo, message, data);
    }

    /**
     * Task 32: commits with an explicit acting identity (author and
     * committer). A {@code null} author records the server identity, exactly
     * like the three-argument form.
     */
    public CommitInfo commitSnapshot(String repo, String message, byte[] data, PersonIdent author) {
        return snapshotStore.commitSnapshot(repo, message, data, author);
    }

    public CommitInfo checkout(String repo, String ref) {
        return snapshotStore.checkout(repo, ref);
    }

    public CommitInfo checkout(String repo, String ref, Consumer<byte[]> postCheckout) {
        return snapshotStore.checkout(repo, ref, postCheckout);
    }

    public StatusInfo status(String repo) {
        return snapshotStore.status(repo);
    }

    public List<CommitInfo> log(String repo) {
        return snapshotStore.log(repo);
    }

    /** Task 34: the current HEAD commit, empty for a commit-less repository. */
    public Optional<CommitInfo> headCommit(String repo) {
        return snapshotStore.headCommit(repo);
    }

    public ReleaseInfo createRelease(String repo, String releaseName, String message) {
        return snapshotStore.createRelease(repo, releaseName, message);
    }

    public List<ReleaseInfo> listReleases(String repo) {
        return snapshotStore.listReleases(repo);
    }
}
