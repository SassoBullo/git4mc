package com.sassobullo.git4mc;

import com.sassobullo.git4mc.repo.RepoManager;
import com.sassobullo.git4mc.workspace.BuildSnapshot;
import com.sassobullo.git4mc.workspace.WorkspaceLayout;
import net.minecraft.SharedConstants;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Vec3i;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.nbt.IntTag;
import net.minecraft.nbt.ListTag;
import net.minecraft.nbt.NbtUtils;
import net.minecraft.nbt.Tag;
import net.minecraft.server.Bootstrap;
import net.minecraft.server.MinecraftServer;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.levelgen.structure.templatesystem.StructureTemplate;
import net.minecraft.world.level.storage.LevelResource;
import org.eclipse.jgit.api.Git;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

/**
 * Task 11: export identity and dense-format regression coverage at the
 * service boundary.
 *
 * <p>Two identity properties are asserted directly against the filename hash
 * inputs and end to end through the public export API: exports which share
 * the readable {@code <repository>-<revision>} prefix but differ in their
 * revision key ({@code workspace}, {@code ref:<ref>}, {@code release:<name>})
 * or in their snapshot bytes must receive different hashed filenames, and
 * identical inputs must keep resolving to the same file. Release exports must
 * read the exact {@code refs/tags/<name>} bytes even when a same-named branch
 * shadows the short name for general ref reads.</p>
 *
 * <p>The dense-format coverage here complements the unit-level tests in
 * {@code BuildSnapshotTest} and {@code SchematicExporterTest}: it round trips
 * a committed sparse snapshot through {@code exportSchematic} and decodes the
 * written file, asserting every position of the exported volume is present.
 * All exports are written under {@code @TempDir} via the mocked server, never
 * inside the Git repository or the project tree.</p>
 */
class SchematicExportServiceTest {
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
    void fileNameHashInputsCoverRevisionKeysAndSnapshotBytes() {
        byte[] data = "snapshot-bytes".getBytes(StandardCharsets.UTF_8);
        byte[] otherData = "different-snapshot-bytes".getBytes(StandardCharsets.UTF_8);

        // The same readable repository/revision text under the three distinct
        // revision keys must not collide: the key is part of the hash input.
        String workspaceKey = Git4McService.fileName("demo", "workspace", "workspace", data);
        String refKey = Git4McService.fileName("demo", "workspace", "ref:workspace", data);
        String releaseKey = Git4McService.fileName("demo", "workspace", "release:workspace", data);
        for (String name : List.of(workspaceKey, refKey, releaseKey)) {
            assertTrue(name.startsWith("demo-workspace-"), name);
            assertTrue(name.endsWith(".nbt"), name);
        }
        assertEquals(3, Set.of(workspaceKey, refKey, releaseKey).size());

        // The same holds for a ref/release pair sharing the readable revision
        // text: "ref:x" and "release:x" hash differently for identical bytes.
        String refX = Git4McService.fileName("demo", "x", "ref:x", data);
        String releaseX = Git4McService.fileName("demo", "x", "release:x", data);
        assertTrue(refX.startsWith("demo-x-"), refX);
        assertTrue(releaseX.startsWith("demo-x-"), releaseX);
        assertNotEquals(refX, releaseX);

        // Identical readable prefix and revision key but different snapshot
        // bytes must receive different names.
        String first = Git4McService.fileName("demo", "HEAD", "ref:HEAD", data);
        String second = Git4McService.fileName("demo", "HEAD", "ref:HEAD", otherData);
        assertNotEquals(first, second);

        // A different repository is a different hash input as well.
        assertNotEquals(first, Git4McService.fileName("other", "HEAD", "ref:HEAD", data));

        // Identical inputs stay deterministic so re-exports replace in place.
        assertEquals(first, Git4McService.fileName("demo", "HEAD", "ref:HEAD", data));
    }

