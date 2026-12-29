package com.sassobullo.git4mc;

import com.sassobullo.git4mc.repo.RepoException;
import com.sassobullo.git4mc.repo.RepoManager;
import com.sassobullo.git4mc.repo.SnapshotStore;
import com.sassobullo.git4mc.workspace.WorkspaceLayout;
import com.sassobullo.git4mc.workspace.WorkspaceManager;
import net.minecraft.SharedConstants;
import net.minecraft.core.BlockPos;
import net.minecraft.core.RegistryAccess;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.nbt.IntTag;
import net.minecraft.nbt.ListTag;
import net.minecraft.nbt.NbtIo;
import net.minecraft.nbt.NbtUtils;
import net.minecraft.server.Bootstrap;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.border.WorldBorder;
import net.minecraft.world.level.dimension.DimensionType;
import net.minecraft.world.level.storage.LevelResource;
import net.minecraft.world.phys.AABB;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.mockito.InOrder;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.stream.Stream;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.nullable;
import static org.mockito.Mockito.inOrder;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * Task 08: loading a local release must be transactional between the live
 * workspace and its working-tree build.snapshot.
 *
 * <p>The transaction captures the previous working-snapshot bytes, writes the
 * new snapshot first with atomic replacement, and restores the world second.
 * These tests simulate a snapshot-write failure (the world must stay
 * untouched), a world-restoration failure (the previous snapshot bytes must be
 * written back, and a rollback failure must stay visible as a suppressed
 * exception), and the end-to-end {@code Git4McService.loadRelease} path.</p>
 *
 * <p>World access is mocked like {@code BuildSnapshotTest}'s harness, but this
 * class deliberately keeps the level mock light: the simulated world failures
 * happen at snapshot validation (garbage release bytes) and at the
 * player-relocation query boundary, so no chunk-level restore machinery is
 * needed. File-side assertions use a real {@link RepoManager} on a temp
 * directory so the rollback writes real bytes through the real atomic
 * replacement.</p>
 */
class ReleaseLoadTransactionTest {
    private static final String REPOSITORY = "demo";

    @TempDir
    Path tempDir;

    private final byte[] previousBytes = {1, 2, 3};

    private MinecraftServer server;
    private ServerLevel level;

    @BeforeAll
    static void bootstrapMinecraft() {
        SharedConstants.tryDetectVersion();
        Bootstrap.bootStrap();
    }

    @BeforeEach
    void setUpServer() {
        server = mock(MinecraftServer.class);
        when(server.isSameThread()).thenReturn(true);
        level = mock(ServerLevel.class);
        when(level.isClientSide()).thenReturn(false);
        when(level.getServer()).thenReturn(server);
        when(level.registryAccess()).thenReturn(
                RegistryAccess.fromRegistryOfRegistries(BuiltInRegistries.REGISTRY));
        when(level.dimension()).thenReturn(WorkspaceLayout.WORKSPACE_DIMENSION);
        DimensionType dimensionType = mock(DimensionType.class);
        when(dimensionType.minY()).thenReturn(0);
        when(dimensionType.height()).thenReturn(256);
        when(level.dimensionType()).thenReturn(dimensionType);
        when(level.getWorldBorder()).thenReturn(new WorldBorder());
        when(server.getLevel(WorkspaceLayout.WORKSPACE_DIMENSION)).thenReturn(level);
        when(level.getEntities(nullable(Entity.class), any(AABB.class), any()))
                .thenReturn(List.of());
    }

    @Test
    void snapshotWriteFailureLeavesWorldUntouched() throws IOException {
        RepoManager repositories = mock(RepoManager.class);
        SnapshotStore snapshots = mock(SnapshotStore.class);
        when(repositories.snapshotStore()).thenReturn(snapshots);
        when(snapshots.readWorkingSnapshot(REPOSITORY)).thenReturn(previousBytes);
        byte[] release = regionSnapshot();
        RepoException writeFailure = new RepoException("simulated snapshot write failure");
        when(repositories.writeSnapshot(REPOSITORY, release)).thenThrow(writeFailure);

        WorkspaceManager workspaces = mockBoundaryManager(repositories);

        RepoException thrown = assertThrows(RepoException.class,
                () -> workspaces.restoreWorkspace(REPOSITORY, release));

        // The write failure propagates unchanged, the previous bytes were
        // captured before the write, and no world work happened at all.
        assertSame(writeFailure, thrown);
        InOrder order = inOrder(snapshots, repositories);
        order.verify(snapshots).readWorkingSnapshot(REPOSITORY);
        order.verify(repositories).writeSnapshot(REPOSITORY, release);
        verifyWorldUntouched();
    }

