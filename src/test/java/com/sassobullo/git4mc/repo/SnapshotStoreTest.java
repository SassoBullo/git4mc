package com.sassobullo.git4mc.repo;

import org.eclipse.jgit.api.Git;
import org.eclipse.jgit.errors.RevisionSyntaxException;
import org.eclipse.jgit.lib.Constants;
import org.eclipse.jgit.lib.ObjectId;
import org.eclipse.jgit.lib.ObjectInserter;
import org.eclipse.jgit.lib.PersonIdent;
import org.eclipse.jgit.lib.Repository;
import org.eclipse.jgit.revwalk.RevCommit;
import org.eclipse.jgit.revwalk.RevWalk;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class SnapshotStoreTest {
    @TempDir
    Path tempDir;

    private RepoManager manager;
    private SnapshotStore store;

    @BeforeEach
    void setUp() {
        manager = new RepoManager(tempDir);
        manager.createRepository("demo");
        store = new SnapshotStore(manager);
    }

    @Test
    void readsSnapshotsFromCommitIdsAndAnnotatedTags() {
        byte[] firstBytes = bytes("first snapshot");
        byte[] secondBytes = bytes("second snapshot");
        CommitInfo first = store.commitSnapshot("demo", "first", firstBytes);
        ReleaseInfo release = store.createRelease("demo", "v1.0", "first release notes");
        CommitInfo second = store.commitSnapshot("demo", "second", secondBytes);

        assertArrayEquals(firstBytes, store.readSnapshot("demo", first.id()));
        assertArrayEquals(firstBytes, store.readSnapshot("demo", "v1.0"));
        assertArrayEquals(secondBytes, store.readSnapshot("demo", second.id()));
        assertArrayEquals(secondBytes, store.readSnapshot("demo", "HEAD"));

        List<ReleaseInfo> releases = store.listReleases("demo");
        assertEquals(1, releases.size());
        assertEquals("v1.0", releases.get(0).name());
        assertEquals("first release notes", releases.get(0).message());
        assertEquals(first.id(), releases.get(0).commitId());
        assertEquals(release, releases.get(0));
    }

    @Test
    void checkoutUpdatesWorkingFileWithoutChangingHistoricalReads() throws Exception {
        CommitInfo first = store.commitSnapshot("demo", "first", bytes("one"));
        CommitInfo second = store.commitSnapshot("demo", "second", bytes("two"));

        assertEquals(2, store.log("demo").size());
        assertEquals(second.id(), store.log("demo").get(0).id());
        assertEquals(first.id(), store.checkout("demo", first.id()).id());
        assertArrayEquals(bytes("one"), Files.readAllBytes(
                manager.repositoryDirectory("demo").resolve(SnapshotStore.SNAPSHOT_FILE)));
        assertArrayEquals(bytes("two"), store.readSnapshot("demo", second.id()));
    }

    @Test
    void headCommitResolvesCurrentHeadAndIsEmptyWithoutCommits() {
        // Task 34: a commit-less repository has no HEAD — empty instead of
        // an error, so listing/mark flows never fail on a fresh repository.
        assertTrue(store.headCommit("demo").isEmpty());

        CommitInfo first = store.commitSnapshot("demo", "first", bytes("one"));
        CommitInfo second = store.commitSnapshot("demo", "second", bytes("two"));
        assertEquals(second.id(), store.headCommit("demo").orElseThrow().id());

        // The resolved HEAD follows checkout, exactly like the real git HEAD.
        store.checkout("demo", first.id());
        assertEquals(first.id(), store.headCommit("demo").orElseThrow().id());
    }

    @Test
    void checkoutResolvesRevisionExpressionsInsteadOfTreatingThemAsBranches() throws Exception {
        CommitInfo first = store.commitSnapshot("demo", "first", bytes("one"));
        store.commitSnapshot("demo", "second", bytes("two"));

        assertArrayEquals(bytes("one"), store.readSnapshot("demo", "HEAD~1"));
        assertEquals(first.id(), store.checkout("demo", "HEAD~1").id());
        assertArrayEquals(bytes("one"), Files.readAllBytes(
                manager.repositoryDirectory("demo").resolve(SnapshotStore.SNAPSHOT_FILE)));
    }

    @Test
    void checkoutCallbackReceivesDirtyPostCheckoutWorkingSnapshot() throws Exception {
        CommitInfo commit = store.commitSnapshot("demo", "initial", bytes("committed"));
        byte[] dirtySnapshot = bytes("dirty worktree snapshot");
        Files.write(manager.repositoryDirectory("demo").resolve(SnapshotStore.SNAPSHOT_FILE),
                dirtySnapshot);
        byte[][] callbackBytes = new byte[1][];

        CommitInfo result = store.checkout("demo", commit.id(), data -> callbackBytes[0] = data);

        assertEquals(commit.id(), result.id());
        assertArrayEquals(dirtySnapshot, callbackBytes[0]);
        assertArrayEquals(dirtySnapshot, Files.readAllBytes(
                manager.repositoryDirectory("demo").resolve(SnapshotStore.SNAPSHOT_FILE)));
    }

    @Test
    void callbackFailureRestoresExactHeadIndexAndSnapshot() throws Exception {
        CommitInfo first = store.commitSnapshot("demo", "first", bytes("one"));
        store.commitSnapshot("demo", "second", bytes("two"));
        Path repository = manager.repositoryDirectory("demo");
        Path gitDirectory = repository.resolve(".git");
        Path head = gitDirectory.resolve(Constants.HEAD);
        Path index = gitDirectory.resolve("index");
        Path snapshot = repository.resolve(SnapshotStore.SNAPSHOT_FILE);
        byte[] originalHead = Files.readAllBytes(head);
        byte[] originalIndex = Files.readAllBytes(index);
        byte[] originalSnapshot = Files.readAllBytes(snapshot);
        IllegalStateException failure = new IllegalStateException("world restore failed");

        RepoException thrown = assertThrows(RepoException.class,
                () -> store.checkout("demo", first.id(), data -> {
                    assertArrayEquals(bytes("one"), data);
                    throw failure;
                }));

        assertSame(failure, thrown.getCause());
        assertArrayEquals(originalHead, Files.readAllBytes(head));
        assertArrayEquals(originalIndex, Files.readAllBytes(index));
        assertArrayEquals(originalSnapshot, Files.readAllBytes(snapshot));
    }

    @Test
    void prefersBranchOverSameNamedTagForReadsAndCheckout() throws Exception {
        store.commitSnapshot("demo", "tagged", bytes("tag"));
        store.createRelease("demo", "shared", "tag release");
        CommitInfo branch = store.commitSnapshot("demo", "branch", bytes("branch"));
        try (Git git = Git.open(manager.repositoryDirectory("demo").toFile())) {
            git.branchCreate().setName("shared").call();
        }

        assertArrayEquals(bytes("branch"), store.readSnapshot("demo", "shared"));
        assertArrayEquals(bytes("tag"), store.readSnapshot("demo", "refs/tags/shared"));
        assertArrayEquals(bytes("tag"), store.readReleaseSnapshot("demo", "shared"));
        assertArrayEquals(bytes("tag"), manager.readReleaseSnapshot("demo", "shared"));

        assertEquals(branch.id(), store.checkout("demo", "shared").id());
        try (Git git = Git.open(manager.repositoryDirectory("demo").toFile())) {
            Repository repository = git.getRepository();
            assertEquals("shared", repository.getBranch());
            assertEquals(Constants.R_HEADS + "shared", repository.getFullBranch());
        }
        assertArrayEquals(bytes("branch"), Files.readAllBytes(
                manager.repositoryDirectory("demo").resolve(SnapshotStore.SNAPSHOT_FILE)));
    }

    @Test
    void listReleasesSkipsTagsWhichDoNotIdentifyCommits() throws Exception {
        store.commitSnapshot("demo", "release", bytes("snapshot"));
        store.createRelease("demo", "v1", "release notes");
        try (Git git = Git.open(manager.repositoryDirectory("demo").toFile())) {
            Repository repository = git.getRepository();
            ObjectId blob;
            try (ObjectInserter inserter = repository.newObjectInserter()) {
                blob = inserter.insert(Constants.OBJ_BLOB, bytes("not a commit"));
                inserter.flush();
            }
            try (RevWalk walk = new RevWalk(repository)) {
                git.tag().setName("blob-tag").setObjectId(walk.parseAny(blob)).call();
            }
        }

        List<ReleaseInfo> releases = store.listReleases("demo");
        assertEquals(List.of("v1"), releases.stream().map(ReleaseInfo::name).toList());
    }

    @Test
    void failedCheckoutRestoresPreExistingHeadLockAndDirtySnapshot() throws Exception {
        CommitInfo first = store.commitSnapshot("demo", "first", bytes("one"));
        store.commitSnapshot("demo", "second", bytes("two"));
        Path repository = manager.repositoryDirectory("demo");
        Path gitDirectory = repository.resolve(".git");
        Path snapshot = repository.resolve(SnapshotStore.SNAPSHOT_FILE);
        byte[] originalHead = Files.readAllBytes(gitDirectory.resolve(Constants.HEAD));
        byte[] originalIndex = Files.readAllBytes(gitDirectory.resolve("index"));
        byte[] headLock = bytes("pre-existing HEAD lock");
        byte[] dirtySnapshot = bytes("dirty worktree snapshot");
        Files.write(gitDirectory.resolve(Constants.HEAD + ".lock"), headLock);
        Files.write(snapshot, dirtySnapshot);

        assertThrows(RepoException.class, () -> store.checkout("demo", first.id()));

        assertArrayEquals(originalHead, Files.readAllBytes(gitDirectory.resolve(Constants.HEAD)));
        assertArrayEquals(originalIndex, Files.readAllBytes(gitDirectory.resolve("index")));
        assertArrayEquals(dirtySnapshot, Files.readAllBytes(snapshot));
        assertArrayEquals(headLock, Files.readAllBytes(gitDirectory.resolve(Constants.HEAD + ".lock")));
    }

    @Test
    void failedDirtyCheckoutPreservesWorkingSnapshotHeadAndIndex() throws Exception {
        CommitInfo first = store.commitSnapshot("demo", "first", bytes("one"));
        store.commitSnapshot("demo", "second", bytes("two"));
        Path repository = manager.repositoryDirectory("demo");
        Path gitDirectory = repository.resolve(".git");
        Path snapshot = repository.resolve(SnapshotStore.SNAPSHOT_FILE);
        byte[] originalHead = Files.readAllBytes(gitDirectory.resolve(Constants.HEAD));
        byte[] originalIndex = Files.readAllBytes(gitDirectory.resolve("index"));
        byte[] dirtySnapshot = bytes("dirty worktree snapshot");
        Files.write(snapshot, dirtySnapshot);
        boolean[] callbackCalled = {false};

        assertThrows(RepoException.class, () -> store.checkout("demo", first.id(),
                data -> callbackCalled[0] = true));

        assertFalse(callbackCalled[0]);
        assertArrayEquals(dirtySnapshot, Files.readAllBytes(snapshot));
        assertArrayEquals(originalHead, Files.readAllBytes(gitDirectory.resolve(Constants.HEAD)));
        assertArrayEquals(originalIndex, Files.readAllBytes(gitDirectory.resolve("index")));
    }

    @Test
    void failedCheckoutPreservesPreExistingIndexLock() throws Exception {
        CommitInfo first = store.commitSnapshot("demo", "first", bytes("one"));
        store.commitSnapshot("demo", "second", bytes("two"));
        Path gitDirectory = manager.repositoryDirectory("demo").resolve(".git");
        Path indexLock = gitDirectory.resolve("index.lock");
        byte[] indexLockBytes = bytes("pre-existing index lock");
        Files.write(indexLock, indexLockBytes);

        assertThrows(RepoException.class, () -> store.checkout("demo", first.id()));

        assertArrayEquals(indexLockBytes, Files.readAllBytes(indexLock));
    }

    @Test
    void checkoutStateRestoresExactBytesAndRemovesNewLocks() throws Exception {
        store.commitSnapshot("demo", "initial", bytes("snapshot"));
        Path repository = manager.repositoryDirectory("demo");
        Path gitDirectory = repository.resolve(".git");
        Path head = gitDirectory.resolve(Constants.HEAD);
        Path index = gitDirectory.resolve("index");
        Path snapshot = repository.resolve(SnapshotStore.SNAPSHOT_FILE);
        Path headLock = gitDirectory.resolve(Constants.HEAD + ".lock");
        Path indexLock = gitDirectory.resolve("index.lock");
        byte[] originalHead = Files.readAllBytes(head);
        byte[] originalIndex = Files.readAllBytes(index);
        byte[] originalSnapshot = Files.readAllBytes(snapshot);

        try (Git git = Git.open(repository.toFile())) {
            CheckoutState state = CheckoutState.capture(git);
            Files.write(head, bytes("changed HEAD"));
            Files.write(index, bytes("changed index"));
            Files.write(snapshot, bytes("dirty snapshot"));
            Files.write(headLock, bytes("new HEAD lock"));
            Files.write(indexLock, bytes("new index lock"));
            state.restore(git);
        }

        assertArrayEquals(originalHead, Files.readAllBytes(head));
        assertArrayEquals(originalIndex, Files.readAllBytes(index));
        assertArrayEquals(originalSnapshot, Files.readAllBytes(snapshot));
        assertFalse(Files.exists(headLock));
        assertFalse(Files.exists(indexLock));
    }

    @Test
    void repoExceptionsAreNotWrappedAgain() {
        RepoException exception = assertThrows(RepoException.class,
                () -> store.readSnapshot("demo", "missing"));
        assertFalse(exception.getCause() instanceof RepoException);
    }

    @Test
    void wrapsRuntimeGitFailuresInRepoException() {
        RepoException exception = assertThrows(RepoException.class,
                () -> store.readSnapshot("demo", "HEAD@{not-a-number}"));
        assertTrue(exception.getCause() instanceof RevisionSyntaxException);
        assertFalse(exception.getCause() instanceof RepoException);
    }

    @Test
    void statusReflectsWorkingTreeAndCommits() {
        assertFalse(store.status("demo").isClean());
        store.commitSnapshot("demo", "initial", bytes("snapshot"));
        assertTrue(store.status("demo").isClean());

        store.writeSnapshot("demo", bytes("changed"));
        StatusInfo status = store.status("demo");
        assertFalse(status.isClean());
        assertTrue(status.getUncommittedChanges().contains(SnapshotStore.SNAPSHOT_FILE));
    }

    @Test
    void commitSnapshotRecordsTheActingPlayerIdentityWithoutRewritingHistory() throws Exception {
        // Task 32: the three-argument form (console/non-player path) records
        // the server identity — git config with the git4mc fallback.
        CommitInfo serverCommit = store.commitSnapshot("demo", "console commit", bytes("one"));
        assertEquals("git4mc", serverCommit.author());

        PersonIdent player = new PersonIdent("Steve",
                "31b1c9d0-0000-4000-8000-000000000031@git4mc.local");
        CommitInfo playerCommit =
                store.commitSnapshot("demo", "player commit", bytes("two"), player);
        assertEquals("Steve", playerCommit.author());

        // log()/history print commit.author(): the player commit shows the
        // player, and the earlier console commit keeps its original author —
        // existing commits are never rewritten.
        List<CommitInfo> log = store.log("demo");
        assertEquals(2, log.size());
        assertEquals("Steve", log.get(0).author());
        assertEquals(serverCommit.id(), log.get(1).id());
        assertEquals("git4mc", log.get(1).author());

        // The raw commit records the player as BOTH author and committer.
        try (Git git = Git.open(manager.repositoryDirectory("demo").toFile())) {
            RevCommit raw = git.getRepository()
                    .parseCommit(ObjectId.fromString(playerCommit.id()));
            assertEquals("Steve", raw.getAuthorIdent().getName());
            assertEquals(player.getEmailAddress(), raw.getAuthorIdent().getEmailAddress());
            assertEquals("Steve", raw.getCommitterIdent().getName());
            assertEquals(player.getEmailAddress(), raw.getCommitterIdent().getEmailAddress());
        }

        // A null author (the console path through the four-argument form)
        // selects the same server identity as the three-argument form.
        CommitInfo nullAuthor =
                store.commitSnapshot("demo", "null author", bytes("three"), null);
        assertEquals("git4mc", nullAuthor.author());
    }

    private static byte[] bytes(String value) {
        return value.getBytes(StandardCharsets.UTF_8);
    }
}
