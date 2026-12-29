package com.sassobullo.git4mc;

import com.sassobullo.git4mc.gui.GitChestMenu;
import net.minecraft.SharedConstants;
import net.minecraft.commands.CommandBuildContext;
import net.minecraft.core.component.DataComponentMap;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.server.Bootstrap;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.server.permissions.PermissionSet;
import net.minecraft.world.MenuProvider;
import net.minecraft.world.entity.EntityEquipment;
import net.minecraft.world.entity.player.Inventory;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.Items;
import net.minecraft.world.level.block.Blocks;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;

import java.util.Set;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * Task 23: the block-placement palette in {@link Git4McGui#openBlocks} must
 * offer exactly six blocks in the requested order — bedrock, grass block,
 * dirt, stone, smooth stone, glass — while keeping the custom block-state
 * prompt and the navigation items.
 *
 * <p>The test drives the real {@code openBlocks} entry point with a mocked
 * {@link ServerPlayer}, captures the {@link MenuProvider} the GUI opens, and
 * builds the real {@link GitChestMenu} from it, so the palette is verified
 * through the public menu contents rather than private state. This follows
 * the mocked-server pattern of {@code Git4McCommandsRootTest}; actual chest
 * clicks, rendering, and placement beneath the player remain real-client
 * verification.</p>
 */
class Git4McGuiPaletteTest {
    @BeforeAll
    static void bootstrapMinecraft() {
        SharedConstants.tryDetectVersion();
        Bootstrap.bootStrap();
        bindPaletteItemComponents();
    }

    /**
     * Binds empty data-component prototypes for the items the blocks menu
     * renders. Since Minecraft 26.x prototypes are normally built only during
     * a datapack reload ({@code ReloadableServerResources} runs
     * {@code DataComponentInitializers.build}), {@code new ItemStack(...)}
     * throws "Components not bound yet" in unit tests. The full pipeline
     * cannot run here because some vanilla initializers resolve datapack-only
     * tags such as {@code minecraft:is_fire}; this test only asserts item
     * identity per slot, so empty prototypes are sufficient.
     */
    private static void bindPaletteItemComponents() {
        Set<Item> paletteItems = Set.of(
                Blocks.BEDROCK.asItem(), Blocks.GRASS_BLOCK.asItem(), Blocks.DIRT.asItem(),
                Blocks.STONE.asItem(), Blocks.SMOOTH_STONE.asItem(), Blocks.GLASS.asItem(),
                Items.WRITABLE_BOOK, Items.ARROW, Items.CHEST);
        BuiltInRegistries.ITEM.listElements()
                .filter(reference -> paletteItems.contains(reference.value()))
                .forEach(reference -> reference.bindComponents(DataComponentMap.EMPTY));
    }

    @Test
    void openBlocksOffersTheSixPaletteBlocksInOrder() {
        GitChestMenu menu = openBlocksMenu();

        assertEquals(Blocks.BEDROCK.asItem(), menu.getItem(10).getItem());
        assertEquals(Blocks.GRASS_BLOCK.asItem(), menu.getItem(11).getItem());
        assertEquals(Blocks.DIRT.asItem(), menu.getItem(12).getItem());
        assertEquals(Blocks.STONE.asItem(), menu.getItem(13).getItem());
        assertEquals(Blocks.SMOOTH_STONE.asItem(), menu.getItem(14).getItem());
        assertEquals(Blocks.GLASS.asItem(), menu.getItem(15).getItem());
        // The palette has exactly six entries; the removed seventh and eighth
        // slots of the old palette must stay empty.
        assertTrue(menu.getItem(16).isEmpty());
        assertTrue(menu.getItem(17).isEmpty());
    }

    @Test
    void openBlocksKeepsTheCustomPromptAndNavigationItems() {
        GitChestMenu menu = openBlocksMenu();

        assertEquals(Items.WRITABLE_BOOK, menu.getItem(19).getItem());
        assertEquals(Items.ARROW, menu.getItem(22).getItem());
        assertEquals(Items.CHEST, menu.getItem(23).getItem());
    }

    /** Opens the real blocks menu for a mocked player and materializes its chest menu. */
    private static GitChestMenu openBlocksMenu() {
        ServerPlayer player = mock(ServerPlayer.class);
        when(player.permissions()).thenReturn(PermissionSet.ALL_PERMISSIONS);
        // The service and build context are only dereferenced inside click
        // callbacks, so plain mocks are enough to build the menu contents.
        Git4McService service = mock(Git4McService.class);
        CommandBuildContext buildContext = mock(CommandBuildContext.class);

        Git4McGui.openBlocks(player, service, buildContext, "demo");

        ArgumentCaptor<MenuProvider> provider = ArgumentCaptor.forClass(MenuProvider.class);
        verify(player).openMenu(provider.capture());
        Inventory inventory = new Inventory(player, new EntityEquipment());
        return (GitChestMenu) provider.getValue().createMenu(1, inventory, player);
    }
}
