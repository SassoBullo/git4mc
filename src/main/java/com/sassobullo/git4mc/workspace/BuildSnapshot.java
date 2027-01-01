package com.sassobullo.git4mc.workspace;

import net.minecraft.core.BlockPos;
import net.minecraft.core.HolderGetter;
import net.minecraft.core.Vec3i;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.core.registries.Registries;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.nbt.DoubleTag;
import net.minecraft.nbt.IntTag;
import net.minecraft.nbt.ListTag;
import net.minecraft.nbt.NbtAccounter;
import net.minecraft.nbt.NbtIo;
import net.minecraft.nbt.NbtUtils;
import net.minecraft.resources.Identifier;
import net.minecraft.resources.ResourceKey;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.util.ProblemReporter;
import net.minecraft.util.RandomSource;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.EntityProcessor;
import net.minecraft.world.entity.EntitySpawnReason;
import net.minecraft.world.entity.EntitySpawnRequest;
import net.minecraft.world.entity.EntityType;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.block.state.properties.Property;
import net.minecraft.world.level.block.entity.BlockEntity;
import net.minecraft.world.level.block.entity.BlockEntityType;
import net.minecraft.world.level.chunk.ChunkSource;
import net.minecraft.world.level.chunk.LevelChunk;
import net.minecraft.world.level.levelgen.structure.templatesystem.StructurePlaceSettings;
import net.minecraft.world.level.levelgen.structure.templatesystem.StructureTemplate;
import net.minecraft.world.level.storage.TagValueInput;
import net.minecraft.world.level.storage.TagValueOutput;
import net.minecraft.world.phys.AABB;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.OutputStream;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Objects;
import java.util.Set;
import java.util.UUID;

/**
 * Captures and restores the vanilla structure-template representation of a
 * build.  The byte representation is deliberately not wrapped in a mod-specific
 * format: it is the same compressed NBT accepted and produced by vanilla
 * structure tooling and by {@code repo.SnapshotStore}.
 *
 * <p>All methods which read or change a level require the server thread.  A
 * restore parses the complete snapshot, checks its dimensions and entity data,
 * and only then clears the destination.</p>
 */
public final class BuildSnapshot {
    /** Maximum compressed bytes accepted from a repository or supplied by a caller. */
    public static final int MAX_COMPRESSED_BYTES = 16 * 1024 * 1024;
    /**
     * A full 64×256×64 structure can contain over a million block records.
     * Use vanilla's uncompressed NBT quota rather than the smaller network
     * quota, while retaining a hard upper bound for hostile input.
     */
    public static final int MAX_NBT_BYTES = NbtAccounter.UNCOMPRESSED_NBT_QUOTA;
    public static final int MAX_SNAPSHOT_BYTES = MAX_COMPRESSED_BYTES;
    public static final int MAX_UNCOMPRESSED_BYTES = MAX_NBT_BYTES;
    /** Dense exports need a separate bound because explicit air records are larger. */
    public static final int MAX_EXPORT_NBT_BYTES = 512 * 1024 * 1024;
    public static final int MAX_EXPORT_COMPRESSED_BYTES = 128 * 1024 * 1024;
    /**
     * Task 35 (GitHub issue #7): the largest footprint per horizontal axis
     * (X or Z) of a capturable or restorable region.  Variable pool bounds
     * may grow up to this footprint; the legacy shared region stays 64 × 64.
     */
    public static final int MAX_FOOTPRINT = 256;
    /**
     * Task 35: the largest block volume which can be captured or restored in
     * one operation, sized for the largest supported dimensions: the maximum
     * footprint on both horizontal axes over the full 256-block dimension
     * height (the legacy 64 × 256 × 64 region fits with room to spare).  A
     * region's height beyond the dimension is refused separately by the
     * dimension Y-range check; the dense-export quotas stay as they are —
     * explicit air records multiply the record count and are bounded by
     * {@link #MAX_EXPORT_NBT_BYTES} instead.
     */
    public static final int MAX_BLOCK_VOLUME = MAX_FOOTPRINT
            * WorkspaceLayout.REGION_HEIGHT * MAX_FOOTPRINT;

    private static final String AUTHOR = "git4mc";
    private static final int UPDATE_ALL = 3;
    /**
     * Task 36 (issue #8): entity NBT keys whose values change every tick even
     * though the world itself does not change.  {@code status} re-captures the
     * workspace and compares the bytes with the last commit, so capturing
     * this runtime state verbatim would make two captures of an unchanged
     * world differ byte-wise and the tree would report uncommitted changes
     * forever.
     *
     * <p>Removing a key is behaviour-safe: every corresponding load reads a
     * fresh-state default when the key is absent — {@code Motion} falls back
     * to {@code Vec3.ZERO}, {@code Air} to the maximum air supply, and all
     * other keys in this set to {@code 0} or {@code false} — so a restored
     * entity resumes from exactly the state a capture normalized to.  The
     * normalization deliberately drops transient runtime progress (an item's
     * age, a baby's growth, an arrow's flight time, burning, breathing,
     * knockback invulnerability) while retaining everything which identifies
     * the build: position, rotation, UUID, custom name, and every persistent
     * payload.</p>
     */
    private static final Set<String> VOLATILE_ENTITY_NBT_KEYS = Set.of(
            // Entity.saveWithoutId per-tick runtime state.
            "Motion", "fall_distance", "Fire", "HasVisualFire", "Air", "OnGround",
            "PortalCooldown", "invulnerable_time", "TicksFrozen",
            // AgeableMob growth progress; "Age" is also the per-tick counter
            // of ItemEntity and ExperienceOrb.
            "Age", "ForcedAge", "AgeLocked",
            // AbstractArrow flight counters.
            "life", "shake");
    // Only vanilla air is sparse. Cave air and void air are real palette states
    // and must be retained so a capture/restore round trip does not normalize them.
    private static final List<Block> AIR_BLOCKS = List.of(Blocks.AIR);

    private BuildSnapshot() {
    }

    /**
     * Exact vanilla air only.  Cave air, void air, and modded air-like states
     * satisfy {@link BlockState#isAir()} but are real, distinct blocks; they
     * must never be treated as a synonym for {@link Blocks#AIR}.
     */
    static boolean isExactVanillaAir(BlockState state) {
        return state.getBlock() == Blocks.AIR;
    }

    /**
     * Captures blocks, block entities, and complete non-player entity trees in
     * a region.  Trees which cross the boundary (or whose root vehicle is
     * outside it) are conservatively omitted rather than saved partially.
     */
    public static byte[] capture(Level level, WorkspaceLayout.Region region) {
        return capture(level, region, List.of());
    }

    /**
     * Task 30 (GitHub issue #1): capture which omits the repository's ignored
     * blocks.  The ignored blocks stay in the live world and in already
     * committed snapshots; only this capture leaves them out, exactly like a
     * {@code .gitignore} entry.  An empty or {@code null} list captures every
     * block like {@link #capture(Level, WorkspaceLayout.Region)}.
     */
    public static byte[] capture(Level level, WorkspaceLayout.Region region, List<Block> ignoredBlocks) {
        return capture(level, region, ignoredBlocks, EntityPreset.NONE);
    }

    /**
     * Task 48: region capture with the repository's entity capture preset,
     * validated like the plain region overload above.  A {@code null} preset
     * is treated as {@link EntityPreset#NONE}.
     */
    public static byte[] capture(Level level, WorkspaceLayout.Region region,
            List<Block> ignoredBlocks, EntityPreset entityPreset) {
        Objects.requireNonNull(level, "level");
        Objects.requireNonNull(region, "region");
        requireServerThread(level);
        WorkspaceLayout.validateRegion(level, region);
        return capture(level, region.origin(), region.size(), ignoredBlocks, entityPreset);
    }

    /**
     * Captures blocks, block entities, and complete non-player entity trees in
     * a region.  Trees which cross the boundary (or whose root vehicle is
     * outside it) are conservatively omitted rather than saved partially.
     */
    public static byte[] capture(Level level, BlockPos origin, int width, int height, int length) {
        return capture(level, origin, new Vec3i(width, height, length));
    }

    /**
     * Captures blocks, block entities, and complete non-player entity trees in
     * a region.  Trees which cross the boundary (or whose root vehicle is
     * outside it) are conservatively omitted rather than saved partially.
     */
    public static byte[] capture(Level level, BlockPos origin, Vec3i size) {
        return capture(level, origin, size, List.of());
    }

    /**
     * Task 30 (GitHub issue #1): capture which omits {@code ignoredBlocks}
     * (whole blocks, every state of each listed block) in addition to the
     * exact vanilla air which is never sparse-captured.  A {@code null} list
     * is treated as empty.  The exclusion is applied while scanning the world
     * (the same vanilla mechanism as the air exclusion), so an ignored block
     * and its block entity are omitted together and the dense template never
     * materialises a record for them.
     */
    public static byte[] capture(Level level, BlockPos origin, Vec3i size, List<Block> ignoredBlocks) {
        return capture(level, origin, size, ignoredBlocks, EntityPreset.NONE);
    }

    /**
     * Task 48: capture which additionally applies the repository's entity
     * capture preset ({@code none}, {@code items}, {@code all}) on top of the
     * {@code ignoredBlocks} exclusion: preset-matching entity records are
     * omitted from the new capture while live entities and already committed
     * snapshots stay untouched.  A {@code null} preset is treated as
     * {@link EntityPreset#NONE}.
     */
    public static byte[] capture(Level level, BlockPos origin, Vec3i size,
            List<Block> ignoredBlocks, EntityPreset entityPreset) {
        Objects.requireNonNull(level, "level");
        Objects.requireNonNull(origin, "origin");
        Objects.requireNonNull(size, "size");
        requireServerThread(level);
        validateDimensions(level, origin, size);
        if (level instanceof ServerLevel serverLevel) {
            loadRegionChunks(serverLevel, origin, size);
        }

        return writeTag(captureTemplate(level, origin, size, ignoredBlocks, entityPreset));
    }

    /**
     * Captures a template without materialising one block record for every air
     * position.  Vanilla's exclusion list is applied while scanning the world,
     * rather than after a dense template has already consumed the NBT quota.
     */
    private static CompoundTag captureTemplate(Level level, BlockPos origin, Vec3i size) {
        return captureTemplate(level, origin, size, List.of());
    }

    /**
     * Task 30 (GitHub issue #1): the capture scan with the repository's
     * ignored blocks extended into vanilla's exclusion list.  The restore
     * rollback backup deliberately uses the no-ignore variant above: a
     * rollback must represent every block which is actually present, even the
     * ones the repository currently ignores.
     */
    private static CompoundTag captureTemplate(
            Level level, BlockPos origin, Vec3i size, List<Block> ignoredBlocks
    ) {
        return captureTemplate(level, origin, size, ignoredBlocks, EntityPreset.NONE);
    }