    @Test
    void worldRestorationFailureRestoresPreviousSnapshotBytes() throws IOException {
        Path repositoryRoot = tempDir.resolve("repositories");
        RepoManager repositories = new RepoManager(repositoryRoot);
        repositories.createRepository(REPOSITORY);
        repositories.commitSnapshot(REPOSITORY, "initial", previousBytes);
        WorkspaceManager workspaces = new WorkspaceManager(
                server, repositories, assignedLayout(repositoryRoot));
        byte[] release = regionSnapshot();
        IllegalStateException worldFailure =
                new IllegalStateException("simulated world restoration failure");
        // Fail after validation passed, at the player-relocation query, so the
        // restoration was genuinely attempted before the failure.
        when(level.getEntities(nullable(Entity.class), any(AABB.class), any()))
                .thenThrow(worldFailure);

        IllegalStateException thrown = assertThrows(IllegalStateException.class,
                () -> workspaces.restoreWorkspace(REPOSITORY, release));

        // The original failure is preserved with no suppressed rollback
        // failure (the rollback write succeeded), and the real working file
        // holds the exact previous bytes again.
        assertSame(worldFailure, thrown);
        assertEquals(0, thrown.getSuppressed().length);
        assertArrayEquals(previousBytes, Files.readAllBytes(snapshotFile(repositories)));
    }

    @Test
    void rollbackFailureStaysVisibleAsSuppressed() throws IOException {
        RepoManager repositories = mock(RepoManager.class);
        SnapshotStore snapshots = mock(SnapshotStore.class);
        when(repositories.snapshotStore()).thenReturn(snapshots);
        when(snapshots.readWorkingSnapshot(REPOSITORY)).thenReturn(previousBytes);
        byte[] release = regionSnapshot();
        RepoException rollbackFailure =
                new RepoException("simulated snapshot rollback failure");
        when(repositories.writeSnapshot(REPOSITORY, previousBytes))
                .thenThrow(rollbackFailure);

        WorkspaceManager workspaces = mockBoundaryManager(repositories);
        IllegalStateException worldFailure =
                new IllegalStateException("simulated world restoration failure");
        when(level.getEntities(nullable(Entity.class), any(AABB.class), any()))
                .thenThrow(worldFailure);

        IllegalStateException thrown = assertThrows(IllegalStateException.class,
                () -> workspaces.restoreWorkspace(REPOSITORY, release));

        // The original failure stays the thrown exception and the rollback
        // failure is attached as suppressed, matching CheckoutTransaction's
        // reporting style. The order proves capture, new write, rollback.
        assertSame(worldFailure, thrown);
        assertEquals(1, thrown.getSuppressed().length);
        assertSame(rollbackFailure, thrown.getSuppressed()[0]);
        InOrder order = inOrder(snapshots, repositories);
        order.verify(snapshots).readWorkingSnapshot(REPOSITORY);
        order.verify(repositories).writeSnapshot(REPOSITORY, release);
        order.verify(repositories).writeSnapshot(REPOSITORY, previousBytes);
    }

    @Test
    void loadReleaseRestoresPreviousSnapshotBytesWhenWorldRestorationFails()
            throws IOException {
        when(server.getWorldPath(LevelResource.DATA)).thenReturn(tempDir.resolve("data"));
        // Tag reads never validate NBT, so garbage release bytes are a valid
        // tag payload which fails during world-restoration validation.
        byte[] releaseBytes = {4, 5, 6};
        byte[] workingBytes = {7, 8, 9};
        try (Git4McService service = new Git4McService(server)) {
            service.repositories().createRepository(REPOSITORY);
            service.repositories().commitSnapshot(REPOSITORY, "release", releaseBytes);
            service.repositories().createRelease(REPOSITORY, "v1.0", "release notes");
            // Move HEAD so the working file holds bytes distinct from the tag.
            service.repositories().commitSnapshot(REPOSITORY, "working", workingBytes);
            service.workspaceManager().layout().regionFor(REPOSITORY);

            IllegalArgumentException thrown = assertThrows(IllegalArgumentException.class,
                    () -> service.loadRelease(REPOSITORY, "v1.0"));

            // The failed world restoration left the working file at the exact
            // previous bytes, and the successful rollback added no suppressed
            // failure.
            assertEquals(0, thrown.getSuppressed().length);
            assertArrayEquals(workingBytes, Files.readAllBytes(
                    service.repositories().repositoryDirectory(REPOSITORY)
                            .resolve(SnapshotStore.SNAPSHOT_FILE)));
        }
    }