    @Test
    void releaseExportReadsExactTagBytesWhileSameNamedBranchShadowsRefReads() throws Exception {
        try (Git4McService service = newService()) {
            RepoManager repositories = service.repositories();
            repositories.createRepository("demo");
            byte[] tagged = sparseSnapshot(Blocks.STONE);
            byte[] branchTip = sparseSnapshot(Blocks.DIRT);
            repositories.commitSnapshot("demo", "tagged", tagged);
            repositories.createRelease("demo", "v1", "release notes");
            repositories.commitSnapshot("demo", "branch tip", branchTip);
            try (Git git = Git.open(repositories.repositoryDirectory("demo").toFile())) {
                git.branchCreate().setName("v1")
                        .setStartPoint(repositories.log("demo").get(0).id()).call();
            }

            // General reads prefer the same-named branch; release reads stay
            // on the exact tag. This is the shadowing the export must not fall
            // for.
            assertArrayEquals(branchTip, repositories.readSnapshot("demo", "v1"));
            assertArrayEquals(tagged, repositories.readReleaseSnapshot("demo", "v1"));

            Path release = service.exportReleaseSchematic("demo", "v1");
            Path ref = service.exportSchematic("demo", "v1");
            assertNotEquals(release, ref);
            assertTrue(release.getFileName().toString().startsWith("demo-v1-"),
                    release.toString());
            assertTrue(ref.getFileName().toString().startsWith("demo-v1-"), ref.toString());
            assertArrayEquals(BuildSnapshot.exportSchematic(tagged), Files.readAllBytes(release));
            assertArrayEquals(BuildSnapshot.exportSchematic(branchTip), Files.readAllBytes(ref));

            // Generated exports stay out of the Git repository.
            for (Path output : List.of(release, ref)) {
                assertTrue(output.startsWith(service.exportDirectory()), output.toString());
                assertFalse(output.startsWith(repositories.repositoryDirectory("demo")),
                        output.toString());
            }
        }
    }

    @Test
    void activeRepositoryExportOverloadUsesTheSameRevisionKeyAsExplicitRef() throws Exception {
        // The active repository is loaded from the state file when the service
        // is constructed, and a stale selection is ignored unless the
        // repository exists and owns a workspace slot. Seed all of that state
        // before the mocked-server service exists.
        Path repositoryRoot = tempDir.resolve("git4mc/repositories");
        new RepoManager(repositoryRoot).createRepository("demo");
        WorkspaceLayout.forRepositoryRoot(repositoryRoot).regionFor("demo");
        Files.createDirectories(repositoryRoot.resolve(".git4mc"));
        Files.writeString(repositoryRoot.resolve(".git4mc/active-repository"), "demo");

        try (Git4McService service = newService()) {
            assertEquals("demo", service.workspaces().requireActiveRepository());
            RepoManager repositories = service.repositories();
            repositories.createRepository("demo");
            byte[] tagged = sparseSnapshot(Blocks.STONE);
            byte[] branchTip = sparseSnapshot(Blocks.DIRT);
            repositories.commitSnapshot("demo", "tagged", tagged);
            repositories.createRelease("demo", "v1", "release notes");
            repositories.commitSnapshot("demo", "branch tip", branchTip);
            try (Git git = Git.open(repositories.repositoryDirectory("demo").toFile())) {
                git.branchCreate().setName("v1")
                        .setStartPoint(repositories.log("demo").get(0).id()).call();
            }

            // The active-repository overload resolves the same ref with the
            // same "ref:" revision key as the explicit-repository call.
            Path active = service.exportActiveSchematic("v1");
            Path explicit = service.exportSchematic("demo", "v1");
            assertEquals(explicit, active);
            assertArrayEquals(BuildSnapshot.exportSchematic(branchTip), Files.readAllBytes(active));

            // The release overload still selects the exact tag bytes under its
            // own "release:" revision key.
            Path release = service.exportReleaseSchematic("demo", "v1");
            assertNotEquals(active, release);
            assertArrayEquals(BuildSnapshot.exportSchematic(tagged), Files.readAllBytes(release));
        }
    }

    @Test
    void differentSnapshotBytesUnderTheSameReadablePrefixProduceDifferentNames() throws Exception {
        try (Git4McService service = newService()) {
            RepoManager repositories = service.repositories();
            repositories.createRepository("demo");
            byte[] first = sparseSnapshot(Blocks.STONE);
            byte[] second = sparseSnapshot(Blocks.DIRT);
            repositories.commitSnapshot("demo", "first", first);

            Path firstExport = service.exportSchematic("demo", "HEAD");
            repositories.commitSnapshot("demo", "second", second);
            Path secondExport = service.exportSchematic("demo", "HEAD");

            // Same repository and ref text, different committed bytes: the
            // hash input covers the data, so the names cannot collide and both
            // exports survive side by side.
            assertNotEquals(firstExport, secondExport);
            assertTrue(firstExport.getFileName().toString().startsWith("demo-HEAD-"),
                    firstExport.toString());
            assertTrue(secondExport.getFileName().toString().startsWith("demo-HEAD-"),
                    secondExport.toString());
            assertArrayEquals(BuildSnapshot.exportSchematic(first), Files.readAllBytes(firstExport));
            assertArrayEquals(BuildSnapshot.exportSchematic(second), Files.readAllBytes(secondExport));
            assertTrue(Files.isRegularFile(firstExport));
            assertTrue(Files.isRegularFile(secondExport));
            assertFalse(firstExport.startsWith(repositories.repositoryDirectory("demo")));
            assertFalse(secondExport.startsWith(repositories.repositoryDirectory("demo")));
        }
    }