    /**
     * Task 48: the capture scan with the repository's ignored blocks extended
     * into vanilla's exclusion list AND the repository's entity capture preset
     * applied to the captured entity records.  The restore rollback backup
     * deliberately keeps using the policy-free variants above: a rollback
     * must represent every block and every entity which is actually present,
     * even the ones the repository currently ignores or its preset omits.
     */
    private static CompoundTag captureTemplate(
            Level level, BlockPos origin, Vec3i size, List<Block> ignoredBlocks,
            EntityPreset entityPreset
    ) {
        StructureTemplate template = new StructureTemplate();
        template.setAuthor(AUTHOR);
        // The boolean argument includes entities.  StructureTemplate itself
        // excludes Player instances from this list.  Only exact vanilla air is
        // excluded here, so cave air, void air, and modded air-like states are
        // captured as real palette records instead of being normalized away.
        // Task 30: the repository's ignored blocks join the same exclusion
        // list, so fillFromWorld omits both their records and their block
        // entities while scanning the world.
        List<Block> excludedBlocks = new ArrayList<>(AIR_BLOCKS);
        if (ignoredBlocks != null) {
            for (Block ignored : ignoredBlocks) {
                if (!excludedBlocks.contains(ignored)) {
                    excludedBlocks.add(ignored);
                }
            }
        }
        template.fillFromWorld(level, origin, size, true, excludedBlocks);
        // Vanilla cannot register an ordinary block entity on a state that
        // does not host one.  fillFromWorld excludes exact vanilla air, so an
        // entity there would otherwise be dropped silently, while an entity
        // on cave air, void air, or a modded air-like state would be captured
        // but rejected by every restore.  Fail with an actionable error
        // instead of emitting a snapshot no restore can accept.  Task 30: an
        // ignored position is exempt — its block entity is not captured, so
        // it cannot make the snapshot unrestorable.
        validateCapturableBlockEntities(level, origin, size, ignoredBlocks);
        CompoundTag tag = template.save(new CompoundTag());
        // fillFromWorld queries a one-block-expanded area and also visits
        // passengers.  A passenger saved as a top-level entry has no id (its
        // save method intentionally returns false), while a root entity can
        // have a bounding box which crosses the capture boundary.  Keep only
        // complete, loadable root entries; blocks and block entities are not
        // touched by this filter.
        filterCapturedEntities(level, size, tag);
        // Task 48: the repository's entity capture preset omits matching
        // entity records from the new capture.  It runs after the safety
        // filter so every boundary, UUID, rider/vehicle, and incomplete-tree
        // check has already validated the full vanilla capture.
        filterEntitiesByPreset(tag, entityPreset);
        // Task 36 (issue #8): normalize the per-tick entity runtime state
        // which the filter retained, so an unchanged world captures
        // byte-identically and status can compare against the last commit.
        normalizeCapturedEntities(tag);
        // This is the same structural check used by restore.  In particular,
        // do not let a malformed entity record escape capture and fail later.
        validateStructure(tag, size);
        return tag;
    }

    /**
     * Rejects a capture which contains a block entity on a state that cannot
     * host one.  Vanilla registration requires {@code state.hasBlockEntity()},
     * so such an entity could neither be re-placed nor rolled back.  Failing
     * here keeps the destination untouched and names the offending position.
     *
     * <p>Task 30: positions whose block is on the capture's ignore list are
     * exempt — fillFromWorld omits those blocks and their entities together,
     * so such an entity cannot make the emitted snapshot unrestorable.</p>
     */
    static void validateCapturableBlockEntities(
            Level level, BlockPos origin, Vec3i size, List<Block> ignoredBlocks
    ) {
        Objects.requireNonNull(level, "level");
        Objects.requireNonNull(origin, "origin");
        Objects.requireNonNull(size, "size");
        BlockPos max = origin.offset(size.getX() - 1, size.getY() - 1, size.getZ() - 1);
        BlockPos.MutableBlockPos cursor = new BlockPos.MutableBlockPos();
        for (int x = origin.getX(); x <= max.getX(); x++) {
            for (int y = origin.getY(); y <= max.getY(); y++) {
                for (int z = origin.getZ(); z <= max.getZ(); z++) {
                    cursor.set(x, y, z);
                    BlockEntity blockEntity = level.getBlockEntity(cursor);
                    if (blockEntity == null) {
                        continue;
                    }
                    BlockState state = level.getBlockState(cursor);
                    if (ignoredBlocks != null && ignoredBlocks.contains(state.getBlock())) {
                        // Task 30: an ignored block is not captured, and its
                        // entity is not captured with it.
                        continue;
                    }
                    if (!state.hasBlockEntity()) {
                        throw new IllegalStateException("Cannot capture the block entity at "
                                + cursor.toShortString() + " because " + state.getBlock()
                                + " cannot host a block entity; remove it before capturing");
                    }
                    // Restore validates every payload with the same rule, so a
                    // type which is not valid for its state could not be
                    // re-placed or rolled back either.  Fail here instead of
                    // emitting a snapshot no restore can accept.
                    if (!blockEntity.getType().isValid(state)) {
                        throw new IllegalStateException("Cannot capture the block entity at "
                                + cursor.toShortString() + " because " + blockEntity.getType()
                                + " is not valid for " + state.getBlock()
                                + "; remove it before capturing");
                    }
                }
            }
        }
    }

    /**
     * Serializes a structure template using the bounded snapshot format.
     * Zero-sized templates are rejected at this boundary: decode, restore,
     * and export validation all require positive dimensions, and a workspace
     * region always has positive dimensions, so a zero-sized snapshot could
     * never be read back, restored, or exported.
     */
    public static byte[] write(StructureTemplate template) {
        Objects.requireNonNull(template, "template");
        validateBlockVolume(template.getSize());
        CompoundTag tag = template.save(new CompoundTag());
        return writeTag(tag);
    }

    /** Alias for {@link #write(StructureTemplate)}. */
    public static byte[] toBytes(StructureTemplate template) {
        return write(template);
    }

    /**
     * Returns a dense vanilla structure tag suitable for pasting. Repository
     * snapshots stay sparse, but an export must contain explicit air records:
     * vanilla leaves omitted positions untouched when placing a structure.
     * Only exact vanilla air fills omitted positions; retained cave air,
     * void air, and modded air-like records survive unchanged.
     *
     * <p>The dense-export uncompressed quota applies to the fully expanded
     * tag, not to the sparse input, because the explicit air records can
     * multiply the record count by the whole region volume.</p>
     */
    public static CompoundTag exportTag(byte[] data) {
        return exportTag(data, MAX_EXPORT_NBT_BYTES);
    }

    /** {@link #exportTag(byte[])} with an injectable uncompressed limit. */
    static CompoundTag exportTag(byte[] data, int uncompressedLimitBytes) {
        CompoundTag tag = readTag(data);
        Vec3i size = validateStructure(tag, null);
        validatePalettes(tag, BuiltInRegistries.BLOCK);
        addMissingAirBlocks(tag, size);
        // Bound the expanded tag before validating it: the dense record list
        // can be far larger than the sparse snapshot the caller supplied.
        requireUncompressedLimit(tag, uncompressedLimitBytes,
                "Dense schematic export NBT");
        validateStructure(tag, size);
        return tag;
    }

    /** Encodes a dense, gzip-compressed vanilla structure for download. */
    public static byte[] exportSchematic(byte[] data) {
        return exportSchematic(
                data, MAX_EXPORT_COMPRESSED_BYTES, MAX_EXPORT_NBT_BYTES);
    }

    /**
     * {@link #exportSchematic(byte[])} with injectable dense-export limits:
     * the compressed quota bounds the gzip output and the uncompressed quota
     * bounds the fully expanded tag.
     */
    static byte[] exportSchematic(byte[] data, int compressedLimit, int uncompressedLimit) {
        return writeTag(
                exportTag(data, uncompressedLimit), false, compressedLimit, uncompressedLimit);
    }

    /** Reads and quota-checks compressed structure NBT without loading blocks. */
    public static CompoundTag readTag(byte[] data) {
        Objects.requireNonNull(data, "data");
        if (data.length == 0) {
            throw new IllegalArgumentException("Workspace snapshot is empty");
        }
        if (data.length > MAX_COMPRESSED_BYTES) {
            throw new IllegalArgumentException("Workspace snapshot is too large: " + data.length
                    + " bytes (maximum " + MAX_COMPRESSED_BYTES + ")");
        }
        try {
            CompoundTag tag = NbtIo.readCompressed(
                    new ByteArrayInputStream(data), NbtAccounter.create(MAX_NBT_BYTES));
            long nbtSize = tag.sizeInBytes();
            if (nbtSize > MAX_NBT_BYTES) {
                throw new IllegalArgumentException("Workspace snapshot NBT is too large: "
                        + nbtSize + " bytes (maximum " + MAX_NBT_BYTES + ")");
            }
            return tag;
        } catch (IOException e) {
            throw new IllegalArgumentException("Invalid compressed workspace snapshot", e);
        } catch (RuntimeException e) {
            if (e instanceof IllegalArgumentException illegalArgument) {
                throw illegalArgument;
            }
            throw new IllegalArgumentException("Invalid workspace snapshot NBT", e);
        }
    }

    /** Decodes a structure template using the block registry from {@code blocks}. */
    public static StructureTemplate decode(byte[] data, HolderGetter<Block> blocks) {
        return decode(data, blocks, null);
    }

    /** Decodes and checks that a template has exactly the expected dimensions. */
    public static StructureTemplate decode(
            byte[] data, HolderGetter<Block> blocks, Vec3i expectedSize
    ) {
        Objects.requireNonNull(blocks, "blocks");
        Parsed parsed = parse(data, blocks, expectedSize);
        return parsed.template();
    }

    /** Alias for {@link #decode(byte[], HolderGetter)}. */
    public static StructureTemplate read(byte[] data, HolderGetter<Block> blocks) {
        return decode(data, blocks);
    }

    /**
     * Validates a snapshot without changing the level.  In addition to normal
     * structure decoding this checks that every serialized entity can be
     * created and remains inside the snapshot's recorded extent.
     *
     * <p>Task 35: {@code expectedSize} is optional.  A restore places a
     * snapshot at its RECORDED size, so the caller passes {@code null} to
     * accept any positive recorded size (within the footprint and volume
     * ceilings); a non-null size additionally requires exact equality, for
     * callers which still need the fixed-region contract.</p>
     *
     * @return the RECORDED structure size of the snapshot
     */
    public static Vec3i validateSnapshot(
            byte[] data, ServerLevel level, Vec3i expectedSize
    ) {
        Objects.requireNonNull(level, "level");
        requireServerThread(level);
        Parsed parsed = parse(data, level.registryAccess().lookupOrThrow(net.minecraft.core.registries.Registries.BLOCK), expectedSize);
        validateEntities(parsed.tag(), level, parsed.size());
        validateBlockEntityRecords(parsed.tag(), level, BlockPos.ZERO, "snapshot");
        return parsed.size();
    }

    /**
     * Restores a snapshot into a legacy shared-workspace region.  Task 35:
     * like the origin/size overload, the snapshot is placed at its RECORDED
     * size rather than being required to match the region exactly; the region
     * identity, Y range, and world border are still enforced by
     * {@link WorkspaceLayout#validateRegion}.
     */
    public static void restore(
            ServerLevel level, WorkspaceLayout.Region region, byte[] data
    ) {
        Objects.requireNonNull(level, "level");
        Objects.requireNonNull(region, "region");
        requireServerThread(level);
        WorkspaceLayout.validateRegion(level, region);
        restore(level, region.origin(), region.size(), data);
    }

