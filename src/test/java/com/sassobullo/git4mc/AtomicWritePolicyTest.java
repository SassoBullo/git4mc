package com.sassobullo.git4mc;

import com.sassobullo.git4mc.download.SchematicHttpConfig;
import com.sassobullo.git4mc.workspace.WorkspaceLayout;
import net.minecraft.SharedConstants;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.nbt.IntTag;
import net.minecraft.nbt.ListTag;
import net.minecraft.nbt.NbtIo;
import net.minecraft.server.Bootstrap;
import net.minecraft.server.MinecraftServer;
import net.minecraft.world.level.storage.LevelResource;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Properties;
import java.util.stream.Stream;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

/**
 * Task 07: persistent-state writes replace existing files with an atomic
 * move only. A file system which cannot move atomically must fail the write
 * loudly instead of silently degrading to a non-atomic copy, so the previous
 * state remains untouched and no temporary file is left behind.
 *
 * <p>Portable failure simulation: every write site creates its temporary
 * file in the target's directory and then replaces the target. Replacing a
 * non-empty directory with a regular file fails on every supported platform
 * without depending on file-system atomicity quirks, which is used here to
 * prove that a replacement which cannot complete leaves existing state
 * untouched, reports an {@link IOException}-caused failure, and cleans up
 * its temporary file.</p>
 */
class AtomicWritePolicyTest {
    @TempDir
    Path tempDir;

    @BeforeAll
    static void bootstrapMinecraft() {
        SharedConstants.tryDetectVersion();
        Bootstrap.bootStrap();
    }

    private Git4McService newService() {
        MinecraftServer server = mock(MinecraftServer.class);
        when(server.getWorldPath(LevelResource.DATA)).thenReturn(tempDir);
        return new Git4McService(server);
    }

    @Test
    void httpConfigurationWritesReplaceStateAndLeaveNoTemporaryFiles() throws Exception {
        try (Git4McService service = newService()) {
            Path stateDirectory = tempDir.resolve("git4mc");
            Path configFile = stateDirectory.resolve("http.properties");

            service.enableHttp(0);
            Properties enabled = readProperties(configFile);
            assertEquals("true", enabled.getProperty("enabled"));
            assertEquals(SchematicHttpConfig.DEFAULT_HOST, enabled.getProperty("host"));
            assertEquals("0", enabled.getProperty("port"));

            service.disableHttp();
            Properties disabled = readProperties(configFile);
            assertEquals("false", disabled.getProperty("enabled"));

            assertTrue(noTemporaryFilesIn(stateDirectory, ".http-"));
        }
    }

    @Test
    void failedHttpConfigurationReplacementLeavesExistingStateUntouched() throws Exception {
        Git4McService service = newService();
        try {
            Path stateDirectory = tempDir.resolve("git4mc");
            Path configFile = stateDirectory.resolve("http.properties");
            // A non-empty directory can never be replaced by a regular file,
            // so the atomic move cannot complete.
            Files.createDirectories(stateDirectory);
            Files.createDirectory(configFile);
            Files.writeString(configFile.resolve("keep.txt"), "original state");

            IllegalStateException failure = assertThrows(IllegalStateException.class,
                    () -> service.enableHttp(0));
            assertTrue(failure.getMessage().contains("HTTP configuration"),
                    failure.getMessage());
            assertTrue(failure.getCause() instanceof IOException);
            assertTrue(Files.isDirectory(configFile));
            assertEquals("original state", Files.readString(configFile.resolve("keep.txt")));
            assertTrue(noTemporaryFilesIn(stateDirectory, ".http-"));
        } finally {
            service.close();
        }
    }

    @Test
    void schematicExportsReplaceStateAndLeaveNoTemporaryFiles() throws Exception {
        try (Git4McService service = newService()) {
            service.repositories().createRepository("demo");
            service.repositories().commitSnapshot("demo", "first", minimalSnapshot());

            Path exportDirectory = service.exportDirectory();
            Path first = service.exportSchematic("demo", "HEAD");
            assertTrue(Files.isRegularFile(first));
            byte[] firstBytes = Files.readAllBytes(first);

            // The same repository, ref, and snapshot bytes hash to the same
            // export filename, so the second write exercises replacement of
            // an existing export file.
            Path second = service.exportSchematic("demo", "HEAD");
            assertEquals(first, second);
            assertArrayEquals(firstBytes, Files.readAllBytes(second));
            assertTrue(noTemporaryFilesIn(exportDirectory, ".schematic-"));
        }
    }

    @Test
    void failedSchematicExportLeavesExistingStateUntouched() throws Exception {
        Git4McService service = newService();
        try {
            service.repositories().createRepository("demo");
            service.repositories().commitSnapshot("demo", "first", minimalSnapshot());
            Path exported = service.exportSchematic("demo", "HEAD");
            Path exportDirectory = service.exportDirectory();

            // Sabotage the hashed export filename with a non-empty directory
            // so the atomic replacement cannot complete.
            Files.delete(exported);
            Files.createDirectory(exported);
            Files.writeString(exported.resolve("keep.txt"), "original state");

            IllegalStateException failure = assertThrows(IllegalStateException.class,
                    () -> service.exportSchematic("demo", "HEAD"));
            assertTrue(failure.getMessage().contains("schematic export"),
                    failure.getMessage());
            assertTrue(failure.getCause() instanceof IOException);
            assertTrue(Files.isDirectory(exported));
            assertEquals("original state", Files.readString(exported.resolve("keep.txt")));
            assertTrue(noTemporaryFilesIn(exportDirectory, ".schematic-"));
        } finally {
            service.close();
        }
    }

    @Test
    void workspaceLayoutWritesReplaceStateAndLeaveNoTemporaryFiles() throws Exception {
        Path stateFile = tempDir.resolve("workspace-layout.tsv");
        WorkspaceLayout layout = new WorkspaceLayout(stateFile);

        layout.regionFor("demo");
        // A second assignment replaces the existing state file.
        layout.regionFor("another");

        WorkspaceLayout reloaded = new WorkspaceLayout(stateFile);
        assertEquals(List.of("another", "demo"), reloaded.regions().stream()
                .map(WorkspaceLayout.Region::repository).toList());
        assertTrue(noTemporaryFilesIn(tempDir, ".workspace-layout-"));
    }

    /** The smallest snapshot {@code BuildSnapshot.exportSchematic} accepts: a 1x1x1 air region. */
    private static byte[] minimalSnapshot() throws IOException {
        CompoundTag tag = new CompoundTag();
        ListTag size = new ListTag();
        size.add(IntTag.valueOf(1));
        size.add(IntTag.valueOf(1));
        size.add(IntTag.valueOf(1));
        tag.put("size", size);
        ByteArrayOutputStream output = new ByteArrayOutputStream();
        NbtIo.writeCompressed(tag, output);
        return output.toByteArray();
    }

    private static Properties readProperties(Path file) throws IOException {
        Properties properties = new Properties();
        try (var input = Files.newInputStream(file)) {
            properties.load(input);
        }
        return properties;
    }

    private static boolean noTemporaryFilesIn(Path directory, String prefix) throws IOException {
        try (Stream<Path> files = Files.list(directory)) {
            return files.noneMatch(path -> path.getFileName().toString().startsWith(prefix));
        }
    }
}
