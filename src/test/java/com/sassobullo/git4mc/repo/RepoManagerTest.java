package com.sassobullo.git4mc.repo;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class RepoManagerTest {
    @TempDir
    Path tempDir;

    @Test
    void createsRootAndValidatesRepositoryNames() {
        Path root = tempDir.resolve("server-save");
        RepoManager manager = new RepoManager(root);

        assertTrue(Files.isDirectory(root));
        for (String invalid : List.of("", " ", ".", "..", "../escape", "a/b", "a\\b", "a b", "a?b")) {
            assertThrows(IllegalArgumentException.class, () -> manager.repositoryDirectory(invalid), invalid);
        }
        assertThrows(IllegalArgumentException.class, () -> manager.repositoryDirectory(null));

        RepoInfo created = manager.createRepository("valid.repo_1-2");
        assertTrue(Files.isDirectory(created.directory().resolve(".git")));
        assertTrue(Files.isRegularFile(created.directory().resolve(SnapshotStore.SNAPSHOT_FILE)));
        assertEquals(created, manager.openRepository(created.name()));
        assertEquals(List.of(created), manager.listRepositories());
    }

    @Test
    void rejectsDotPrefixedAndReservedRepositoryNames() {
        RepoManager manager = new RepoManager(tempDir);
        for (String invalid : List.of(".", "..", "...", ".git", ".hidden")) {
            assertFalse(RepoManager.isValidRepositoryName(invalid), invalid);
            assertThrows(IllegalArgumentException.class,
                    () -> manager.createRepository(invalid), invalid);
        }
    }

    @Test
    void wrapsRuntimeRepositoryFailures() throws Exception {
        RepoManager manager = new RepoManager(tempDir);
        manager.createRepository("demo");
        Files.writeString(manager.repositoryDirectory("demo").resolve(".git/config"), "[core\n");

        RepoException open = assertThrows(RepoException.class, () -> manager.openRepository("demo"));
        assertTrue(open.getCause() instanceof IllegalArgumentException);
        assertFalse(open.getCause() instanceof RepoException);
        RepoException create = assertThrows(RepoException.class, () -> manager.createRepository("demo"));
        assertTrue(create.getCause() instanceof IllegalArgumentException);
        assertFalse(create.getCause() instanceof RepoException);
    }

    @Test
    void repositoryListsAreImmutableAndIgnoreNonRepositories() throws Exception {
        RepoManager manager = new RepoManager(tempDir);
        Files.createDirectories(tempDir.resolve("not-a-repository"));
        manager.createRepository("z-repo");
        manager.createRepository("a-repo");

        List<RepoInfo> repositories = manager.listRepositories();
        assertEquals(List.of("a-repo", "z-repo"),
                repositories.stream().map(RepoInfo::name).toList());
        assertThrows(UnsupportedOperationException.class, repositories::clear);
    }
}