    /**
     * Task 35 (GitHub issue #7): restores a snapshot at its RECORDED size,
     * positioned at {@code origin}.  The snapshot no longer has to match
     * {@code size} exactly: older commits, releases, and exports of any
     * recorded size stay loadable after the repository's bounds changed.
     * {@code size} describes the destination region and is validated like the
     * recorded extent, but every world operation — chunk loading, backup,
     * clear, placement, and the entity sweep — uses the snapshot's own
     * recorded extent at {@code origin}, so a restored snapshot may extend
     * beyond the current region within the dimension Y range, the footprint
     * and volume ceilings, and the destination's world border (the border of
     * the recorded extent is checked by the workspace manager's restore path,
     * which owns the level's border resolution).
     *
     * <p>No block or entity is changed until compressed NBT, block records,
     * dimensions, and entities have all passed validation.  If placement then
     * fails, an in-memory backup is restored on a best-effort basis.  If that
     * rollback itself fails, the original exception carries the rollback
     * failure as suppressed and the region can be partially restored rather
     * than silently left cleared.  Entities which the clear or placement
     * writes spawn as vanilla side effects are swept once the destination
     * state is in place, so a completed restore leaves the restored extent
     * holding exactly the snapshot's blocks and entities — no dropped items
     * or other debris from the replaced state (GitHub issue #5).</p>
     */
    public static void restore(
            ServerLevel level, BlockPos origin, Vec3i size, byte[] data
    ) {
        Objects.requireNonNull(level, "level");
        Objects.requireNonNull(origin, "origin");
        Objects.requireNonNull(size, "size");
        requireServerThread(level);
        validateDimensions(level, origin, size);

        HolderGetter<Block> blocks = level.registryAccess().lookupOrThrow(net.minecraft.core.registries.Registries.BLOCK);
        // Task 35: parse without an expected size — the snapshot is placed at
        // its recorded size, so equality with the destination region is no
        // longer required.  The recorded extent is validated against the
        // level like the destination region is above.
        Parsed parsed = parse(data, blocks, null);
        Vec3i recordedSize = parsed.size();
        validateDimensions(level, origin, recordedSize);
        Set<UUID> snapshotEntityUuids = validateEntities(parsed.tag(), level, recordedSize);
        validateEntityUuidCollisions(level, origin, recordedSize, snapshotEntityUuids);
        validateBlockEntityRecords(parsed.tag(), level, origin, "snapshot");

        // Keep an in-memory backup so a placement failure does not leave the
        // destination cleared.  This deliberately avoids the compressed NBT
        // quota: a valid old build must be recoverable even when its backup is
        // too large to serialize as another snapshot.  The backup covers the
        // recorded extent — exactly what the restore changes.
        loadRegionChunks(level, origin, recordedSize);
        // Use the same entity capture as a normal snapshot.  Besides avoiding
        // duplicate passenger records, this gives rollback exactly the same
        // recursive entity representation as the snapshot being restored.
        CompoundTag backupTag = captureTemplate(level, origin, recordedSize);
        Set<UUID> backupEntityUuids = validateBackupEntities(level, origin, recordedSize, backupTag);
        validateBackupBlockEntities(level, origin, recordedSize, backupTag);
        StructureTemplate backup = new StructureTemplate();
        backup.load(blocks, backupTag);

        try {
            // clearRegion performs the player safety check before its first
            // write.  The backup above contains no players, just as capture
            // does, and clearRegion rejects a region which contains one.
            clearRegion(level, origin, recordedSize);
            // The expected set for the post-restore sweep starts with the
            // snapshot's declared entity UUIDs and gains the UUIDs the
            // insertion actually registered: a snapshot whose NBT carries no
            // explicit UUID makes every load draw a fresh random one, so the
            // validation load and the placement load disagree, and only the
            // inserted UUIDs identify the entities the region really holds.
            Set<UUID> expectedEntityUuids = new HashSet<>(snapshotEntityUuids);
            if (hasContent(parsed.tag())) {
                place(level, origin, parsed.template(), parsed.tag(), expectedEntityUuids);
            }
            // Block writes can spawn entities as vanilla side effects — a
            // replaced redstone wire drops its item synchronously through
            // neighbor updates, for example — and those side effects happen
            // after the entity sweep which precedes the writes, so they would
            // otherwise persist in the region (GitHub issue #5).  Once the
            // destination state is in place, every non-player entity inside
            // the restored extent which the restore did not deliberately
            // place is restore debris and is discarded.
            discardSideEffectEntities(level, origin, recordedSize, expectedEntityUuids);
        } catch (RuntimeException | Error placementFailure) {
            try {
                clearRegion(level, origin, recordedSize);
                Set<UUID> rollbackExpectedUuids = new HashSet<>(backupEntityUuids);
                if (hasContent(backupTag)) {
                    place(level, origin, backup, backupTag, rollbackExpectedUuids);
                }
                // The rollback writes can spawn side-effect entities too;
                // sweep them with the backup's entity UUIDs and the UUIDs
                // the rollback insertion registered as the expected set so
                // a failed restore still ends debris-free.
                discardSideEffectEntities(level, origin, recordedSize, rollbackExpectedUuids);
            } catch (RuntimeException | Error rollbackFailure) {
                // Rollback is best effort.  Preserve the original failure and
                // make a partially-restored region visible to the caller via
                // the suppressed exception rather than hiding either failure.
                placementFailure.addSuppressed(rollbackFailure);
            }
            throw placementFailure;
        }
    }

    /**
     * Refuse a destructive restore if any entity which would be discarded is
     * absent from the backup.  Normal captures deliberately omit entities that
     * cross a boundary or cannot be loaded, but a rollback must not silently
     * lose those entities.
     *
     * @return the UUID of every root and passenger in the backup, which is
     *         also the set of entities a rollback deliberately re-places
     */
    private static Set<UUID> validateBackupEntities(
            ServerLevel level, BlockPos origin, Vec3i size, CompoundTag backupTag
    ) {
        Set<UUID> backedUpIds = new HashSet<>();
        for (int i = 0; i < optionalList(backupTag, "entities").size(); i++) {
            CompoundTag info = requiredCompoundElement(
                    requiredList(backupTag, "entities"), i, "entity");
            Entity entity = loadEntity(info, level, BlockPos.ZERO);
            if (entity == null) {
                throw new IllegalStateException("Workspace backup contains an invalid entity");
            }
            entity.getSelfAndPassengers().forEach(part -> backedUpIds.add(part.getUUID()));
        }

        List<Entity> current = level.getEntities(
                (Entity) null, bounds(origin, size), entity -> !(entity instanceof Player));
        for (Entity entity : current) {
            if (!backedUpIds.contains(entity.getUUID())) {
                throw new IllegalStateException("Cannot restore workspace because entity "
                        + entity.getStringUUID() + " cannot be captured completely; "
                        + "refusing to discard it");
            }
        }
        return backedUpIds;
    }

    /**
     * Validates every serialized block-entity payload against every palette
     * which could supply its block state.  A multi-palette template may choose
     * different states for the same index, so checking only one palette can
     * hide an invalid payload which vanilla would silently drop.
     *
     * @return relative block positions which have a block-entity payload
     */
    private static Set<String> validateBlockEntityRecords(
            CompoundTag tag, ServerLevel level, BlockPos origin, String description
    ) {
        Set<String> positions = new HashSet<>();
        List<ListTag> palettes = paletteLists(tag);
        HolderGetter<Block> blocks = level.registryAccess().lookupOrThrow(Registries.BLOCK);
        ListTag blockRecords = optionalList(tag, "blocks");
        for (int i = 0; i < blockRecords.size(); i++) {
            CompoundTag block = requiredCompoundElement(blockRecords, i, "block");
            if (!block.contains("nbt")) {
                continue;
            }
            ListTag pos = requiredList(block, "pos");
            int x = requiredInt(pos, 0, "block x");
            int y = requiredInt(pos, 1, "block y");
            int z = requiredInt(pos, 2, "block z");
            positions.add(x + ":" + y + ":" + z);
            int stateIndex = block.getInt("state").orElseThrow(
                    () -> new IllegalArgumentException("Workspace block is missing its palette state"));
            if (palettes.isEmpty()) {
                throw new IllegalArgumentException("Workspace " + description
                        + " has a block entity but no palette");
            }
            CompoundTag nbt = requiredCompound(block, "nbt");
            BlockPos absolute = origin.offset(x, y, z);
            for (int paletteIndex = 0; paletteIndex < palettes.size(); paletteIndex++) {
                ListTag palette = palettes.get(paletteIndex);
                if (stateIndex < 0 || stateIndex >= palette.size()) {
                    throw new IllegalArgumentException("Workspace " + description
                            + " has an invalid palette index");
                }
                BlockState state = readPaletteState(
                        blocks, requiredCompoundElement(palette, stateIndex, "palette entry"),
                        description + " palette " + paletteIndex);
                if (!state.hasBlockEntity()) {
                    throw new IllegalArgumentException("Workspace " + description
                            + " cannot register a block entity on " + state.getBlock());
                }
                try {
                    BlockEntity blockEntity = BlockEntity.loadStatic(
                            absolute, state, nbt.copy(), level.registryAccess());
                    if (blockEntity == null || !blockEntity.getType().isValid(state)) {
                        throw new IllegalArgumentException("Workspace " + description
                                + " contains an incompatible block entity for " + state.getBlock());
                    }
                } catch (IllegalArgumentException e) {
                    throw e;
                } catch (RuntimeException e) {
                    throw new IllegalArgumentException("Workspace " + description
                            + " contains an invalid block entity", e);
                }
            }
        }
        return positions;
    }

    /** Ensure every block entity which will be cleared has a loadable backup. */
    private static void validateBackupBlockEntities(
            ServerLevel level, BlockPos origin, Vec3i size, CompoundTag backupTag
    ) {
        Set<String> backedUpPositions = validateBlockEntityRecords(
                backupTag, level, origin, "backup");

        BlockPos max = origin.offset(size.getX() - 1, size.getY() - 1, size.getZ() - 1);
        BlockPos.MutableBlockPos cursor = new BlockPos.MutableBlockPos();
        for (int x = origin.getX(); x <= max.getX(); x++) {
            for (int y = origin.getY(); y <= max.getY(); y++) {
                for (int z = origin.getZ(); z <= max.getZ(); z++) {
                    cursor.set(x, y, z);
                    if (level.getBlockEntity(cursor) != null) {
                        String relative = (x - origin.getX()) + ":" + (y - origin.getY())
                                + ":" + (z - origin.getZ());
                        if (!backedUpPositions.contains(relative)) {
                            throw new IllegalStateException("Cannot restore workspace because block entity at "
                                    + cursor.toShortString() + " has no loadable backup");
                        }
                    }
                }
            }
        }
    }

    /** Alias for {@link #restore(ServerLevel, BlockPos, Vec3i, byte[])}. */
    public static void restoreSnapshot(
            ServerLevel level, BlockPos origin, Vec3i size, byte[] data
    ) {
        restore(level, origin, size, data);
    }

