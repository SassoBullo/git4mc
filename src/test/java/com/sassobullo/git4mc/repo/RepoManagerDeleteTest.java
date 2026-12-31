package com.sassobullo.git4mc.repo;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Task 38 (GitHub issue #10): {@link RepoManager#deleteRepository(String)}
 * removes a repository directory — Git data (history, refs, releases), the
 * working-tree {@code build.snapshot}, and every other file below
 * {@code root/<name>} — recursively and irreversibly. The manager only
 * removes the directory; the confirmation and safety checks a delete needs
 * (operator permission, explicit confirmation, players relocated or blocked)
 * belong to the command/GUI/service callers.
 *
 * <p>Plain filesystem tests in the {@code RepoManagerTest} style: no
 * Minecraft world is involved, so no bootstrap is required.</p>
 */
class RepoManagerDeleteTest {
    @TempDir
    Path tempDir;

    @Test
    void deletesTheRepositoryDirectoryWithGitDataAndSnapshot() throws IOException {
        RepoManager manager = new RepoManager(tempDir);
        Path directory = manager.createRepository("demo").directory();
        // Nested content below the repository must go with it, too.
        Files.createDirectories(directory.resolve(".git/refs/heads"));
        Files.writeString(directory.resolve(".git/refs/heads/main"), "ref: demo\n");
        Files.writeString(directory.resolve("notes.txt"), "keep? no — the whole directory goes");

        manager.deleteRepository("demo");

        assertFalse(Files.exists(directory), "the repository directory must be gone");
        assertEquals(List.of(), manager.listRepositories(),
                "a deleted repository must not be listed anymore");
    }

    @Test
    void deleteLeavesSiblingRepositoriesUntouched() throws IOException {
        RepoManager manager = new RepoManager(tempDir);
        Path keep = manager.createRepository("keep").directory();
        Path remove = manager.createRepository("remove").directory();

        manager.deleteRepository("remove");

        assertFalse(Files.exists(remove));
        assertTrue(Files.isDirectory(keep.resolve(".git")));
        assertEquals(List.of("keep"), manager.listRepositories().stream()
                .map(RepoInfo::name).toList());
    }

    @Test
    void deleteFailsExplicitlyForAMissingRepository() {
        RepoManager manager = new RepoManager(tempDir);
        manager.createRepository("demo");

        RepoException failure = assertThrows(RepoException.class,
                () -> manager.deleteRepository("ghost"));
        assertTrue(failure.getMessage().contains("Repository does not exist: ghost"),
                "the error must name the missing repository: " + failure.getMessage());
        // The existing repository is untouched by the failed delete.
        assertEquals(List.of("demo"), manager.listRepositories().stream()
                .map(RepoInfo::name).toList());
    }

    @Test
    void deleteRefusesADirectoryWithoutGitData() throws IOException {
        RepoManager manager = new RepoManager(tempDir);
        Path notARepository = tempDir.resolve("not-a-repository");
        Files.createDirectories(notARepository.resolve("sub"));
        Files.writeString(notARepository.resolve("sub/file.txt"), "not git data");

        assertThrows(RepoException.class, () -> manager.deleteRepository("not-a-repository"));
        // A refusal changes nothing: the directory survives untouched.
        assertTrue(Files.isDirectory(notARepository.resolve("sub")));
        assertTrue(Files.exists(notARepository.resolve("sub/file.txt")));
    }

    @Test
    void deleteRejectsUnsafeRepositoryNames() {
        RepoManager manager = new RepoManager(tempDir);
        manager.createRepository("demo");
        for (String invalid : List.of("", " ", ".", "..", "../escape", "a/b", "a\\b")) {
            assertThrows(IllegalArgumentException.class,
                    () -> manager.deleteRepository(invalid), invalid);
        }
        assertThrows(IllegalArgumentException.class, () -> manager.deleteRepository(null));
        assertEquals(List.of("demo"), manager.listRepositories().stream()
                .map(RepoInfo::name).toList());
    }

    @Test
    void deleteDoesNotFollowSymlinksOutOfTheRepository() throws IOException {
        RepoManager manager = new RepoManager(tempDir);
        Path directory = manager.createRepository("demo").directory();
        Path outside = tempDir.resolve("outside.txt");
        Files.writeString(outside, "must survive the delete");
        Path link = directory.resolve("link.txt");
        try {
            Files.createSymbolicLink(link, outside);
        } catch (IOException | UnsupportedOperationException e) {
            // Filesystems without symlink support cannot exercise this case;
            // the production walker never follows links anyway.
            return;
        }

        manager.deleteRepository("demo");

        assertFalse(Files.exists(directory));
        assertFalse(Files.exists(link), "the link itself must be removed");
        assertTrue(Files.exists(outside), "the link target must survive the delete");
        assertEquals("must survive the delete", Files.readString(outside));
    }
}
