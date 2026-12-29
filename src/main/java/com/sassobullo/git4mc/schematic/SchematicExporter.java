package com.sassobullo.git4mc.schematic;

import com.sassobullo.git4mc.workspace.BuildSnapshot;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Vec3i;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.nbt.NbtUtils;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.level.Level;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.util.Objects;

/**
 * Exports a bounded region of a Minecraft level as a vanilla structure template.
 *
 * <p>Exports use the dense format: every position of the exported volume
 * carries an explicit record, and positions omitted from the sparse repository
 * snapshot are filled with exact vanilla air only. Retained cave air, void
 * air, and modded air-like records survive the export unchanged. The dense
 * export limits are separate from the repository-snapshot limits: the fully
 * expanded tag is bounded by {@link BuildSnapshot#MAX_EXPORT_NBT_BYTES}
 * (uncompressed, checked after expansion — so it applies to the SNBT export
 * as well) and the compressed {@code .nbt} output by
 * {@link BuildSnapshot#MAX_EXPORT_COMPRESSED_BYTES}.</p>
 *
 * <p>Level access and structure capture must happen on the server thread. The
 * exporter does not manage commands, persistent storage, or delivery of files.</p>
 */
public final class SchematicExporter {
    private SchematicExporter() {
    }

    /**
     * Captures a region and writes it as a dense, gzip-compressed vanilla
     * structure NBT file: every position of the region has an explicit record
     * and omitted positions hold exact vanilla air.
     *
     * @param level    the level to read from; a {@code ServerLevel} is accepted
     * @param origin   the minimum corner of the region
     * @param width    the number of blocks along the x axis; must be positive
     * @param height   the number of blocks along the y axis; must be positive
     * @param length   the number of blocks along the z axis; must be positive
     * @param output   the destination {@code .nbt} file
     * @return the supplied destination path
     * @throws IOException if the destination cannot be written
     */
    public static Path exportStructure(
            Level level, BlockPos origin, int width, int height, int length, Path output
    ) throws IOException {
        return exportStructure(level, origin, new Vec3i(width, height, length), output);
    }

    /**
     * Captures a region and writes it as a dense, gzip-compressed vanilla
     * structure NBT file: every position of the region has an explicit record
     * and omitted positions hold exact vanilla air. Block entities and
     * entities inside the region are included.
     *
     * @param level    the level to read from; a {@code ServerLevel} is accepted
     * @param origin   the minimum corner of the region
     * @param size     the positive dimensions of the region
     * @param output   the destination {@code .nbt} file
     * @return the supplied destination path
     * @throws IOException if the destination cannot be written
     */
    public static Path exportStructure(Level level, BlockPos origin, Vec3i size, Path output) throws IOException {
        Objects.requireNonNull(output, "output");
        byte[] data = BuildSnapshot.exportSchematic(captureBytes(level, origin, size));
        writeAtomically(output, data);
        return output;
    }

    /**
     * Captures a region and writes it as human-readable structure SNBT. The
     * SNBT carries the same dense records as the {@code .nbt} export (every
     * position, exact vanilla air for omitted positions) and is bounded by
     * the same expanded-tag uncompressed quota.
     *
     * @param level    the level to read from; a {@code ServerLevel} is accepted
     * @param origin   the minimum corner of the region
     * @param width    the number of blocks along the x axis; must be positive
     * @param height   the number of blocks along the y axis; must be positive
     * @param length   the number of blocks along the z axis; must be positive
     * @param output   the destination {@code .snbt} file
     * @return the supplied destination path
     * @throws IOException if the destination cannot be written
     */
    public static Path exportSnbt(
            Level level, BlockPos origin, int width, int height, int length, Path output
    ) throws IOException {
        return exportSnbt(level, origin, new Vec3i(width, height, length), output);
    }