    /**
     * Clears all blocks, block entities, and non-player entities in a bounded
     * region.  Players are never removed; a region containing one is rejected
     * before any write so restoration cannot drop a player into the void.
     * A vehicle/passenger tree which crosses the region boundary is never
     * broken apart either: discarding only part of such a tree would silently
     * orphan the rest, so the whole clear is refused before its first write.
     * Entities which the block writes spawn as vanilla side effects — dropped
     * items from a replaced redstone wire, for example — are swept after the
     * writes, so the region is guaranteed empty of non-player entities when
     * the clear returns.
     */
    public static void clearRegion(ServerLevel level, BlockPos origin, Vec3i size) {
        Objects.requireNonNull(level, "level");
        Objects.requireNonNull(origin, "origin");
        Objects.requireNonNull(size, "size");
        requireServerThread(level);
        validateDimensions(level, origin, size);
        loadRegionChunks(level, origin, size);

        AABB bounds = bounds(origin, size);
        List<Entity> players = level.getEntities(
                (Entity) null, bounds, entity -> entity instanceof Player);
        if (!players.isEmpty()) {
            throw new IllegalStateException("Cannot clear workspace region while a player is inside it");
        }
        List<Entity> entities = level.getEntities(
                (Entity) null, bounds, entity -> !(entity instanceof Player));
        // Refuse to break a cross-boundary entity tree before the first discard.
        validateDiscardedEntityTrees(entities, bounds);
        // Copy the result before discarding entities; entity removal can affect
        // the level's entity lookup while the list is being iterated.
        for (Entity entity : List.copyOf(entities)) {
            entity.discard();
        }

        BlockPos max = origin.offset(size.getX() - 1, size.getY() - 1, size.getZ() - 1);
        BlockPos.MutableBlockPos cursor = new BlockPos.MutableBlockPos();
        for (int x = origin.getX(); x <= max.getX(); x++) {
            for (int y = origin.getY(); y <= max.getY(); y++) {
                for (int z = origin.getZ(); z <= max.getZ(); z++) {
                    cursor.set(x, y, z);
                    BlockState state = level.getBlockState(cursor);
                    // Cave air, void air, and modded air-like states are air for
                    // physics but are not exact vanilla air.  A sparse restore
                    // leaves omitted positions as whatever this clear produced,
                    // so every non-vanilla-air state must be replaced.
                    if (!isExactVanillaAir(state)) {
                        boolean wrote = level.setBlock(
                                cursor, Blocks.AIR.defaultBlockState(), UPDATE_ALL);
                        // LevelChunk short-circuits an air write in an all-air
                        // section and returns false without changing the block.
                        // A false result is only acceptable once the position
                        // holds air; a leftover solid block is a real clear
                        // failure and must abort before anything is placed.
                        if (!wrote && !level.getBlockState(cursor).isAir()) {
                            throw new IllegalStateException(
                                    "Could not clear workspace block at " + cursor.toShortString());
                        }
                    }
                    // Also cover the unusual case of a block entity left on an
                    // already-air block.
                    if (level.getBlockEntity(cursor) != null) {
                        level.removeBlockEntity(cursor);
                    }
                }
            }
        }
        // A block write can spawn entities as a vanilla side effect — a
        // removed support makes a neighbor redstone wire drop its item
        // synchronously through neighbor updates, for example — and those
        // spawns happen after the entity sweep above.  The clear contract is
        // that no non-player entity remains afterwards, so sweep the
        // side-effect debris before returning (GitHub issue #5).
        discardSideEffectEntities(level, origin, size, Set.of());
    }

    /**
     * Discards every non-player entity inside the region which the operation
     * did not deliberately place.  Block writes during a clear or a placement
     * can spawn entities as vanilla side effects, and those spawns happen
     * after the entity sweep which precedes the writes, so they would
     * otherwise persist in the region.  Players are never discarded, matching
     * the clear's treatment of them.
     *
     * @param expectedUuids the UUID of every entity the operation deliberately
     *                      placed inside the region; every other non-player
     *                      entity whose bounding box intersects the region is
     *                      side-effect debris and is discarded
     */
    private static void discardSideEffectEntities(
            ServerLevel level, BlockPos origin, Vec3i size, Set<UUID> expectedUuids
    ) {
        AABB bounds = bounds(origin, size);
        // Copy the result before discarding entities; entity removal can
        // affect the level's entity lookup while the list is being iterated.
        List<Entity> entities = List.copyOf(level.getEntities(
                (Entity) null, bounds, entity -> !(entity instanceof Player)));
        for (Entity entity : entities) {
            // An already-removed entity needs no second discard; entity
            // removal cascades into passengers and the level's bookkeeping.
            if (entity.isRemoved() || expectedUuids.contains(entity.getUUID())) {
                continue;
            }
            entity.discard();
        }
    }

    /**
     * Refuses a clear which would discard only part of a vehicle/passenger
     * tree.  Every queried entity is traced to the root of its ride tree; if
     * any member of that tree lies outside the region — or is a player, which
     * clearing never discards — the tree crosses the boundary and discarding
     * the inside part would silently orphan the outside part.  The clear is
     * rejected as a whole so the region is left completely untouched, using
     * the same whole-tree boundary model capture applies to entities.
     */
    private static void validateDiscardedEntityTrees(List<Entity> queried, AABB bounds) {
        Set<UUID> checkedRoots = new HashSet<>();
        for (Entity entity : queried) {
            Entity root = entity;
            while (root.getVehicle() != null) {
                root = root.getVehicle();
            }
            if (!checkedRoots.add(root.getUUID())) {
                continue;
            }
            for (Entity member : root.getSelfAndPassengers().toList()) {
                boolean discardedByClear = !(member instanceof Player)
                        && bounds.intersects(member.getBoundingBox());
                if (!discardedByClear) {
                    throw new IllegalStateException(
                            "Cannot clear workspace region because the entity tree rooted at "
                                    + root.getStringUUID() + " crosses the region boundary; "
                                    + "move or remove the complete tree before clearing");
                }
            }
        }
    }

    /** Synchronously loads all chunks touched by a region. */
    public static void loadRegionChunks(ServerLevel level, BlockPos origin, Vec3i size) {
        Objects.requireNonNull(level, "level");
        Objects.requireNonNull(origin, "origin");
        Objects.requireNonNull(size, "size");
        requireServerThread(level);
        validateDimensions(level, origin, size);
        BlockPos max = origin.offset(size.getX() - 1, size.getY() - 1, size.getZ() - 1);
        int minChunkX = Math.floorDiv(origin.getX(), 16);
        int minChunkZ = Math.floorDiv(origin.getZ(), 16);
        int maxChunkX = Math.floorDiv(max.getX(), 16);
        int maxChunkZ = Math.floorDiv(max.getZ(), 16);
        for (int chunkX = minChunkX; chunkX <= maxChunkX; chunkX++) {
            for (int chunkZ = minChunkZ; chunkZ <= maxChunkZ; chunkZ++) {
                loadChunk(level.getChunkSource(), chunkX, chunkZ);
            }
        }
    }

    /** Loads one full chunk synchronously and rejects a vanished/failed load. */
    static void loadChunk(ChunkSource chunkSource, int chunkX, int chunkZ) {
        Objects.requireNonNull(chunkSource, "chunkSource");
        LevelChunk chunk = chunkSource.getChunk(chunkX, chunkZ, true);
        if (chunk == null) {
            throw new IllegalStateException("Could not load workspace chunk "
                    + chunkX + ", " + chunkZ);
        }
    }

    private static Parsed parse(
            byte[] data, HolderGetter<Block> blocks, Vec3i expectedSize
    ) {
        CompoundTag tag = readTag(data);
        Vec3i size = validateStructure(tag, expectedSize);
        // NbtUtils.readBlockState deliberately falls back to air for an unknown
        // id.  That is useful to vanilla's lenient loader, but it must not turn
        // a malformed snapshot into a valid, different build.  Check every
        // supplied palette (including a legacy palette ignored by vanilla when
        // palettes is present) before invoking that loader.
        validatePalettes(tag, blocks);
        final StructureTemplate template;
        try {
            template = new StructureTemplate();
            template.load(blocks, tag);
        } catch (RuntimeException e) {
            throw new IllegalArgumentException("Invalid workspace structure template", e);
        }
        if (!size.equals(template.getSize())) {
            throw new IllegalArgumentException("Workspace structure dimensions do not match its size tag");
        }
        return new Parsed(tag, template, size);
    }

    /** Validates the parts of the vanilla format which affect bounded placement. */
    static Vec3i validateStructure(CompoundTag tag, Vec3i expectedSize) {
        ListTag sizeList = requiredList(tag, "size");
        if (sizeList.size() != 3) {
            throw new IllegalArgumentException("Workspace snapshot size must contain three integers");
        }
        int width = requiredInt(sizeList, 0, "size x");
        int height = requiredInt(sizeList, 1, "size y");
        int length = requiredInt(sizeList, 2, "size z");
        if (width <= 0 || height <= 0 || length <= 0) {
            throw new IllegalArgumentException("Workspace snapshot dimensions must be positive");
        }
        Vec3i size = new Vec3i(width, height, length);
        validateBlockVolume(size);
        if (expectedSize != null && !expectedSize.equals(size)) {
            throw new IllegalArgumentException("Workspace snapshot dimensions " + size
                    + " do not match region dimensions " + expectedSize);
        }

        ListTag blocks = optionalList(tag, "blocks");
        ListTag palettes = optionalList(tag, "palettes");
        ListTag palette = optionalList(tag, "palette");
        List<Integer> paletteSizes = new java.util.ArrayList<>();
        List<String> paletteNames = new java.util.ArrayList<>();
        // Newer structure files use palettes, while older files use palette.
        // If a caller supplies both, neither representation may be ignored:
        // every one of them must be able to resolve the serialized state index.
        if (tag.contains("palettes")) {
            for (int i = 0; i < palettes.size(); i++) {
                paletteSizes.add(requiredListElement(palettes, i, "palette").size());
                paletteNames.add("palette " + i);
            }
        }
        if (tag.contains("palette")) {
            paletteSizes.add(palette.size());
            paletteNames.add("legacy palette");
        }
        if (!blocks.isEmpty() && paletteSizes.isEmpty()) {
            throw new IllegalArgumentException("Workspace snapshot has blocks but no palette");
        }
        // An explicitly empty modern palette list must not be rescued by a
        // legacy palette which vanilla itself would ignore.
        if (!blocks.isEmpty() && tag.contains("palettes") && palettes.isEmpty()) {
            throw new IllegalArgumentException("Workspace snapshot has an empty palettes list");
        }

        java.util.Set<String> positions = new java.util.HashSet<>();
        for (int i = 0; i < blocks.size(); i++) {
            CompoundTag block = requiredCompoundElement(blocks, i, "block");
            ListTag pos = requiredList(block, "pos");
            if (pos.size() != 3) {
                throw new IllegalArgumentException("Workspace block position must contain three integers");
            }
            int x = requiredInt(pos, 0, "block x");
            int y = requiredInt(pos, 1, "block y");
            int z = requiredInt(pos, 2, "block z");
            checkRelativePosition(x, y, z, size, "block");
            if (!positions.add(x + ":" + y + ":" + z)) {
                throw new IllegalArgumentException("Workspace snapshot contains duplicate block positions");
            }
            if (block.contains("nbt")) {
                requiredCompound(block, "nbt");
            }
            int state = block.getInt("state").orElseThrow(
                    () -> new IllegalArgumentException("Workspace block is missing its palette state"));
            if (state < 0) {
                throw new IllegalArgumentException("Workspace block palette index is out of range: " + state);
            }
            // A multi-palette structure uses the same state index in every
            // supplied palette.  Checking only the first palette lets a
            // malformed later palette produce an invalid block state.
            for (int paletteIndex = 0; paletteIndex < paletteSizes.size(); paletteIndex++) {
                if (state >= paletteSizes.get(paletteIndex)) {
                    throw new IllegalArgumentException("Workspace block palette index " + state
                            + " is out of range for " + paletteNames.get(paletteIndex));
                }
            }
        }

        ListTag entities = optionalList(tag, "entities");
        for (int i = 0; i < entities.size(); i++) {
            CompoundTag entity = requiredCompoundElement(entities, i, "entity");
            ListTag pos = requiredList(entity, "pos");
            if (pos.size() != 3) {
                throw new IllegalArgumentException("Workspace entity position must contain three numbers");
            }
            double x = requiredDouble(pos, 0, "entity x");
            double y = requiredDouble(pos, 1, "entity y");
            double z = requiredDouble(pos, 2, "entity z");
            checkRelativePosition(x, y, z, size, "entity");
            requiredCompound(entity, "nbt");
            if (entity.contains("blockPos")) {
                ListTag blockPos = requiredList(entity, "blockPos");
                if (blockPos.size() != 3) {
                    throw new IllegalArgumentException("Workspace entity blockPos must contain three integers");
                }
                checkRelativePosition(
                        requiredInt(blockPos, 0, "entity block x"),
                        requiredInt(blockPos, 1, "entity block y"),
                        requiredInt(blockPos, 2, "entity block z"),
                        size, "entity block");
            }
        }
        return size;
    }

