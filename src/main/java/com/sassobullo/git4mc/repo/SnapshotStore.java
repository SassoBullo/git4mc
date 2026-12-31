package com.sassobullo.git4mc.repo;

import org.eclipse.jgit.api.Git;
import org.eclipse.jgit.api.Status;
import org.eclipse.jgit.api.errors.GitAPIException;
import org.eclipse.jgit.api.errors.NoHeadException;
import org.eclipse.jgit.lib.Constants;
import org.eclipse.jgit.lib.ObjectId;
import org.eclipse.jgit.lib.ObjectLoader;
import org.eclipse.jgit.lib.PersonIdent;
import org.eclipse.jgit.lib.Ref;
import org.eclipse.jgit.lib.Repository;
import org.eclipse.jgit.revwalk.RevCommit;
import org.eclipse.jgit.revwalk.RevObject;
import org.eclipse.jgit.revwalk.RevTag;
import org.eclipse.jgit.revwalk.RevTree;
import org.eclipse.jgit.revwalk.RevWalk;
import org.eclipse.jgit.treewalk.TreeWalk;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashSet;
import java.util.List;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.function.Consumer;

/**
 * JGit-backed operations for the {@code build.snapshot} file in managed
 * repositories.
 *
 * <p>Reads through {@link #readSnapshot(String, String)} always resolve the
 * requested revision and read the blob from that revision's tree. They never
 * fall back to the current working file, which is important when reading an
 * older commit or a release tag. Checkout callbacks instead receive the actual
 * post-checkout working-tree bytes.</p>
 */
public final class SnapshotStore {
    public static final String SNAPSHOT_FILE = RepoManager.SNAPSHOT_FILE_NAME;
    public static final String SNAPSHOT_FILE_NAME = SNAPSHOT_FILE;

    private final RepoManager manager;

    public SnapshotStore(RepoManager manager) {
        this.manager = Objects.requireNonNull(manager, "manager");
    }

    public SnapshotStore(Path root) {
        this(new RepoManager(root));
    }

    public RepoManager manager() {
        return manager;
    }

    public RepoManager getManager() {
        return manager;
    }

    /**
     * Writes the working-tree snapshot without creating a commit.
     *
     * @return the path of the written working-tree file
     */
    public Path writeSnapshot(String repo, byte[] data) {
        Objects.requireNonNull(data, "data");
        return withGit(repo, git -> writeSnapshotFile(workTree(git), data));
    }

    /**
     * Reads the exact current bytes of the working-tree {@code build.snapshot}
     * file without resolving any revision. Transactional callers use this to
     * capture the pre-operation state before replacing it, so a failed
     * restoration can write the previous bytes back. A missing or unreadable
     * file fails as a {@link RepoException}, which lets callers abort before
     * mutating the world or the file.
     */
    public byte[] readWorkingSnapshot(String repo) {
        return withGit(repo, git -> Files.readAllBytes(workTree(git).resolve(SNAPSHOT_FILE)));
    }

    /**
     * Reads {@code build.snapshot} from the commit or tree identified by
     * {@code ref}. Commit ids, branch names, lightweight tags, annotated tags,
     * and normal JGit revision expressions are supported. For a short name
     * shared by a branch and a tag, the branch is selected.
     */
    public byte[] readSnapshot(String repo, String ref) {
        String validRef = requireRef(ref);
        return withGit(repo, git -> {
            Repository repository = git.getRepository();
            ObjectId resolved = repository.resolve(preferBranch(repository, validRef));
            if (resolved == null) {
                throw new RepoException(
                        "Reference '" + validRef + "' does not exist in repository '" + repo + "'");
            }

            try (RevWalk walk = new RevWalk(repository)) {
                RevObject object = peelTags(walk, resolved);
                RevTree tree;
                if (object instanceof RevCommit commit) {
                    tree = walk.parseCommit(commit).getTree();
                } else if (object instanceof RevTree revTree) {
                    tree = revTree;
                } else {
                    throw new RepoException("Reference '" + validRef
                            + "' does not identify a commit or tree");
                }

                // Walk the selected tree, rather than reading the working
                // tree. This is what makes historical/tag reads reliable.
                try (TreeWalk treeWalk = new TreeWalk(repository)) {
                    treeWalk.addTree(tree);
                    treeWalk.setRecursive(false);
                    while (treeWalk.next()) {
                        if (SNAPSHOT_FILE.equals(treeWalk.getPathString())) {
                            ObjectLoader loader = repository.open(treeWalk.getObjectId(0));
                            if (loader.getType() != Constants.OBJ_BLOB) {
                                throw new RepoException("Snapshot path is not a blob in reference '"
                                        + validRef + "'");
                            }
                            return loader.getBytes();
                        }
                    }
                }
                throw new RepoException("Reference '" + validRef + "' does not contain "
                        + SNAPSHOT_FILE);
            }
        });
    }

