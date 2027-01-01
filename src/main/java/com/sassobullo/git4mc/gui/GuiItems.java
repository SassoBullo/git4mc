package com.sassobullo.git4mc.gui;

import net.minecraft.ChatFormatting;
import net.minecraft.core.component.DataComponents;
import net.minecraft.network.chat.Component;
import net.minecraft.network.chat.MutableComponent;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.item.component.ItemLore;
import net.minecraft.world.level.ItemLike;

import java.util.Arrays;
import java.util.List;

/**
 * Factory methods for the named/lored items that make up the server-side chest GUIs.
 *
 * <p>Every item created here is purely cosmetic: the items live inside a
 * {@link GitChestMenu} container and are never meant to be taken out of it.
 */
public final class GuiItems {
    private GuiItems() {
    }

    /** Creates a literal text component, optionally styled with the given formats. */
    public static MutableComponent text(String text, ChatFormatting... formatting) {
        MutableComponent component = Component.literal(text);
        return formatting.length == 0 ? component : component.withStyle(formatting);
    }

    /** Creates a plain item stack with no custom name or lore. */
    public static ItemStack item(ItemLike item) {
        return new ItemStack(item);
    }

    /** Creates an item stack whose display name is the given literal text. */
    public static ItemStack named(ItemLike item, String name) {
        return named(item, Component.literal(name));
    }

    /** Creates an item stack with a custom display name. */
    public static ItemStack named(ItemLike item, Component name) {
        ItemStack stack = new ItemStack(item);
        stack.set(DataComponents.CUSTOM_NAME, name);
        return stack;
    }

    /** Creates an item stack with a custom display name and lore lines. */
    public static ItemStack lore(ItemLike item, String name, List<Component> lore) {
        return lore(item, Component.literal(name), lore);
    }

    /** Creates an item stack with a custom display name and lore lines. */
    public static ItemStack lore(ItemLike item, String name, Component... lore) {
        return lore(item, Component.literal(name), lore);
    }

    /** Creates an item stack with a custom display name and lore lines. */
    public static ItemStack lore(ItemLike item, Component name, Component... lore) {
        return lore(item, name, lore == null ? List.of() : Arrays.asList(lore));
    }

    /**
     * Creates an item stack with a custom display name and lore lines.
     * An empty (or {@code null}) lore list leaves the item without lore.
     */
    public static ItemStack lore(ItemLike item, Component name, List<Component> lore) {
        ItemStack stack = named(item, name);
        if (lore != null && !lore.isEmpty()) {
            stack.set(DataComponents.LORE, new ItemLore(List.copyOf(lore)));
        }
        return stack;
    }

    /**
     * Task 43: creates a firework-rocket stack with the default
     * {@code minecraft:fireworks} component removed.  In 26.x the firework
     * rocket item carries a default fireworks component whose
     * {@code TooltipProvider} appends the vanilla "Flight Duration: N" line
     * before any custom lore; releasing GUI entries must show only their
     * custom name and lore.  Removing the component keeps the firework icon
     * while making the stack tooltip-safe.
     */
    public static ItemStack fireworkRocket(Component name, List<Component> lore) {
        ItemStack stack = lore(Items.FIREWORK_ROCKET, name, lore);
        stack.remove(DataComponents.FIREWORKS);
        return stack;
    }
}