    /**
     * Returns every palette representation supplied by a structure tag.  The
     * modern representation is not allowed to hide a malformed legacy one.
     */
    private static List<ListTag> paletteLists(CompoundTag tag) {
        List<ListTag> result = new ArrayList<>();
        if (tag.contains("palettes")) {
            ListTag palettes = requiredList(tag, "palettes");
            for (int i = 0; i < palettes.size(); i++) {
                result.add(requiredListElement(palettes, i, "palette"));
            }
        }
        if (tag.contains("palette")) {
            result.add(requiredList(tag, "palette"));
        }
        return result;
    }

    /** Strictly decodes palette entries before vanilla's lenient loader sees them. */
    private static void validatePalettes(CompoundTag tag, HolderGetter<Block> blocks) {
        List<ListTag> palettes = paletteLists(tag);
        for (int paletteIndex = 0; paletteIndex < palettes.size(); paletteIndex++) {
            ListTag palette = palettes.get(paletteIndex);
            for (int stateIndex = 0; stateIndex < palette.size(); stateIndex++) {
                CompoundTag entry = requiredCompoundElement(palette, stateIndex, "palette entry");
                readPaletteState(blocks, entry, "palette " + paletteIndex + " entry " + stateIndex);
            }
        }
    }

    /**
     * NbtUtils.readBlockState intentionally maps an unknown id to air and
     * ignores bad properties.  Validate those fields explicitly so malformed
     * input cannot be silently changed into a different block state.
     */
    private static BlockState readPaletteState(
            HolderGetter<Block> blocks, CompoundTag entry, String description
    ) {
        String id = entry.getString("id").orElseThrow(
                () -> new IllegalArgumentException("Workspace " + description + " is missing its block id"));
        final Identifier identifier;
        try {
            identifier = Identifier.tryParse(id);
        } catch (RuntimeException e) {
            throw new IllegalArgumentException("Workspace " + description + " has an invalid block id", e);
        }
        if (identifier == null) {
            throw new IllegalArgumentException("Workspace " + description + " has an invalid block id: " + id);
        }

        final Block block;
        try {
            block = blocks.get(ResourceKey.create(Registries.BLOCK, identifier))
                    .map(holder -> holder.value())
                    .orElseThrow(() -> new IllegalArgumentException(
                            "Workspace " + description + " contains unknown block " + id));
        } catch (IllegalArgumentException e) {
            throw e;
        } catch (RuntimeException e) {
            throw new IllegalArgumentException("Workspace " + description + " has an invalid block id", e);
        }

        CompoundTag properties = null;
        if (entry.contains("properties")) {
            if (!(entry.get("properties") instanceof CompoundTag compound)) {
                throw new IllegalArgumentException("Workspace " + description + " properties must be a compound");
            }
            properties = compound;
        }
        if (properties != null) {
            for (String name : properties.keySet()) {
                Property<?> property = block.getStateDefinition().getProperty(name);
                if (property == null) {
                    throw new IllegalArgumentException(
                            "Workspace " + description + " contains unknown property " + name);
                }
                String value = properties.getString(name).orElseThrow(
                        () -> new IllegalArgumentException(
                                "Workspace " + description + " property " + name + " must be a string"));
                if (property.getValue(value).isEmpty()) {
                    throw new IllegalArgumentException(
                            "Workspace " + description + " has invalid value for property " + name);
                }
            }
        }

        try {
            BlockState state = NbtUtils.readBlockState(blocks, entry);
            if (state.getBlock() != block) {
                throw new IllegalArgumentException("Workspace " + description + " could not be decoded");
            }
            return state;
        } catch (IllegalArgumentException e) {
            throw e;
        } catch (RuntimeException e) {
            throw new IllegalArgumentException("Workspace " + description + " could not be decoded", e);
        }
    }

    /**
     * Removes entity records which cannot be restored as complete entity
     * trees.  Vanilla's world scanner includes passengers and looks one block
     * beyond the requested region, so this filtering is required even though
     * the block scan itself is bounded.
     */
    static void filterCapturedEntities(Level level, Vec3i size, CompoundTag tag) {
        if (!tag.contains("entities")) {
            return;
        }
        ListTag retained = new ListTag();
        ListTag entities = requiredList(tag, "entities");
        for (int i = 0; i < entities.size(); i++) {
            try {
                CompoundTag entityInfo = requiredCompoundElement(entities, i, "entity");
                CompoundTag entityNbt = requiredCompound(entityInfo, "nbt");
                // Entity.save returns false for passengers.  Vanilla nevertheless
                // adds their top-level StructureEntityInfo with empty NBT.
                if (entityNbt.getString("id").orElse("").isBlank()) {
                    continue;
                }
                checkCapturedEntityPosition(entityInfo, size);
                Entity entity = loadEntity(entityInfo, level, BlockPos.ZERO);
                validateLoadedEntity(
                        entity, BlockPos.ZERO, size, serializedEntityCount(entityNbt));
                retained.add(entityInfo);
            } catch (RuntimeException ignored) {
                // A malformed or unloadable modded entity must not make an
                // otherwise valid block capture unusable.  Dropping the whole
                // root entry also avoids silently retaining only part of a
                // rider tree.
            }
        }
        tag.put("entities", retained);
    }

    /**
     * Task 48: applies the repository's entity capture preset to the captured
     * entity records.  Runs after {@link #filterCapturedEntities}, so every
     * boundary, UUID, rider/vehicle, and incomplete-tree safety check has
     * already validated the full vanilla capture; preset filtering only ever
     * removes records, which keeps every retained tree complete and valid.
     *
     * <p>{@link EntityPreset#NONE} changes nothing.  {@link EntityPreset#ALL}
     * drops every root record — players are never captured in the first
     * place, so they remain excluded unconditionally.  {@link
     * EntityPreset#ITEMS} drops dropped-item-entity roots and item entities
     * nested as passengers, while the rest of each rider tree survives.
     * Live entities are never touched and old snapshots containing entities
     * still restore normally: this is capture policy only.</p>
     */
    static void filterEntitiesByPreset(CompoundTag tag, EntityPreset preset) {
        if (preset == null || preset == EntityPreset.NONE || !tag.contains("entities")) {
            return;
        }
        ListTag entities = requiredList(tag, "entities");
        ListTag retained = new ListTag();
        for (int i = 0; i < entities.size(); i++) {
            CompoundTag entityInfo = requiredCompoundElement(entities, i, "entity");
            CompoundTag entityNbt = requiredCompound(entityInfo, "nbt");
            if (!omittedByPreset(entityNbt, preset)) {
                retained.add(entityInfo);
            }
        }
        tag.put("entities", retained);
    }

    /**
     * Task 48: whether one entity record (root or nested passenger) is
     * omitted by the preset.  A nested passenger matching the preset is
     * removed from its parent's {@code Passengers} list in place — the
     * remaining rider tree stays complete — and the parent itself survives
     * unless it matches too.  Runs only on records the safety filter already
     * validated, so the required-element readers cannot meet malformed
     * structure here.
     */
    private static boolean omittedByPreset(CompoundTag entityNbt, EntityPreset preset) {
        if (preset == EntityPreset.ALL) {
            return true;
        }
        String id = entityNbt.getString("id").orElse("");
        if (EntityPreset.ITEM_ENTITY_ID.equals(id)) {
            return true;
        }
        if (entityNbt.contains("Passengers")) {
            ListTag passengers = requiredList(entityNbt, "Passengers");
            ListTag retained = new ListTag();
            boolean changed = false;
            for (int i = 0; i < passengers.size(); i++) {
                CompoundTag passenger = requiredCompoundElement(passengers, i, "passenger");
                if (omittedByPreset(passenger, preset)) {
                    changed = true;
                } else {
                    retained.add(passenger);
                }
            }
            if (changed) {
                entityNbt.put("Passengers", retained);
            }
        }
        return false;
    }

    /**
     * Task 36 (issue #8): strips {@link #VOLATILE_ENTITY_NBT_KEYS} from every
     * retained entity record so two captures of an unchanged world produce
     * identical bytes.  Runs after {@link #filterCapturedEntities}, which has
     * already validated that each record carries an {@code nbt} compound and
     * a well-formed (possibly nested) {@code Passengers} tree, so this walk
     * cannot meet malformed structure.  The same keys are stripped inside
     * passenger NBT because passengers store their own runtime state there.
     */
    static void normalizeCapturedEntities(CompoundTag tag) {
        if (!tag.contains("entities")) {
            return;
        }
        ListTag entities = requiredList(tag, "entities");
        for (int i = 0; i < entities.size(); i++) {
            CompoundTag entityInfo = requiredCompoundElement(entities, i, "entity");
            normalizeEntityNbt(requiredCompound(entityInfo, "nbt"));
        }
    }

    private static void normalizeEntityNbt(CompoundTag entityNbt) {
        VOLATILE_ENTITY_NBT_KEYS.forEach(entityNbt::remove);
        if (entityNbt.contains("Passengers")) {
            ListTag passengers = requiredList(entityNbt, "Passengers");
            for (int i = 0; i < passengers.size(); i++) {
                normalizeEntityNbt(requiredCompoundElement(passengers, i, "passenger"));
            }
        }
    }

    private static void checkCapturedEntityPosition(CompoundTag entityInfo, Vec3i size) {
        ListTag pos = requiredList(entityInfo, "pos");
        if (pos.size() != 3) {
            throw new IllegalArgumentException("Workspace entity position must contain three numbers");
        }
        checkRelativePosition(
                requiredDouble(pos, 0, "entity x"),
                requiredDouble(pos, 1, "entity y"),
                requiredDouble(pos, 2, "entity z"), size, "entity");
        if (entityInfo.contains("blockPos")) {
            ListTag blockPos = requiredList(entityInfo, "blockPos");
            if (blockPos.size() != 3) {
                throw new IllegalArgumentException("Workspace entity blockPos must contain three integers");
            }
            checkRelativePosition(
                    requiredInt(blockPos, 0, "entity block x"),
                    requiredInt(blockPos, 1, "entity block y"),
                    requiredInt(blockPos, 2, "entity block z"), size, "entity block");
        }
    }