    /**
     * Reads the snapshot stored at exactly {@code refs/tags/<releaseName>}.
     * Unlike a general ref read, this method never lets a branch with the same
     * short name override the release. This is used by release loading and
     * release exports, where the tag is the explicit source of truth.
     */
    public byte[] readReleaseSnapshot(String repo, String releaseName) {
        String validReleaseName = requireReleaseName(releaseName);
        return readSnapshot(repo, Constants.R_TAGS + validReleaseName);
    }

    /**
     * Writes, stages, and commits a snapshot. An empty commit is allowed so
     * that calling this method always has well-defined commit semantics even
     * when the bytes are unchanged.
     *
     * <p>Task 31: the message may span multiple lines — the prompt flows
     * compose a subject, a blank line, and an optional description into one
     * message. {@link #requireCommitMessage} still rejects a null or blank
     * message, and the subject (the first line, shown by commit listings) is
     * what the prompt flows guarantee to be non-blank.</p>
     *
     * <p>Task 32: the three-argument form records the server identity (git
     * config with the {@code git4mc} fallback); player commits use
     * {@link #commitSnapshot(String, String, byte[], PersonIdent)} with the
     * acting player's identity.</p>
     */
    public CommitInfo commitSnapshot(String repo, String message, byte[] data) {
        return commitSnapshot(repo, message, data, null);
    }

    /**
     * As {@link #commitSnapshot(String, String, byte[])}, but records
     * {@code author} as both the commit author and committer. A {@code null}
     * author selects the server identity (task 32): configured git
     * {@code user.name}/{@code user.email} when present, otherwise the
     * {@code git4mc}/{@code git4mc@localhost} fallback. Player commits pass
     * the acting player's {@link PersonIdent} so history shows who made the
     * commit; existing commits are never rewritten.
     *
     * @param author the acting identity (author and committer), or {@code null} for the server identity
     */
    public CommitInfo commitSnapshot(String repo, String message, byte[] data, PersonIdent author) {
        String validMessage = requireCommitMessage(message);
        Objects.requireNonNull(data, "data");
        return withGit(repo, git -> {
            writeSnapshotFile(workTree(git), data);
            git.add().addFilepattern(SNAPSHOT_FILE).call();
            PersonIdent identity = author != null ? author : identity(git.getRepository());
            RevCommit commit = git.commit()
                    .setMessage(validMessage)
                    .setAuthor(identity)
                    .setCommitter(identity)
                    .setAllowEmpty(true)
                    .call();
            return commitInfo(commit);
        });
    }

    /**
     * Checks out a branch, tag, or commit and returns the resulting HEAD
     * commit. A short name shared by a branch and a tag selects the branch.
     * JGit's normal conflict checks are retained so uncommitted work is not
     * silently discarded.
     */
    public CommitInfo checkout(String repo, String ref) {
        return checkout(repo, ref, ignored -> {
            // No post-checkout action is needed for a Git-only checkout.
        });
    }