    /**
     * Captures a region and writes it as human-readable structure SNBT. The
     * SNBT carries the same dense records as the {@code .nbt} export (every
     * position, exact vanilla air for omitted positions) and is bounded by
     * the same expanded-tag uncompressed quota. Block entities and entities
     * inside the region are included.
     *
     * @param level    the level to read from; a {@code ServerLevel} is accepted
     * @param origin   the minimum corner of the region
     * @param size     the positive dimensions of the region
     * @param output   the destination {@code .snbt} file
     * @return the supplied destination path
     * @throws IOException if the destination cannot be written
     */
    public static Path exportSnbt(Level level, BlockPos origin, Vec3i size, Path output) throws IOException {
        Objects.requireNonNull(output, "output");
        CompoundTag tag = BuildSnapshot.exportTag(captureBytes(level, origin, size));
        writeAtomically(output, NbtUtils.structureToSnbt(tag).getBytes(StandardCharsets.UTF_8));
        return output;
    }

    private static byte[] captureBytes(Level level, BlockPos origin, Vec3i size) {
        Objects.requireNonNull(level, "level");
        Objects.requireNonNull(origin, "origin");
        Objects.requireNonNull(size, "size");
        requirePositive(size.getX(), "width");
        requirePositive(size.getY(), "height");
        requirePositive(size.getZ(), "length");
        validateBlockVolume(size);
        requireServerThread(level);
        validateDimensions(level, origin, size);
        if (level instanceof ServerLevel serverLevel) {
            // Loading first is important: fillFromWorld must not silently
            // capture unloaded chunks as air or leave entity capture racing
            // with chunk generation.
            BuildSnapshot.loadRegionChunks(serverLevel, origin, size);
        }

        return BuildSnapshot.capture(level, origin, size);
    }

    /**
     * Applies the same bounded-volume rule as workspace snapshots: positive
     * dimensions and a volume no larger than one workspace region. Zero-sized
     * or negative dimensions are rejected here too, matching the write and
     * decode boundaries.
     */
    static void validateBlockVolume(Vec3i size) {
        BuildSnapshot.validateBlockVolume(size);
    }

    private static void validateDimensions(Level level, BlockPos origin, Vec3i size) {
        long maxX = (long) origin.getX() + size.getX() - 1L;
        long maxY = (long) origin.getY() + size.getY() - 1L;
        long maxZ = (long) origin.getZ() + size.getZ() - 1L;
        if (maxX > Integer.MAX_VALUE || maxY > Integer.MAX_VALUE || maxZ > Integer.MAX_VALUE) {
            throw new IllegalArgumentException("Schematic region coordinates overflow");
        }
        int minY = level.dimensionType().minY();
        int maxLevelY = minY + level.dimensionType().height() - 1;
        if (origin.getY() < minY || maxY > maxLevelY) {
            throw new IllegalArgumentException("Schematic region does not fit in dimension Y range "
                    + minY + ".." + maxLevelY);
        }
    }

    private static void requireServerThread(Level level) {
        if (level.isClientSide() || level.getServer() == null || !level.getServer().isSameThread()) {
            throw new IllegalStateException("Schematic export must happen on the server thread");
        }
    }

    private static void requirePositive(int value, String name) {
        if (value <= 0) {
            throw new IllegalArgumentException(name + " must be positive: " + value);
        }
    }

    private static void writeAtomically(Path output, byte[] data) throws IOException {
        Path absolute = output.toAbsolutePath().normalize();
        Path parent = absolute.getParent();
        if (parent != null) {
            Files.createDirectories(parent);
        }
        Path temporary = Files.createTempFile(parent, ".schematic-", ".tmp");
        try {
            Files.write(temporary, data);
            // Atomic-only replacement: a non-atomic fallback could copy over
            // an existing export and fail partway, losing it. The IOException
            // propagates instead and the temporary file is removed below, so
            // existing state stays untouched.
            Files.move(temporary, absolute,
                    StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING);
        } finally {
            try {
                Files.deleteIfExists(temporary);
            } catch (IOException ignored) {
                // Best-effort cleanup only.
            }
        }
    }
}