    /**
     * Creates entities temporarily, without adding them to the level, to
     * validate them.  Every root and passenger UUID is collected so a
     * duplicate within the incoming snapshot is rejected here, before any
     * destructive work: insertion would otherwise refuse the second tree (or
     * silently drop it), which is only discovered after the region was
     * already cleared.
     *
     * @return the UUID of every root and passenger in the snapshot
     */
    private static Set<UUID> validateEntities(CompoundTag tag, ServerLevel level, Vec3i size) {
        ListTag entities = optionalList(tag, "entities");
        Set<UUID> uuids = new HashSet<>();
        for (int i = 0; i < entities.size(); i++) {
            CompoundTag entityInfo = requiredCompoundElement(entities, i, "entity");
            CompoundTag entityNbt = requiredCompound(entityInfo, "nbt");
            try {
                Entity entity = loadEntity(entityInfo, level, BlockPos.ZERO);
                validateLoadedEntity(
                        entity, BlockPos.ZERO, size, serializedEntityCount(entityNbt));
                for (Entity part : entity.getSelfAndPassengers().toList()) {
                    if (!uuids.add(part.getUUID())) {
                        throw new IllegalArgumentException(
                                "Workspace snapshot contains a duplicate entity UUID: "
                                        + part.getStringUUID());
                    }
                }
            } catch (IllegalArgumentException e) {
                throw e;
            } catch (RuntimeException e) {
                throw new IllegalArgumentException("Workspace snapshot contains an invalid entity", e);
            }
        }
        return uuids;
    }

    /**
     * Rejects a restore before the region is cleared if a snapshot entity UUID
     * is already used by a live entity which clearing will not discard.  The
     * clear discards every non-player entity inside the region, so a collision
     * with one of those is harmless — the UUID is freed before insertion.  A
     * collision with a player (never discarded) or with an entity outside the
     * region (which survives the clear) would otherwise only surface during
     * insertion, after the destination had already been cleared and rolled
     * back; catching it here keeps the destination untouched.
     */
    private static void validateEntityUuidCollisions(
            ServerLevel level, BlockPos origin, Vec3i size, Set<UUID> snapshotUuids
    ) {
        if (snapshotUuids.isEmpty()) {
            return;
        }
        AABB bounds = bounds(origin, size);
        Set<UUID> discarded = new HashSet<>();
        for (Entity entity : level.getEntities(
                (Entity) null, bounds, entity -> !(entity instanceof Player))) {
            discarded.add(entity.getUUID());
        }
        for (UUID uuid : snapshotUuids) {
            Entity live = level.getEntity(uuid);
            if (live != null && !discarded.contains(uuid)) {
                throw new IllegalStateException("Cannot restore workspace because entity UUID "
                        + uuid + " is already used by an entity which clearing will not discard");
            }
        }
    }

    /**
     * Loads one root entity and all of its passengers.  Unlike vanilla's
     * StructureTemplate entity placement, this does not remove the root UUID.
     * {@code origin} is zero for relative template coordinates and the actual
     * destination origin during placement.
     */
    static Entity loadEntity(CompoundTag entityInfo, Level level, BlockPos origin) {
        CompoundTag entityNbt = requiredCompound(entityInfo, "nbt").copy();
        ListTag pos = requiredList(entityInfo, "pos");
        if (pos.size() != 3) {
            throw new IllegalArgumentException("Workspace entity position must contain three numbers");
        }
        double x = origin.getX() + requiredDouble(pos, 0, "entity x");
        double y = origin.getY() + requiredDouble(pos, 1, "entity y");
        double z = origin.getZ() + requiredDouble(pos, 2, "entity z");
        // Passenger NBT stores the vehicle's position, not necessarily the
        // passenger's own position.  Remember the serialized root position so
        // that the whole passenger tree can be translated after loading.
        double serializedX = 0;
        double serializedY = 0;
        double serializedZ = 0;
        if (entityNbt.contains("Pos")) {
            ListTag serializedPos = requiredList(entityNbt, "Pos");
            if (serializedPos.size() != 3) {
                throw new IllegalArgumentException("Workspace entity Pos must contain three numbers");
            }
            serializedX = requiredDouble(serializedPos, 0, "serialized entity x");
            serializedY = requiredDouble(serializedPos, 1, "serialized entity y");
            serializedZ = requiredDouble(serializedPos, 2, "serialized entity z");
        }
        // Keep the root and its block attachment at the destination while
        // loading.  This is important for paintings and other block-attached
        // entities, whose loader validates block_pos against their position.
        entityNbt.put("Pos", doubleList(x, y, z));
        if (entityInfo.contains("blockPos")) {
            ListTag blockPos = requiredList(entityInfo, "blockPos");
            if (blockPos.size() != 3) {
                throw new IllegalArgumentException("Workspace entity blockPos must contain three integers");
            }
            BlockPos absoluteBlockPos = origin.offset(
                    requiredInt(blockPos, 0, "entity block x"),
                    requiredInt(blockPos, 1, "entity block y"),
                    requiredInt(blockPos, 2, "entity block z"));
            TagValueOutput output = TagValueOutput.createWithContext(
                    ProblemReporter.DISCARDING, level.registryAccess());
            output.store("block_pos", BlockPos.CODEC, absoluteBlockPos);
            CompoundTag encoded = output.buildResult();
            entityNbt.put("block_pos", encoded.get("block_pos"));
        }

        Entity loaded = EntityType.loadEntityRecursive(
                TagValueInput.create(ProblemReporter.DISCARDING, level.registryAccess(), entityNbt),
                level,
                // These are entities being restored from an existing world,
                // not new spawns.  Do not reject them because of the current
                // difficulty or enabled feature flags.
                new EntitySpawnRequest(EntitySpawnReason.STRUCTURE, true),
                EntityProcessor.NOP);
        if (loaded != null) {
            // startRiding links passengers but leaves their loaded Pos unchanged
            // until the next entity tick.  The root is already at its destination;
            // move only the passengers by the serialized-root delta, then let
            // vanilla calculate each rider's attachment position.  This also
            // handles nested passenger trees.  Entity constructors allocate
            // unique IDs from the level, which vanilla's passenger list
            // lookups require; do not replace or clear those IDs here.
            translatePassengers(loaded, x - serializedX, y - serializedY, z - serializedZ);
            positionPassengers(loaded);
        }
        return loaded;
    }

    private static void translatePassengers(Entity entity, double dx, double dy, double dz) {
        for (Entity passenger : entity.getPassengers()) {
            passenger.setPos(passenger.getX() + dx, passenger.getY() + dy, passenger.getZ() + dz);
            translatePassengers(passenger, dx, dy, dz);
        }
    }

    private static void positionPassengers(Entity entity) {
        for (Entity passenger : entity.getPassengers()) {
            entity.positionRider(passenger);
            positionPassengers(passenger);
        }
    }

    private static int serializedEntityCount(CompoundTag entityNbt) {
        int count = 1;
        if (entityNbt.contains("Passengers")) {
            ListTag passengers = requiredList(entityNbt, "Passengers");
            for (int i = 0; i < passengers.size(); i++) {
                count += serializedEntityCount(requiredCompoundElement(passengers, i, "passenger"));
            }
        }
        return count;
    }

    private static void validateLoadedEntity(
            Entity entity, BlockPos origin, Vec3i size, int expectedCount
    ) {
        if (entity == null) {
            throw new IllegalArgumentException("Workspace snapshot contains an invalid entity");
        }
        List<Entity> loaded = entity.getSelfAndPassengers().toList();
        if (loaded.size() != expectedCount) {
            throw new IllegalArgumentException("Workspace snapshot contains an incomplete entity passenger tree");
        }
        for (Entity loadedEntity : loaded) {
            if (loadedEntity instanceof Player) {
                throw new IllegalArgumentException("Workspace snapshots may not contain players");
            }
            checkRelativePosition(
                    loadedEntity.getX() - origin.getX(),
                    loadedEntity.getY() - origin.getY(),
                    loadedEntity.getZ() - origin.getZ(), size, "entity");
            AABB box = loadedEntity.getBoundingBox();
            double minX = box.minX - origin.getX();
            double minY = box.minY - origin.getY();
            double minZ = box.minZ - origin.getZ();
            double maxX = box.maxX - origin.getX();
            double maxY = box.maxY - origin.getY();
            double maxZ = box.maxZ - origin.getZ();
            if (minX < -0.001 || minY < -0.001 || minZ < -0.001
                    || maxX > size.getX() + 0.001
                    || maxY > size.getY() + 0.001
                    || maxZ > size.getZ() + 0.001) {
                throw new IllegalArgumentException("Workspace entity extends outside the destination region");
            }
        }
    }

    private static boolean hasContent(CompoundTag tag) {
        return !optionalList(tag, "blocks").isEmpty() || !optionalList(tag, "entities").isEmpty();
    }

    /**
     * Places a validated template and its entity trees into the world.
     *
     * @param insertedEntityUuids output set which gains the UUID of every
     *                            entity the insertion actually registered, so
     *                            the caller's post-placement debris sweep can
     *                            tell the deliberately placed entities apart
     *                            from side-effect spawns.  A snapshot whose
     *                            entity NBT carries no explicit UUID draws a
     *                            fresh random UUID on every load, so the
     *                            inserted UUIDs — not the validation load's —
     *                            are the ones the region really holds.
     */
    private static void place(
            ServerLevel level, BlockPos origin, StructureTemplate template, CompoundTag tag,
            Set<UUID> insertedEntityUuids
    ) {
        StructurePlaceSettings settings = new StructurePlaceSettings();
        // Vanilla's entity placement removes UUIDs and uses EntityType.create,
        // which does not restore passengers.  Place blocks with vanilla and
        // load the validated entity trees ourselves instead.
        settings.setIgnoreEntities(true);
        settings.setFinalizeEntities(false);
        ListTag blockRecords = optionalList(tag, "blocks");
        if (!blockRecords.isEmpty()) {
            boolean placed = template.placeInWorld(
                    level, origin, origin, settings, RandomSource.create(0L), UPDATE_ALL);
            if (!placed) {
                throw new IllegalStateException("Validated workspace snapshot could not be placed");
            }
            // The aggregate result above is not sufficient: vanilla's
            // placeInWorld discards the result of each individual setBlock
            // call and still reports success, so a single failed or silently
            // no-op write would leave the destination partially cleared.
            // Verify every serialized record — including records without a
            // block-entity payload — against the world and fail into the
            // caller's rollback path on any mismatch.
            verifyPlacedBlocks(level, origin, settings, tag, blockRecords);
            // Vanilla placement loads each block-entity payload exactly once:
            // placeInWorld barriers the position, LevelChunk.setBlockState
            // auto-creates the entity for the landed host state, and vanilla
            // applies the record NBT to it.  This pass verifies that every
            // payload really is registered against the state which landed —
            // including a multi-palette selection — and performs the single
            // custom load only where vanilla could not have loaded it.
            restoreBlockEntities(level, origin, blockRecords);
        }

        ListTag entities = optionalList(tag, "entities");
        for (int i = 0; i < entities.size(); i++) {
            CompoundTag entityInfo = requiredCompoundElement(entities, i, "entity");
            CompoundTag entityNbt = requiredCompound(entityInfo, "nbt");
            Entity entity = loadEntity(entityInfo, level, origin);
            validateLoadedEntity(
                    entity, origin, template.getSize(), serializedEntityCount(entityNbt));
            // Add the whole tree with vanilla's recursive insertion, then
            // verify every member.  The convenience method used by
            // StructureTemplate ignores failed additions; a preflight UUID
            // check alone cannot detect a partially inserted rider tree.
            if (!level.tryAddFreshEntityWithPassengers(entity)) {
                throw new IllegalStateException(
                        "Could not add workspace snapshot entity; its UUID may already be present");
            }
            for (Entity part : entity.getSelfAndPassengers().toList()) {
                if (part.isRemoved() || level.getEntity(part.getId()) != part) {
                    throw new IllegalStateException(
                            "Workspace snapshot entity was not completely restored: "
                                    + part.getStringUUID());
                }
                // Record the UUID which the insertion actually registered:
                // the caller's post-placement sweep must keep exactly these
                // entities, and a snapshot without explicit UUIDs only draws
                // the UUIDs which really landed at this very load.
                insertedEntityUuids.add(part.getUUID());
            }
        }
    }