    /**
     * Checks out a branch, tag, or commit and passes the actual working-tree
     * snapshot to {@code postCheckout}. The callback runs only after JGit has
     * successfully checked out the revision, so it can observe and preserve
     * uncommitted changes. If the callback fails, HEAD, the index, and the
     * working-tree snapshot are restored to their exact pre-checkout bytes.
     *
     * @param postCheckout consumer invoked with the post-checkout working-tree bytes
     */
    public CommitInfo checkout(String repo, String ref, Consumer<byte[]> postCheckout) {
        String validRef = requireRef(ref);
        Objects.requireNonNull(postCheckout, "postCheckout");
        return withGit(repo, git -> {
            CheckoutState state = CheckoutState.capture(git);
            try {
                String checkoutRef = preferBranch(git.getRepository(), validRef);
                if (isRevisionExpression(checkoutRef)) {
                    // JGit's checkout command accepts a branch or ref name, not
                    // a revision expression such as HEAD~1.  Resolve that
                    // expression to its commit id and check out the commit.
                    ObjectId target = git.getRepository().resolve(checkoutRef);
                    if (target == null) {
                        throw new RepoException("Reference '" + validRef
                                + "' does not exist in repository '" + repo + "'");
                    }
                    checkoutRef = target.name();
                }
                git.checkout().setName(checkoutRef).call();
                ObjectId head = git.getRepository().resolve(Constants.HEAD);
                if (head == null) {
                    throw new RepoException("Checkout left repository '" + repo + "' without a HEAD commit");
                }
                final CommitInfo result;
                try (RevWalk walk = new RevWalk(git.getRepository())) {
                    result = commitInfo(walk.parseCommit(head));
                }
                byte[] workingTreeSnapshot = Files.readAllBytes(
                        workTree(git).resolve(SNAPSHOT_FILE));
                postCheckout.accept(workingTreeSnapshot);
                return result;
            } catch (GitAPIException | IOException | RuntimeException | Error failure) {
                // JGit can update the index and work tree before it fails to
                // update HEAD (for example when HEAD.lock already exists).
                // Restore the exact state captured above instead of resetting
                // to HEAD, which could discard pre-existing local changes.
                // The same rollback is required when the world callback fails.
                try {
                    state.restore(git);
                } catch (IOException | RuntimeException | Error rollbackFailure) {
                    failure.addSuppressed(rollbackFailure);
                }
                throw failure;
            }
        });
    }

    /** Returns an immutable copy of the current working-tree status. */
    public StatusInfo status(String repo) {
        return withGit(repo, git -> {
            Status status = git.status().call();
            return new StatusInfo(
                    status.isClean(),
                    status.getAdded(),
                    status.getChanged(),
                    status.getRemoved(),
                    status.getMissing(),
                    status.getModified(),
                    status.getUntracked(),
                    status.getUntrackedFolders(),
                    status.getConflicting());
        });
    }

    /**
     * Returns commits reachable from HEAD, newest first. An initialized
     * repository with no commits has an empty log.
     */
    public List<CommitInfo> log(String repo) {
        return withGit(repo, git -> {
            try {
                List<CommitInfo> commits = new ArrayList<>();
                for (RevCommit commit : git.log().call()) {
                    commits.add(commitInfo(commit));
                }
                return List.copyOf(commits);
            } catch (NoHeadException e) {
                return List.of();
            }
        });
    }

    /**
     * Task 34: resolves the current HEAD commit through {@code Constants.HEAD}
     * for marking it in commit listings. An initialized repository with no
     * commits has no HEAD; that case returns empty instead of failing, so a
     * commit-less repository never errors.
     */
    public Optional<CommitInfo> headCommit(String repo) {
        return withGit(repo, git -> {
            Repository repository = git.getRepository();
            ObjectId head = repository.resolve(Constants.HEAD);
            if (head == null) {
                return Optional.empty();
            }
            try (RevWalk walk = new RevWalk(repository)) {
                return Optional.of(commitInfo(walk.parseCommit(head)));
            }
        });
    }