    @Test
    void unavailableSnapshotFileAbortsBeforeTouchingWorld() throws IOException {
        Path repositoryRoot = tempDir.resolve("repositories");
        RepoManager repositories = new RepoManager(repositoryRoot);
        repositories.createRepository(REPOSITORY);
        repositories.commitSnapshot(REPOSITORY, "initial", previousBytes);
        WorkspaceManager workspaces = new WorkspaceManager(
                server, repositories, assignedLayout(repositoryRoot));
        // A non-empty directory can neither be read as snapshot bytes nor
        // replaced by a regular file, so the transaction must abort before
        // mutating anything and leave the sabotaged state untouched.
        Path snapshot = snapshotFile(repositories);
        Files.delete(snapshot);
        Files.createDirectory(snapshot);
        Files.writeString(snapshot.resolve("keep.txt"), "unrelated state");

        RepoException thrown = assertThrows(RepoException.class,
                () -> workspaces.restoreWorkspace(REPOSITORY, regionSnapshot()));

        verifyWorldUntouched();
        assertTrue(Files.isDirectory(snapshot));
        assertEquals("unrelated state", Files.readString(snapshot.resolve("keep.txt")));
        assertTrue(noTemporaryFilesIn(
                repositories.repositoryDirectory(REPOSITORY), ".build.snapshot-"));
    }

    /** A manager over an in-memory layout for mocked repository boundaries. */
    private WorkspaceManager mockBoundaryManager(RepoManager repositories) {
        WorkspaceLayout layout = new WorkspaceLayout();
        layout.regionFor(REPOSITORY);
        return new WorkspaceManager(server, repositories, layout);
    }

    /** A persistent layout with the test repository's region already assigned. */
    private WorkspaceLayout assignedLayout(Path repositoryRoot) {
        WorkspaceLayout layout = WorkspaceLayout.forRepositoryRoot(repositoryRoot);
        layout.regionFor(REPOSITORY);
        return layout;
    }

    private static Path snapshotFile(RepoManager repositories) {
        return repositories.repositoryDirectory(REPOSITORY)
                .resolve(SnapshotStore.SNAPSHOT_FILE);
    }

    private void verifyWorldUntouched() {
        verify(level, never()).getEntities(nullable(Entity.class), any(AABB.class), any());
        verify(level, never()).setBlock(any(BlockPos.class), any(BlockState.class), anyInt());
        verify(level, never()).setBlock(
                any(BlockPos.class), any(BlockState.class), anyInt(), anyInt());
    }

    /** The smallest snapshot which passes region validation: a 64x256x64 air region. */
    private static byte[] regionSnapshot() throws IOException {
        CompoundTag tag = new CompoundTag();
        ListTag size = new ListTag();
        size.add(IntTag.valueOf(WorkspaceLayout.REGION_WIDTH));
        size.add(IntTag.valueOf(WorkspaceLayout.REGION_HEIGHT));
        size.add(IntTag.valueOf(WorkspaceLayout.REGION_LENGTH));
        tag.put("size", size);
        ListTag palette = new ListTag();
        palette.add(NbtUtils.writeBlockState(Blocks.AIR.defaultBlockState()));
        tag.put("palette", palette);
        tag.put("blocks", new ListTag());
        ByteArrayOutputStream output = new ByteArrayOutputStream();
        NbtIo.writeCompressed(tag, output);
        return output.toByteArray();
    }

    private static boolean noTemporaryFilesIn(Path directory, String prefix) throws IOException {
        try (Stream<Path> files = Files.list(directory)) {
            return files.noneMatch(path -> path.getFileName().toString().startsWith(prefix));
        }
    }
}