    /**
     * Verifies every serialized block record — including records without a
     * block-entity payload — against the block which actually landed in the
     * world.  A mismatch means at least one placement write failed or was
     * silently dropped, so it must throw: the caller restores its in-memory
     * backup instead of leaving a partially cleared region behind.
     */
    private static void verifyPlacedBlocks(
            ServerLevel level, BlockPos origin, StructurePlaceSettings settings,
            CompoundTag tag, ListTag blockRecords
    ) {
        List<ListTag> palettes = placementPalettes(tag);
        if (palettes.isEmpty()) {
            throw new IllegalStateException("Workspace snapshot has blocks but no palette");
        }
        // placeInWorld selects one palette for the whole placement through
        // settings.getRandomPalette(paletteCount, templatePos).  The settings
        // built by place carry no explicit random, so that selection is a
        // fresh RandomSource seeded from the placement position and is
        // reproducible here.
        int paletteIndex = settings.getRandom(origin).nextInt(palettes.size());
        ListTag palette = palettes.get(paletteIndex);
        HolderGetter<Block> blocks = level.registryAccess().lookupOrThrow(Registries.BLOCK);
        for (int i = 0; i < blockRecords.size(); i++) {
            CompoundTag block = requiredCompoundElement(blockRecords, i, "block");
            ListTag pos = requiredList(block, "pos");
            BlockPos absolute = origin.offset(
                    requiredInt(pos, 0, "block x"),
                    requiredInt(pos, 1, "block y"),
                    requiredInt(pos, 2, "block z"));
            int stateIndex = block.getInt("state").orElseThrow(
                    () -> new IllegalArgumentException("Workspace block is missing its palette state"));
            if (stateIndex < 0 || stateIndex >= palette.size()) {
                throw new IllegalStateException("Workspace block palette index " + stateIndex
                        + " is out of range at " + absolute.toShortString());
            }
            BlockState expected = readPaletteState(
                    blocks, requiredCompoundElement(palette, stateIndex, "palette entry"),
                    "verification palette");
            // placeInWorld mirrors and rotates every state before writing.
            // Both transforms are identity for the default settings place
            // builds, but applying them keeps this check from ever diverging
            // from the placement path.
            expected = expected.mirror(settings.getMirror()).rotate(settings.getRotation());
            BlockState actual = level.getBlockState(absolute);
            if (!actual.equals(expected)) {
                throw new IllegalStateException("Workspace block at " + absolute.toShortString()
                        + " does not match its serialized record after placement");
            }
        }
    }

    /**
     * The palette representations vanilla's {@code StructureTemplate.load}
     * would place from: the modern list when it is present, and only then
     * the legacy one.  {@link #paletteLists} deliberately returns every
     * supplied representation so validation cannot be evaded, but placement
     * selects among this narrower set, so verification must too.
     */
    private static List<ListTag> placementPalettes(CompoundTag tag) {
        if (tag.contains("palettes")) {
            ListTag palettes = requiredList(tag, "palettes");
            List<ListTag> result = new ArrayList<>();
            for (int i = 0; i < palettes.size(); i++) {
                result.add(requiredListElement(palettes, i, "palette"));
            }
            return result;
        }
        return List.of(requiredList(tag, "palette"));
    }

    /**
     * Ensures every serialized block-entity payload is registered exactly once.
     *
     * <p>Vanilla 26.3 placement already loads the payload: {@code
     * StructureTemplate.placeInWorld} barriers each record which carries NBT,
     * {@code LevelChunk.setBlockState} auto-creates and registers a fresh block
     * entity for the landed host state (discarding any mismatched stale
     * entity), and vanilla then applies the record NBT to that entity exactly
     * once via {@code loadWithComponents}.  When the registered entity still
     * exists and its type matches the payload, this method verifies the
     * registration and deliberately does not load the payload a second time.</p>
     *
     * <p>When no entity is registered for the record — or the registered entity
     * is stale or of the wrong type — the payload is loaded exactly once here,
     * any stale entity is removed before the new one registers, and registration
     * is verified afterwards because {@code LevelChunk.setBlockEntity} can
     * refuse it with only a warning.  Loading is validated before the stale
     * entity is removed, so a rejected payload cannot leave the position
     * stripped of its entity outside the caller's rollback path.</p>
     */
    private static void restoreBlockEntities(
            ServerLevel level, BlockPos origin, ListTag blockRecords
    ) {
        for (int i = 0; i < blockRecords.size(); i++) {
            CompoundTag block = requiredCompoundElement(blockRecords, i, "block");
            if (!block.contains("nbt")) {
                continue;
            }
            ListTag pos = requiredList(block, "pos");
            BlockPos absolute = origin.offset(
                    requiredInt(pos, 0, "block x"),
                    requiredInt(pos, 1, "block y"),
                    requiredInt(pos, 2, "block z"));
            BlockState state = level.getBlockState(absolute);
            if (!state.hasBlockEntity()) {
                throw new IllegalStateException(
                        "Placed workspace block cannot register its block entity at " + absolute);
            }
            CompoundTag nbt = requiredCompound(block, "nbt");
            BlockEntity existing = level.getBlockEntity(absolute);
            BlockEntityType<?> payloadType = payloadBlockEntityType(nbt);
            if (existing != null && existing.getType() == payloadType
                    && existing.getType().isValid(state)) {
                // Vanilla placement created this entity and loaded the payload
                // once; verify the registration instead of loading it again.
                if (level.getBlockEntity(absolute) != existing) {
                    throw new IllegalStateException("Workspace block entity was not registered at " + absolute);
                }
                continue;
            }
            final BlockEntity loaded;
            try {
                loaded = BlockEntity.loadStatic(
                        absolute, state, nbt.copy(), level.registryAccess());
            } catch (RuntimeException e) {
                throw new IllegalStateException("Could not reload workspace block entity at " + absolute, e);
            }
            if (loaded == null || !loaded.getType().isValid(state)) {
                throw new IllegalStateException("Invalid workspace block entity at " + absolute);
            }
            if (existing != null) {
                level.removeBlockEntity(absolute);
            }
            level.setBlockEntity(loaded);
            if (level.getBlockEntity(absolute) != loaded) {
                throw new IllegalStateException("Workspace block entity was not registered at " + absolute);
            }
        }
    }

    /**
     * Resolves the type a payload would load without loading it.  Returns null
     * for a missing or unknown id; callers treat that as "no verified match"
     * and take the single custom-load path, where {@link BlockEntity#loadStatic}
     * rejects the payload.
     */
    private static BlockEntityType<?> payloadBlockEntityType(CompoundTag nbt) {
        String id = nbt.getString("id").orElse(null);
        if (id == null) {
            return null;
        }
        try {
            Identifier identifier = Identifier.tryParse(id);
            if (identifier == null) {
                return null;
            }
            return BuiltInRegistries.BLOCK_ENTITY_TYPE
                    .get(ResourceKey.create(Registries.BLOCK_ENTITY_TYPE, identifier))
                    .map(holder -> holder.value())
                    .orElse(null);
        } catch (RuntimeException e) {
            return null;
        }
    }

    /**
     * Validates that a template size is positive, its horizontal footprint
     * stays within {@link #MAX_FOOTPRINT}, and its volume fits the largest
     * capturable region. Shared by the snapshot write/decode boundaries and
     * the schematic export boundary so all three reject zero-sized and
     * oversized templates identically. Task 35: the ceiling is sized for the
     * variable pool bounds — a region's height beyond the dimension is
     * refused separately by the dimension Y-range check.
     */
    public static void validateBlockVolume(Vec3i size) {
        Objects.requireNonNull(size, "size");
        if (size.getX() <= 0 || size.getY() <= 0 || size.getZ() <= 0) {
            throw new IllegalArgumentException("Snapshot region dimensions must be positive");
        }
        if (size.getX() > MAX_FOOTPRINT || size.getZ() > MAX_FOOTPRINT) {
            throw new IllegalArgumentException("Snapshot footprint " + size
                    + " exceeds the maximum footprint of " + MAX_FOOTPRINT
                    + " per horizontal axis");
        }
        final long volume;
        try {
            volume = Math.multiplyExact(Math.multiplyExact((long) size.getX(), size.getY()), size.getZ());
        } catch (ArithmeticException e) {
            throw new IllegalArgumentException("Snapshot block volume exceeds maximum "
                    + MAX_BLOCK_VOLUME, e);
        }
        if (volume > MAX_BLOCK_VOLUME) {
            throw new IllegalArgumentException("Snapshot block volume " + volume
                    + " exceeds maximum " + MAX_BLOCK_VOLUME);
        }
    }

    private static void validateDimensions(Level level, BlockPos origin, Vec3i size) {
        validateBlockVolume(size);
        long maxX = (long) origin.getX() + size.getX() - 1L;
        long maxY = (long) origin.getY() + size.getY() - 1L;
        long maxZ = (long) origin.getZ() + size.getZ() - 1L;
        if (maxX > Integer.MAX_VALUE || maxY > Integer.MAX_VALUE || maxZ > Integer.MAX_VALUE) {
            throw new IllegalArgumentException("Snapshot region coordinates overflow");
        }
        int minY = level.dimensionType().minY();
        int maxLevelY = minY + level.dimensionType().height() - 1;
        if (origin.getY() < minY || maxY > maxLevelY) {
            throw new IllegalArgumentException("Snapshot region does not fit in dimension Y range "
                    + minY + ".." + maxLevelY);
        }
    }

    private static AABB bounds(BlockPos origin, Vec3i size) {
        return AABB.encapsulatingFullBlocks(
                origin, origin.offset(size.getX() - 1, size.getY() - 1, size.getZ() - 1));
    }

    private static void requireServerThread(Level level) {
        if (level.isClientSide() || level.getServer() == null || !level.getServer().isSameThread()) {
            throw new IllegalStateException("Workspace world access must happen on the server thread");
        }
    }

    private static byte[] writeTag(CompoundTag tag) {
        return writeTag(tag, true, MAX_COMPRESSED_BYTES, MAX_NBT_BYTES);
    }