    /**
     * Creates an annotated tag at HEAD. The supplied message is stored as the
     * tag message and is consequently returned as release notes by
     * {@link #listReleases(String)}.
     */
    public ReleaseInfo createRelease(String repo, String releaseName, String message) {
        String validReleaseName = requireReleaseName(releaseName);
        // A missing notes string is represented by an empty annotated-tag
        // message; non-null messages are preserved verbatim.
        String notes = message == null ? "" : message;
        return withGit(repo, git -> {
            Repository repository = git.getRepository();
            ObjectId headId = repository.resolve(Constants.HEAD);
            if (headId == null) {
                throw new RepoException("Cannot create release '" + validReleaseName
                        + "' before the first commit in repository '" + repo + "'");
            }
            try (RevWalk walk = new RevWalk(repository)) {
                RevCommit head = walk.parseCommit(headId);
                git.tag()
                        .setName(validReleaseName)
                        .setMessage(notes)
                        .setAnnotated(true)
                        .setTagger(identity(repository))
                        .setObjectId(head)
                        .call();
                return new ReleaseInfo(validReleaseName, notes, head.getId().name());
            }
        });
    }

    /**
     * Lists tags which identify commits as releases, sorted by release name.
     * Tags for other object types are ignored.
     */
    public List<ReleaseInfo> listReleases(String repo) {
        return withGit(repo, git -> {
            List<ReleaseInfo> releases = new ArrayList<>();
            try (RevWalk walk = new RevWalk(git.getRepository())) {
                for (Ref ref : git.tagList().call()) {
                    try {
                        releases.add(releaseInfo(ref, walk));
                    } catch (RepoException e) {
                        // Tags which do not identify commits are not releases.
                        // Do not let one unrelated tag hide the valid releases.
                    }
                }
            }
            releases.sort(Comparator.comparing(ReleaseInfo::name));
            return List.copyOf(releases);
        });
    }

    private ReleaseInfo releaseInfo(Ref ref, RevWalk walk) throws IOException {
        RevObject object = walk.parseAny(ref.getObjectId());
        String notes = "";
        boolean firstTag = true;
        Set<ObjectId> seenTags = new HashSet<>();
        while (object instanceof RevTag tag) {
            if (!seenTags.add(tag.getId())) {
                throw new RepoException("Tag '" + ref.getName() + "' contains a tag cycle");
            }
            if (firstTag) {
                notes = tag.getFullMessage();
                firstTag = false;
            }
            RevObject target = tag.getObject();
            if (target == null) {
                walk.parseHeaders(tag);
                target = tag.getObject();
            }
            if (target == null) {
                throw new RepoException("Tag '" + ref.getName() + "' has no target");
            }
            object = walk.parseAny(target.getId());
        }
        if (!(object instanceof RevCommit commit)) {
            throw new RepoException("Tag '" + ref.getName() + "' does not point to a commit");
        }
        return new ReleaseInfo(
                Repository.shortenRefName(ref.getName()), notes, commit.getId().name());
    }

    /**
     * Uses a fully qualified branch ref when a short name also names a tag.
     * Fully qualified refs, object ids, and revision expressions retain their
     * normal JGit meaning.
     */
    private static String preferBranch(Repository repository, String ref) throws IOException {
        if (isRevisionExpression(ref)
                || ref.equals(Constants.HEAD)
                || ref.equals("@")
                || ref.startsWith(Constants.R_REFS)
                || ObjectId.isId(ref)
                || !Repository.isValidRefName(Constants.R_HEADS + ref)
                || repository.exactRef(ref) != null) {
            return ref;
        }
        String branchRef = Constants.R_HEADS + ref;
        return repository.resolve(branchRef) != null ? branchRef : ref;
    }

    private static boolean isRevisionExpression(String ref) {
        return ref.indexOf('~') >= 0 || ref.indexOf('^') >= 0
                || ref.indexOf(':') >= 0 || ref.indexOf("@{") >= 0;
    }

    /** Resolves and peels annotated tags without losing the selected tree. */
    private static RevObject peelTags(RevWalk walk, ObjectId id) throws IOException {
        RevObject object = walk.parseAny(id);
        Set<ObjectId> seenTags = new HashSet<>();
        while (object instanceof RevTag tag) {
            if (!seenTags.add(tag.getId())) {
                throw new RepoException("Annotated tag contains a tag cycle");
            }
            RevObject target = tag.getObject();
            if (target == null) {
                walk.parseHeaders(tag);
                target = tag.getObject();
            }
            if (target == null) {
                throw new RepoException("Annotated tag has no target");
            }
            object = walk.parseAny(target.getId());
        }
        return object;
    }

