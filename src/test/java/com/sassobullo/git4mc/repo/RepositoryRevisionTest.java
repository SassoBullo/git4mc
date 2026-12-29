package com.sassobullo.git4mc.repo;

import org.eclipse.jgit.api.Git;
import org.eclipse.jgit.api.errors.CheckoutConflictException;
import org.eclipse.jgit.lib.Constants;
import org.eclipse.jgit.lib.ObjectId;
import org.eclipse.jgit.lib.RefUpdate;
import org.eclipse.jgit.lib.Repository;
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
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Focused regression coverage for revision and release edge cases:
 * commit ids, branches, revision expressions, lightweight and annotated
 * tags, exact {@code refs/tags/...} reads, release names containing
 * {@code /}, and the split between live working-file status and
 * committed-tree historical reads.
 */
class RepositoryRevisionTest {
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
    void readsSnapshotsByCommitIdBranchAndRevisionExpressions() throws Exception {
        CommitInfo first = store.commitSnapshot("demo", "first", bytes("one"));
        CommitInfo second = store.commitSnapshot("demo", "second", bytes("two"));
        CommitInfo third = store.commitSnapshot("demo", "third", bytes("three"));

        // Full commit ids.
        assertArrayEquals(bytes("one"), store.readSnapshot("demo", first.id()));
        assertArrayEquals(bytes("two"), store.readSnapshot("demo", second.id()));
        assertArrayEquals(bytes("three"), store.readSnapshot("demo", third.id()));

        // HEAD and revision expressions.
        assertArrayEquals(bytes("three"), store.readSnapshot("demo", "HEAD"));
        assertArrayEquals(bytes("two"), store.readSnapshot("demo", "HEAD~1"));
        assertArrayEquals(bytes("two"), store.readSnapshot("demo", "HEAD^"));
        assertArrayEquals(bytes("one"), store.readSnapshot("demo", "HEAD~2"));
        assertArrayEquals(bytes("one"), store.readSnapshot("demo", "HEAD^^"));

        // A branch created at an older commit reads that commit's bytes while
        // HEAD stays on the newest commit.
        try (Git git = Git.open(manager.repositoryDirectory("demo").toFile())) {
            git.branchCreate().setName("feature").setStartPoint(second.id()).call();
        }
        assertArrayEquals(bytes("two"), store.readSnapshot("demo", "feature"));
        assertArrayEquals(bytes("two"), store.readSnapshot("demo", "refs/heads/feature"));
        assertArrayEquals(bytes("one"), store.readSnapshot("demo", "feature~1"));
        assertArrayEquals(bytes("three"), store.readSnapshot("demo", "HEAD"));

        // Reads never rewrite the working file.
        assertArrayEquals(bytes("three"), Files.readAllBytes(
                manager.repositoryDirectory("demo").resolve(SnapshotStore.SNAPSHOT_FILE)));
    }

    @Test
    void readsAndChecksOutLightweightTagsPointingAtOlderCommits() throws Exception {
        CommitInfo first = store.commitSnapshot("demo", "first", bytes("one"));
        store.commitSnapshot("demo", "second", bytes("two"));
        try (Git git = Git.open(manager.repositoryDirectory("demo").toFile())) {
            Repository repository = git.getRepository();
            RefUpdate update = repository.updateRef(Constants.R_TAGS + "light");
            update.setNewObjectId(ObjectId.fromString(first.id()));
            assertEquals(RefUpdate.Result.NEW, update.forceUpdate());
        }

        assertArrayEquals(bytes("one"), store.readSnapshot("demo", "light"));
        assertArrayEquals(bytes("one"), store.readSnapshot("demo", "refs/tags/light"));
        // HEAD still identifies the newer commit.
        assertArrayEquals(bytes("two"), store.readSnapshot("demo", "HEAD"));

        // A lightweight tag which identifies a commit is listed as a release
        // with empty notes; only annotated releases carry tag messages.
        List<ReleaseInfo> releases = store.listReleases("demo");
        assertEquals(List.of("light"), releases.stream().map(ReleaseInfo::name).toList());
        assertEquals("", releases.get(0).notes());

        // Checking out the lightweight tag detaches HEAD at the tagged
        // commit and restores its bytes into the working file.
        CommitInfo result = store.checkout("demo", "light");
        assertEquals(first.id(), result.id());
        assertArrayEquals(bytes("one"), Files.readAllBytes(
                manager.repositoryDirectory("demo").resolve(SnapshotStore.SNAPSHOT_FILE)));
    }

    @Test
    void slashContainingReleaseNamesRoundTripThroughRepositoryApi() throws Exception {
        CommitInfo first = store.commitSnapshot("demo", "first", bytes("one"));
        ReleaseInfo release = store.createRelease("demo", "release/1.0", "slash release notes");
        CommitInfo second = store.commitSnapshot("demo", "second", bytes("two"));

        assertEquals("release/1.0", release.name());
        assertEquals("slash release notes", release.notes());
        assertEquals(first.id(), release.commitId());

        // The slash survives Repository.shortenRefName: the release keeps
        // its full name in listings.
        List<ReleaseInfo> releases = store.listReleases("demo");
        assertEquals(1, releases.size());
        assertEquals(release, releases.get(0));

        // Exact tag reads see the release bytes even though HEAD is newer.
        assertArrayEquals(bytes("one"), store.readReleaseSnapshot("demo", "release/1.0"));
        assertArrayEquals(bytes("one"), store.readSnapshot("demo", "refs/tags/release/1.0"));
        assertArrayEquals(bytes("two"), store.readSnapshot("demo", "HEAD"));
    }