    private static byte[] writeTag(
            CompoundTag tag, boolean compact, int compressedLimit, int uncompressedLimit
    ) {
        if (compact) {
            compactAirBlocks(tag);
        }
        requireUncompressedLimit(tag, uncompressedLimit, "Structure NBT");
        try {
            BoundedOutputStream output = new BoundedOutputStream(compressedLimit);
            NbtIo.writeCompressed(tag, output);
            return output.toByteArray();
        } catch (IOException e) {
            if (e.getMessage() != null && e.getMessage().contains("too large")) {
                throw new IllegalArgumentException("Compressed structure data is too large", e);
            }
            throw new IllegalStateException("Could not encode structure data", e);
        }
    }

    /** Rejects a tag whose uncompressed size exceeds the supplied quota. */
    private static void requireUncompressedLimit(
            CompoundTag tag, int limitBytes, String description
    ) {
        long nbtSize = tag.sizeInBytes();
        if (nbtSize > limitBytes) {
            throw new IllegalArgumentException(description + " is too large: "
                    + nbtSize + " bytes (maximum " + limitBytes + ")");
        }
    }

    /**
     * Adds explicit vanilla-air records for every position omitted by the
     * sparse snapshot format, making the export dense: vanilla leaves omitted
     * positions untouched when placing a structure, so a sparse file pasted
     * into a non-empty destination would leave stale blocks behind.
     *
     * <p>Only exact vanilla air fills omitted positions. Existing records —
     * including cave air, void air, modded air-like states, and records with
     * block-entity payloads — are retained unchanged and never normalized.</p>
     *
     * <p>The multi-palette pairing rule is explicit: vanilla
     * {@code StructureTemplate.loadPalette} assigns every palette entry the
     * id of its list position, so a block record's state index is resolved by
     * list index in every palette and must remain valid in every active
     * palette. The fill therefore reuses the smallest index which resolves to
     * exact vanilla air in every supplied palette, and otherwise appends one
     * common air entry at the same new index in every palette (padding
     * shorter palettes first). Appending never renumbers existing entries, so
     * every record — existing and added — keeps an index that is valid, and
     * exact vanilla air, in every palette.</p>
     */
    private static void addMissingAirBlocks(CompoundTag tag, Vec3i size) {
        ListTag blocks = optionalList(tag, "blocks");
        if (!tag.contains("blocks")) {
            tag.put("blocks", blocks);
        }

        // An explicitly empty modern palette list is not a usable fallback to
        // a legacy palette once dense block records are added.  Give it its own
        // palette rather than silently changing which representation vanilla
        // uses.
        if (tag.contains("palettes") && requiredList(tag, "palettes").isEmpty()) {
            requiredList(tag, "palettes").add(new ListTag());
        }
        List<ListTag> palettes = paletteLists(tag);
        if (palettes.isEmpty()) {
            ListTag palette = new ListTag();
            tag.put("palette", palette);
            palettes.add(palette);
        }

        CompoundTag air = NbtUtils.writeBlockState(Blocks.AIR.defaultBlockState());
        int airState = commonAirState(palettes, air);
        if (airState < 0) {
            airState = appendCommonAirState(palettes, air);
        }

        int volume = size.getX() * size.getY() * size.getZ();
        boolean[] occupied = new boolean[volume];
        for (int i = 0; i < blocks.size(); i++) {
            CompoundTag block = requiredCompoundElement(blocks, i, "block");
            ListTag pos = requiredList(block, "pos");
            int x = requiredInt(pos, 0, "block x");
            int y = requiredInt(pos, 1, "block y");
            int z = requiredInt(pos, 2, "block z");
            occupied[index(x, y, z, size)] = true;
        }
        for (int x = 0; x < size.getX(); x++) {
            for (int y = 0; y < size.getY(); y++) {
                for (int z = 0; z < size.getZ(); z++) {
                    int index = index(x, y, z, size);
                    if (occupied[index]) {
                        continue;
                    }
                    CompoundTag block = new CompoundTag();
                    block.put("pos", intList(x, y, z));
                    block.putInt("state", airState);
                    blocks.add(block);
                }
            }
        }
    }

    private static int index(int x, int y, int z, Vec3i size) {
        return (x * size.getY() + y) * size.getZ() + z;
    }

    /**
     * Returns the smallest palette index which resolves to exact vanilla air
     * in every supplied palette, or -1 when no such index exists. Cave air,
     * void air, and modded air-like states are not exact vanilla air and
     * never qualify, so a dense fill can never normalize them.
     */
    private static int commonAirState(List<ListTag> palettes, CompoundTag air) {
        int minimumSize = palettes.stream().mapToInt(ListTag::size).min().orElse(0);
        for (int state = 0; state < minimumSize; state++) {
            boolean vanillaAir = true;
            for (ListTag palette : palettes) {
                CompoundTag entry = requiredCompoundElement(palette, state, "palette entry");
                vanillaAir &= air.equals(entry)
                        || isExactVanillaAir(readPaletteState(
                                BuiltInRegistries.BLOCK, entry, "export palette"));
            }
            if (vanillaAir) {
                return state;
            }
        }
        return -1;
    }

    /**
     * Appends one exact-vanilla-air entry at the same new index in every
     * palette — padding shorter palettes first — and returns that index.
     * Appending never renumbers existing entries, so every existing record
     * keeps its list-index pairing across palettes, and the returned index
     * is valid, and exact vanilla air, in every palette.
     */
    private static int appendCommonAirState(List<ListTag> palettes, CompoundTag air) {
        int newState = palettes.stream().mapToInt(ListTag::size).max().orElse(0);
        for (ListTag palette : palettes) {
            while (palette.size() < newState) {
                palette.add(air.copy());
            }
            palette.add(air.copy());
        }
        return newState;
    }

    /**
     * Removes only records which are exact vanilla air in every palette and
     * carry no block-entity payload.  Palette entries and state indices are
     * deliberately left untouched: this keeps both legacy and multi-palette
     * structures valid without reindexing any retained record.  Cave air, void
     * air, and modded air-like states are retained as real records, and air
     * records with an NBT payload are retained because they can represent
     * unusual block entities on air.
     */
    private static void compactAirBlocks(CompoundTag tag) {
        validatePalettes(tag, BuiltInRegistries.BLOCK);
        ListTag blocks = optionalList(tag, "blocks");
        if (blocks.isEmpty()) {
            return;
        }
        List<ListTag> palettes = paletteLists(tag);
        if (palettes.isEmpty()) {
            throw new IllegalArgumentException("Workspace snapshot has blocks but no palette");
        }

        ListTag retained = new ListTag();
        for (int blockIndex = 0; blockIndex < blocks.size(); blockIndex++) {
            CompoundTag block = requiredCompoundElement(blocks, blockIndex, "block");
            int stateIndex = block.getInt("state").orElseThrow(
                    () -> new IllegalArgumentException("Workspace block is missing its palette state"));
            // Every palette selects from this same block list.  A record is
            // redundant only when every possible palette would place air;
            // retaining it when just one palette has a real block preserves
            // that palette's placement semantics.
            boolean air = true;
            for (int paletteIndex = 0; paletteIndex < palettes.size(); paletteIndex++) {
                ListTag palette = palettes.get(paletteIndex);
                if (stateIndex < 0 || stateIndex >= palette.size()) {
                    throw new IllegalArgumentException("Workspace block palette index " + stateIndex
                            + " is out of range for palette " + paletteIndex);
                }
                CompoundTag entry = requiredCompoundElement(palette, stateIndex, "palette entry");
                // Only exact vanilla air is redundant.  Cave air, void air, and
                // modded air-like states are real palette records and must be
                // retained so a round trip does not normalize them to air.
                boolean entryIsAir = isExactVanillaAir(readPaletteState(
                        BuiltInRegistries.BLOCK, entry, "palette " + paletteIndex));
                air &= entryIsAir;
            }
            if (!air || block.contains("nbt")) {
                retained.add(block);
            }
        }
        tag.put("blocks", retained);
    }

    private static ListTag intList(int... values) {
        ListTag result = new ListTag();
        for (int value : values) {
            result.add(IntTag.valueOf(value));
        }
        return result;
    }

    private static ListTag doubleList(double... values) {
        ListTag result = new ListTag();
        for (double value : values) {
            result.add(DoubleTag.valueOf(value));
        }
        return result;
    }

    private static ListTag requiredList(CompoundTag tag, String key) {
        return tag.getList(key).orElseThrow(
                () -> new IllegalArgumentException("Workspace snapshot is missing list '" + key + "'"));
    }

    private static ListTag optionalList(CompoundTag tag, String key) {
        if (!tag.contains(key)) {
            return new ListTag();
        }
        return requiredList(tag, key);
    }

    private static CompoundTag requiredCompound(CompoundTag tag, String key) {
        return tag.getCompound(key).orElseThrow(
                () -> new IllegalArgumentException("Workspace snapshot is missing compound '" + key + "'"));
    }

    private static ListTag requiredListElement(ListTag list, int index, String description) {
        return list.getList(index).orElseThrow(
                () -> new IllegalArgumentException("Invalid workspace " + description + " list at index " + index));
    }

    private static CompoundTag requiredCompoundElement(ListTag list, int index, String description) {
        return list.getCompound(index).orElseThrow(
                () -> new IllegalArgumentException("Invalid workspace " + description + " at index " + index));
    }

    private static int requiredInt(ListTag list, int index, String description) {
        return list.getInt(index).orElseThrow(
                () -> new IllegalArgumentException("Invalid workspace " + description));
    }

    private static double requiredDouble(ListTag list, int index, String description) {
        double value = list.getDouble(index).orElseThrow(
                () -> new IllegalArgumentException("Invalid workspace " + description));
        if (!Double.isFinite(value)) {
            throw new IllegalArgumentException("Workspace " + description + " must be finite");
        }
        return value;
    }

    private static void checkRelativePosition(int x, int y, int z, Vec3i size, String kind) {
        if (x < 0 || y < 0 || z < 0 || x >= size.getX() || y >= size.getY() || z >= size.getZ()) {
            throw new IllegalArgumentException("Workspace " + kind + " position is outside the template");
        }
    }

    private static void checkRelativePosition(double x, double y, double z, Vec3i size, String kind) {
        if (!Double.isFinite(x) || !Double.isFinite(y) || !Double.isFinite(z)
                || x < 0 || y < 0 || z < 0
                || x >= size.getX() || y >= size.getY() || z >= size.getZ()) {
            throw new IllegalArgumentException("Workspace " + kind + " position is outside the template");
        }
    }

    private record Parsed(CompoundTag tag, StructureTemplate template, Vec3i size) {
    }

    /** A ByteArrayOutputStream which stops a hostile/large encode at the quota. */
    private static final class BoundedOutputStream extends OutputStream {
        private final ByteArrayOutputStream delegate = new ByteArrayOutputStream();
        private final int limit;
        private int count;

        private BoundedOutputStream(int limit) {
            this.limit = limit;
        }

        @Override
        public void write(int value) throws IOException {
            if (count >= limit) {
                throw new IOException("Compressed workspace snapshot is too large");
            }
            delegate.write(value);
            count++;
        }

        @Override
        public void write(byte[] bytes, int offset, int length) throws IOException {
            Objects.checkFromIndexSize(offset, length, bytes.length);
            if (length > limit - count) {
                throw new IOException("Compressed workspace snapshot is too large");
            }
            delegate.write(bytes, offset, length);
            count += length;
        }

        private byte[] toByteArray() {
            return delegate.toByteArray();
        }
    }
}