    private static CommitInfo commitInfo(RevCommit commit) {
        PersonIdent author = commit.getAuthorIdent();
        String authorName = author == null ? "" : author.getName();
        Instant timestamp = author == null ? Instant.EPOCH : author.getWhenAsInstant();
        return new CommitInfo(
                commit.getId().name(), commit.getFullMessage(), authorName, timestamp);
    }

    /**
     * Uses configured user information when available and a local fallback
     * otherwise. This keeps commits and annotated tags usable on a fresh
     * server installation without requiring a global Git config file.
     *
     * <p>Task 32: this is the server identity used for console/non-player
     * commits (and annotated taggers). Player commits pass their own
     * {@link PersonIdent} instead.</p>
     */
    private static PersonIdent identity(Repository repository) {
        String name = repository.getConfig().getString("user", null, "name");
        String email = repository.getConfig().getString("user", null, "email");
        if (name == null || name.isBlank()) {
            name = "git4mc";
        }
        if (email == null || email.isBlank()) {
            email = "git4mc@localhost";
        }
        return new PersonIdent(name, email);
    }

    private static Path workTree(Git git) throws IOException {
        return git.getRepository().getWorkTree().toPath();
    }

    /**
     * Replaces the working-tree snapshot with an atomic move only. A file
     * system which cannot move atomically fails the write instead of
     * degrading to a non-atomic replace, so the previous snapshot (if any)
     * remains untouched.
     */
    private static Path writeSnapshotFile(Path directory, byte[] data) throws IOException {
        Path target = directory.resolve(SNAPSHOT_FILE);
        Path temporary = Files.createTempFile(directory, ".build.snapshot-", ".tmp");
        try {
            Files.write(temporary, data);
            Files.move(temporary, target,
                    StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING);
            return target;
        } finally {
            // The temporary file no longer exists after a successful move.
            // Do not let a cleanup failure hide a more useful write failure.
            try {
                Files.deleteIfExists(temporary);
            } catch (IOException ignored) {
                // Best-effort cleanup only.
            }
        }
    }

    private <T> T withGit(String repo, GitOperation<T> operation) {
        String validRepo = RepoManager.validateRepositoryName(repo);
        synchronized (manager.mutex()) {
            Path directory = manager.repositoryDirectory(validRepo);
            manager.ensureRepositoryExists(validRepo, directory);
            try (Git git = Git.open(directory.toFile())) {
                return operation.run(git);
            } catch (GitAPIException e) {
                throw new RepoException("Git operation failed for repository '"
                        + validRepo + "': " + e.getMessage(), e);
            } catch (IOException e) {
                throw new RepoException("I/O error while accessing repository '"
                        + validRepo + "': " + e.getMessage(), e);
            } catch (RepoException e) {
                throw e;
            } catch (RuntimeException e) {
                throw new RepoException("Git operation failed for repository '"
                        + validRepo + "': " + e.getMessage(), e);
            }
        }
    }

    private static String requireRef(String ref) {
        if (ref == null || ref.isBlank()) {
            throw new IllegalArgumentException("Reference must not be null or blank");
        }
        return ref;
    }

    private static String requireCommitMessage(String message) {
        if (message == null || message.isBlank()) {
            throw new IllegalArgumentException("Commit message must not be null or blank");
        }
        return message;
    }

    private static String requireReleaseName(String releaseName) {
        if (releaseName == null || releaseName.isBlank()) {
            throw new IllegalArgumentException("Release name must not be null or blank");
        }
        if (!Repository.isValidRefName(Constants.R_TAGS + releaseName)) {
            throw new IllegalArgumentException("Invalid release/tag name: " + releaseName);
        }
        return releaseName;
    }

    @FunctionalInterface
    private interface GitOperation<T> {
        T run(Git git) throws GitAPIException, IOException;
    }
}