    @Test
    void serviceExportDensifiesSparseSnapshotSoEveryPositionIsRecorded() throws Exception {
        try (Git4McService service = newService()) {
            RepoManager repositories = service.repositories();
            repositories.createRepository("demo");
            // A 2x1x2 sparse snapshot: only two of the four positions carry a
            // record; the other two are exact vanilla air and are omitted.
            byte[] sparse = sparseSnapshot(Blocks.STONE);
            assertEquals(2, BuildSnapshot.readTag(sparse).getList("blocks").orElseThrow().size());
            repositories.commitSnapshot("demo", "sparse", sparse);

            Path export = service.exportSchematic("demo", "HEAD");
            byte[] written = Files.readAllBytes(export);

            // Decode the written file: the dense export must carry an explicit
            // record for every position of the exported volume.
            CompoundTag dense = BuildSnapshot.readTag(written);
            ListTag palette = singlePaletteOf(dense);
            ListTag blocks = dense.getList("blocks").orElseThrow();
            assertEquals(4, blocks.size());
            Map<BlockPos, Block> exported = new HashMap<>();
            for (Tag blockTag : blocks) {
                CompoundTag block = (CompoundTag) blockTag;
                ListTag pos = block.getList("pos").orElseThrow();
                int state = block.getInt("state").orElseThrow();
                BlockState placed = NbtUtils.readBlockState(
                        BuiltInRegistries.BLOCK, palette.getCompound(state).orElseThrow());
                BlockPos relative = new BlockPos(
                        pos.getInt(0).orElseThrow(),
                        pos.getInt(1).orElseThrow(),
                        pos.getInt(2).orElseThrow());
                assertNull(exported.put(relative, placed.getBlock()),
                        "duplicate record at " + relative);
            }
            assertEquals(Set.of(
                    new BlockPos(0, 0, 0), new BlockPos(0, 0, 1),
                    new BlockPos(1, 0, 0), new BlockPos(1, 0, 1)), exported.keySet());
            assertEquals(Blocks.STONE, exported.get(new BlockPos(0, 0, 0)));
            assertEquals(Blocks.STONE, exported.get(new BlockPos(1, 0, 1)));
            // Positions omitted from the sparse snapshot are explicit records
            // of exact vanilla air, never cave/void/modded air-like states.
            assertEquals(Blocks.AIR, exported.get(new BlockPos(0, 0, 1)));
            assertEquals(Blocks.AIR, exported.get(new BlockPos(1, 0, 0)));

            // The full template decode also succeeds with the expected size.
            StructureTemplate template = BuildSnapshot.decode(
                    written, BuiltInRegistries.BLOCK, new Vec3i(2, 1, 2));
            assertEquals(new Vec3i(2, 1, 2), template.getSize());
        }
    }

    /**
     * A 2x1x2 sparse snapshot holding the given block at (0,0,0) and (1,0,1);
     * the two omitted positions are exact vanilla air and are dropped by the
     * sparse writer.
     */
    private static byte[] sparseSnapshot(Block block) {
        CompoundTag tag = new CompoundTag();
        ListTag size = new ListTag();
        size.add(IntTag.valueOf(2));
        size.add(IntTag.valueOf(1));
        size.add(IntTag.valueOf(2));
        tag.put("size", size);
        ListTag palette = new ListTag();
        palette.add(NbtUtils.writeBlockState(Blocks.AIR.defaultBlockState()));
        palette.add(NbtUtils.writeBlockState(block.defaultBlockState()));
        tag.put("palette", palette);
        ListTag blocks = new ListTag();
        blocks.add(blockRecord(0, 0, 0, 1));
        blocks.add(blockRecord(1, 0, 1, 1));
        tag.put("blocks", blocks);
        StructureTemplate template = new StructureTemplate();
        template.load(BuiltInRegistries.BLOCK, tag);
        return BuildSnapshot.write(template);
    }

    private static CompoundTag blockRecord(int x, int y, int z, int state) {
        CompoundTag block = new CompoundTag();
        ListTag pos = new ListTag();
        pos.add(IntTag.valueOf(x));
        pos.add(IntTag.valueOf(y));
        pos.add(IntTag.valueOf(z));
        block.put("pos", pos);
        block.putInt("state", state);
        return block;
    }

    /** Returns the single palette of a tag, however the format spells it. */
    private static ListTag singlePaletteOf(CompoundTag tag) {
        if (tag.contains("palette")) {
            return tag.getList("palette").orElseThrow();
        }
        ListTag palettes = tag.getList("palettes").orElseThrow();
        assertEquals(1, palettes.size());
        return palettes.getList(0).orElseThrow();
    }
}