    @Test
    void branchWithSameSlashNameWinsGeneralReadsWhileReleaseReadsStayExact() throws Exception {
        CommitInfo first = store.commitSnapshot("demo", "first", bytes("one"));
        store.createRelease("demo", "release/1.0", "tag notes");
        CommitInfo second = store.commitSnapshot("demo", "second", bytes("two"));
        try (Git git = Git.open(manager.repositoryDirectory("demo").toFile())) {
            git.branchCreate().setName("release/1.0").setStartPoint(second.id()).call();
        }

        // Plain JGit resolution prefers the tag for slash names, so the
        // branch-over-tag preference must come from SnapshotStore itself.
        assertArrayEquals(bytes("two"), store.readSnapshot("demo", "release/1.0"));
        assertArrayEquals(bytes("two"), store.readSnapshot("demo", "refs/heads/release/1.0"));
        assertArrayEquals(bytes("one"), store.readSnapshot("demo", "refs/tags/release/1.0"));
        assertArrayEquals(bytes("one"), store.readReleaseSnapshot("demo", "release/1.0"));
        assertArrayEquals(bytes("one"), manager.readReleaseSnapshot("demo", "release/1.0"));

        assertEquals(second.id(), store.checkout("demo", "release/1.0").id());
        try (Git git = Git.open(manager.repositoryDirectory("demo").toFile())) {
            Repository repository = git.getRepository();
            assertEquals("release/1.0", repository.getBranch());
            assertEquals(Constants.R_HEADS + "release/1.0", repository.getFullBranch());
        }
        assertArrayEquals(bytes("two"), Files.readAllBytes(
                manager.repositoryDirectory("demo").resolve(SnapshotStore.SNAPSHOT_FILE)));
    }

    @Test
    void rejectsReleaseNamesWithInvalidSlashShapes() {
        // Empty components, leading/trailing slashes, and dot/parent-dir
        // components are never valid in a Git ref name. (A bare '@' is
        // allowed; only the '@{' sequence is forbidden, so it is not
        // listed here.)
        for (String invalid : List.of("release//1.0", "release/", "/release",
                "release/.", ".release", "release/..", "release/x/")) {
            assertThrows(IllegalArgumentException.class,
                    () -> store.createRelease("demo", invalid, "notes"), invalid);
            assertThrows(IllegalArgumentException.class,
                    () -> store.readReleaseSnapshot("demo", invalid), invalid);
        }
    }

    @Test
    void statusReadsLiveWorkingFileWhileHistoricalReadsUseCommittedBytes() throws Exception {
        CommitInfo first = store.commitSnapshot("demo", "first", bytes("committed"));
        store.createRelease("demo", "v1", "release notes");
        // Simulate a live workspace edit which has not been committed yet.
        store.writeSnapshot("demo", bytes("live edit"));

        // Status must observe the live working file, not the committed bytes.
        StatusInfo status = store.status("demo");
        assertFalse(status.isClean());
        assertTrue(status.getModified().contains(SnapshotStore.SNAPSHOT_FILE));
        assertTrue(status.getUncommittedChanges().contains(SnapshotStore.SNAPSHOT_FILE));

        // Historical reads must never fall back to the dirty working file.
        assertArrayEquals(bytes("committed"), store.readSnapshot("demo", first.id()));
        assertArrayEquals(bytes("committed"), store.readSnapshot("demo", "HEAD"));
        assertArrayEquals(bytes("committed"), store.readSnapshot("demo", "v1"));
        assertArrayEquals(bytes("committed"), store.readReleaseSnapshot("demo", "v1"));
        // Reading history leaves the live edit untouched.
        assertArrayEquals(bytes("live edit"), Files.readAllBytes(
                manager.repositoryDirectory("demo").resolve(SnapshotStore.SNAPSHOT_FILE)));
    }

    @Test
    void checkoutWithConflictingLiveEditsIsRejectedAndPreservesWorkingFile() throws Exception {
        CommitInfo first = store.commitSnapshot("demo", "first", bytes("one"));
        CommitInfo second = store.commitSnapshot("demo", "second", bytes("two"));
        store.writeSnapshot("demo", bytes("live edit"));
        Path snapshot = manager.repositoryDirectory("demo").resolve(SnapshotStore.SNAPSHOT_FILE);

        RepoException thrown = assertThrows(RepoException.class,
                () -> store.checkout("demo", first.id()));

        // JGit refuses to overwrite the live edit with stale committed bytes.
        assertTrue(thrown.getCause() instanceof CheckoutConflictException);
        assertArrayEquals(bytes("live edit"), Files.readAllBytes(snapshot));
        // HEAD and the reported status are unchanged.
        assertEquals(second.id(), store.log("demo").get(0).id());
        assertFalse(store.status("demo").isClean());
    }

    private static byte[] bytes(String value) {
        return value.getBytes(StandardCharsets.UTF_8);
    }
}
