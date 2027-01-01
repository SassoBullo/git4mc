package com.sassobullo.git4mc.workspace;

import java.util.Locale;

/**
 * Task 48: the per-repository {@code .gitignore} entity capture preset.
 *
 * <p>Exactly three mutually exclusive presets exist — the user's final
 * {@code none/items/all} list.  Selecting one replaces the previous selection
 * for the repository; {@link #NONE} is the default for every repository which
 * has not chosen another preset (including every pre-task-48 installation).
 * The presets are capture policy only: live entities are never touched, and
 * old snapshots containing entities still restore normally.</p>
 *
 * <ul>
 *   <li>{@link #NONE} — no entity-preset exclusions; new captures include
 *       every otherwise-eligible non-player entity.</li>
 *   <li>{@link #ITEMS} — new captures omit dropped item entities
 *       ({@code ItemEntity}, registry id {@code minecraft:item}).</li>
 *   <li>{@link #ALL} — new captures omit every otherwise-capturable
 *       non-player entity.</li>
 * </ul>
 *
 * <p>Players are excluded from snapshots unconditionally under every preset:
 * {@code all} means every capturable non-player entity, never the players.
 * There is no separate {@code animals} preset and the presets are never
 * combined.</p>
 */
public enum EntityPreset {
    /** Default: captures include every otherwise-eligible non-player entity. */
    NONE("none", "new captures include every non-player entity"),
    /** Captures omit dropped item entities ({@code ItemEntity}). */
    ITEMS("items", "new captures omit dropped item entities"),
    /** Captures omit every otherwise-capturable non-player entity. */
    ALL("all", "new captures omit every non-player entity");

    /** The registry id of the vanilla dropped-item entity, as written to NBT. */
    public static final String ITEM_ENTITY_ID = "minecraft:item";

    private final String settingName;
    private final String capturePolicy;

    EntityPreset(String settingName, String capturePolicy) {
        this.settingName = settingName;
        this.capturePolicy = capturePolicy;
    }

    /** The canonical lower-case name the command, GUI, and state file use. */
    public String settingName() {
        return settingName;
    }

    /**
     * The one-line capture-policy description used by command and GUI
     * messages, phrased to compose into the capture-semantics sentence
     * ("...: new captures omit dropped item entities; existing snapshots keep
     * them.").
     */
    public String capturePolicy() {
        return capturePolicy;
    }

    /**
     * Parses a preset name case-insensitively, tolerating surrounding
     * whitespace.  Only the three canonical names are valid; anything else
     * fails with the allowed list so a typo surfaces at the command boundary.
     *
     * @throws IllegalArgumentException if {@code value} is not a preset name
     */
    public static EntityPreset parse(String value) {
        if (value == null) {
            throw new IllegalArgumentException(
                    "Entity preset must be none, items, or all");
        }
        String normalized = value.trim().toLowerCase(Locale.ROOT);
        for (EntityPreset preset : values()) {
            if (preset.settingName.equals(normalized)) {
                return preset;
            }
        }
        throw new IllegalArgumentException("Unknown entity preset '" + value.trim()
                + "'; expected one of: none, items, all");
    }
}
