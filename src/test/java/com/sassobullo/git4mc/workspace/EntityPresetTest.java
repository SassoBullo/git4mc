package com.sassobullo.git4mc.workspace;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

/**
 * Task 48: the {@link EntityPreset} contract — the user's final
 * {@code none/items/all} list, exactly three mutually exclusive presets.
 *
 * <p>Covers the canonical setting names and capture-policy strings the
 * command, GUI, and state file compose into their messages, the dropped-item
 * registry id the capture filter matches, and the command-boundary parse:
 * case-insensitive and whitespace-tolerant, with the allowed list in every
 * failure message so a typo surfaces at the command boundary instead of
 * silently defaulting.</p>
 */
class EntityPresetTest {
    @Test
    void settingNamesAndCapturePoliciesAreTheDocumentedStrings() {
        assertEquals("none", EntityPreset.NONE.settingName());
        assertEquals("new captures include every non-player entity",
                EntityPreset.NONE.capturePolicy());
        assertEquals("items", EntityPreset.ITEMS.settingName());
        assertEquals("new captures omit dropped item entities",
                EntityPreset.ITEMS.capturePolicy());
        assertEquals("all", EntityPreset.ALL.settingName());
        assertEquals("new captures omit every non-player entity",
                EntityPreset.ALL.capturePolicy());

        // Exactly the three documented presets — no animals preset, no
        // combination model.
        assertEquals(3, EntityPreset.values().length);
    }

    @Test
    void theDroppedItemEntityIdIsTheVanillaRegistryId() {
        assertEquals("minecraft:item", EntityPreset.ITEM_ENTITY_ID);
    }

    @Test
    void parseIsCaseInsensitiveAndWhitespaceTolerant() {
        assertEquals(EntityPreset.NONE, EntityPreset.parse("none"));
        assertEquals(EntityPreset.ITEMS, EntityPreset.parse("items"));
        assertEquals(EntityPreset.ALL, EntityPreset.parse("all"));
        assertEquals(EntityPreset.ITEMS, EntityPreset.parse("ITEMS"));
        assertEquals(EntityPreset.ALL, EntityPreset.parse(" All "));
        assertEquals(EntityPreset.NONE, EntityPreset.parse("\tnone\n"));
    }

    @Test
    void parseRejectsUnknownNamesWithTheAllowedList() {
        IllegalArgumentException error = assertThrows(IllegalArgumentException.class,
                () -> EntityPreset.parse("animals"));
        assertEquals("Unknown entity preset 'animals'; expected one of: none, items, all",
                error.getMessage());
        // Surrounding whitespace is trimmed from the offending value, not
        // from the expectation.
        IllegalArgumentException padded = assertThrows(IllegalArgumentException.class,
                () -> EntityPreset.parse("  drops  "));
        assertEquals("Unknown entity preset 'drops'; expected one of: none, items, all",
                padded.getMessage());
    }

    @Test
    void parseRejectsNullWithThePresetList() {
        IllegalArgumentException error = assertThrows(IllegalArgumentException.class,
                () -> EntityPreset.parse(null));
        assertEquals("Entity preset must be none, items, or all", error.getMessage());
    }
}
