package me.lothcat.farmingplus.Plugin.Listeners.Menus;

import me.lothcat.farmingplus.Plugin.Items;
import me.lothcat.farmingplus.Plugin.Listeners.RemainderListener;
import me.lothcat.farmingplus.Plugin.Managers.ManagerHelpers.Ingredients;
import me.lothcat.farmingplus.Plugin.Managers.PotManager;
import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.format.NamedTextColor;
import net.kyori.adventure.text.format.TextDecoration;
import org.bukkit.Bukkit;
import org.bukkit.GameMode;
import org.bukkit.Location;
import org.bukkit.Material;
import org.bukkit.Sound;
import org.bukkit.entity.Player;
import org.bukkit.inventory.Inventory;
import org.bukkit.inventory.InventoryHolder;
import org.bukkit.inventory.ItemStack;

import java.util.ArrayList;
import java.util.List;

/**
 * The cooking pot's menu, opened by right-clicking a pot.
 *
 *   top row      what's in the pot (click one to take it back out)
 *   bottom row   heat | cooking progress | the finished food (click to serve into a container)
 *   your inventory: click an item to put it in the pot (shift-click puts in as many as it takes)
 *
 * The menu only shows the pot's state: every click goes through PotManager, and the menu is redrawn
 * from the pot afterwards and once a second, so nothing can be taken out of it directly.
 */
public final class PotMenu implements InventoryHolder {
    private static final int[] INGREDIENT_SLOTS = {1, 2, 3, 4, 5, 6, 7};
    public static final int HEAT_SLOT = 20;
    public static final int PROGRESS_SLOT = 22;
    public static final int OUTPUT_SLOT = 24;
    private static final int PROGRESS_BAR = 20;

    private final PotManager pots;
    private final PotManager.PlacedPot pot;
    private final Player viewer;
    private final Inventory inventory;

    public PotMenu(PotManager pots, PotManager.PlacedPot pot, Player viewer) {
        this.pots = pots;
        this.pot = pot;
        this.viewer = viewer;
        this.inventory = Bukkit.createInventory(this, 27, Component.text("Cooking Pot"));
        render();
    }

    public PotManager.PlacedPot pot() { return pot; }

    public Player viewer() { return viewer; }

    @Override
    public Inventory getInventory() { return inventory; }

    // ------------------------------------------------------------------
    // Drawing
    // ------------------------------------------------------------------

    public void render() {
        ItemStack filler = named(Material.GRAY_STAINED_GLASS_PANE, Component.text(" "), List.of());
        for (int i = 0; i < inventory.getSize(); i++) inventory.setItem(i, filler);

        int max = Math.min(INGREDIENT_SLOTS.length, PotManager.maxIngredients());
        boolean canTakeOut = pot.state == PotManager.State.FILLING || pot.state == PotManager.State.COOKING;
        for (int i = 0; i < max; i++) {
            ItemStack shown;
            if (i < pot.contents.size()) {
                shown = Ingredients.stackOf(pot.contents.get(i));
                if (shown == null) shown = new ItemStack(Material.BARRIER);
                if (canTakeOut) addLore(shown, gray("Click to take it out"));
            } else {
                shown = named(Material.LIGHT_GRAY_STAINED_GLASS_PANE, text("Empty slot", NamedTextColor.GRAY),
                        List.of(gray("Click an item in your inventory"), gray("to put it in the pot")));
            }
            inventory.setItem(INGREDIENT_SLOTS[i], shown);
        }

        boolean heated = pots.isHeated(pot.block);
        inventory.setItem(HEAT_SLOT, heated
                ? named(Material.CAMPFIRE, text("Heated", NamedTextColor.GOLD), List.of(gray("The fire below is lit.")))
                : named(Material.BLACK_STAINED_GLASS_PANE, text("No heat", NamedTextColor.RED),
                        List.of(gray("Put it on a lit campfire, furnace,"), gray("smoker, blast furnace or magma block."))));

        inventory.setItem(PROGRESS_SLOT, progressIcon(heated));
        inventory.setItem(OUTPUT_SLOT, outputIcon());
    }

    private ItemStack progressIcon(boolean heated) {
        PotManager.PotRecipe r = pots.recipeOf(pot);
        return switch (pot.state) {
            case EMPTY -> named(Material.CLOCK, text("Empty", NamedTextColor.GRAY), List.of(gray("Add ingredients to start.")));
            case FILLING -> named(Material.CLOCK, text("Waiting for ingredients", NamedTextColor.YELLOW),
                    List.of(gray("No recipe matches these yet.")));
            case COOKING -> {
                double done = pots.progress(pot);
                int filled = (int) Math.round(done * PROGRESS_BAR);
                Component bar = Component.text("|".repeat(filled), NamedTextColor.GREEN)
                        .append(Component.text("|".repeat(PROGRESS_BAR - filled), NamedTextColor.DARK_GRAY))
                        .decoration(TextDecoration.ITALIC, false);
                List<Component> lore = new ArrayList<>();
                lore.add(bar);
                lore.add(gray(heated ? pots.secondsLeft(pot) + "s left" : "Paused: no heat"));
                if (r != null) lore.add(gray("Making: ").append(itemName(r.result())));
                yield named(Material.CLOCK, text("Cooking " + (int) Math.floor(done * 100) + "%", NamedTextColor.GOLD), lore);
            }
            case DONE -> named(Material.CLOCK, text("Done!", NamedTextColor.GREEN), List.of(gray("Serve it on the right.")));
        };
    }

    private ItemStack outputIcon() {
        PotManager.PotRecipe r = pots.recipeOf(pot);
        if (pot.state != PotManager.State.DONE || r == null || !Items.exists(r.result())) {
            return named(Material.BOWL, text("Nothing to serve yet", NamedTextColor.GRAY), List.of());
        }
        ItemStack food = Items.get(r.result(), 1);
        food.setAmount(Math.max(1, Math.min(food.getMaxStackSize(), pot.servingsLeft())));
        addLore(food, Component.empty());
        addLore(food, gray(pot.servingsLeft() + " servings left"));
        addLore(food, gray("Click with a " + Ingredients.pretty(r.container()) + " in your inventory"));
        addLore(food, gray("Shift-click to serve as many as you can"));
        return food;
    }

    // ------------------------------------------------------------------
    // Clicks (MenuListener cancels the click and sends it here)
    // ------------------------------------------------------------------

    /** A click on the menu's own slots. */
    public void clickTop(int slot, boolean shift) {
        if (!usable()) return;
        for (int i = 0; i < INGREDIENT_SLOTS.length; i++) {
            if (INGREDIENT_SLOTS[i] != slot) continue;
            ItemStack back = pots.takeOut(pot, i);
            if (back != null) {
                RemainderListener.give(viewer, back, 1);
                sound(Sound.ENTITY_ITEM_PICKUP, 0.5f, 1.2f);
            }
            render();
            return;
        }
        if (slot == OUTPUT_SLOT) serve(shift);
    }

    /** A click on an item in the player's own inventory: put it in the pot. */
    public void clickBottom(Inventory from, int slot, boolean shift) {
        ItemStack clicked = from.getItem(slot);
        if (!usable() || clicked == null || clicked.isEmpty()) return;
        if (pots.isPotItem(Items.idOf(clicked))) return;
        if (pot.state == PotManager.State.COOKING || pot.state == PotManager.State.DONE) {
            viewer.sendActionBar(Component.text(pot.state == PotManager.State.DONE
                    ? "Serve the food first."
                    : "It's already cooking. Take an ingredient out to change the recipe."));
            return;
        }
        String key = Ingredients.keyOf(clicked);
        boolean creative = viewer.getGameMode() == GameMode.CREATIVE;
        int added = 0;
        do {
            PotManager.AddResult res = pots.tryAdd(pot, key);
            if (res == PotManager.AddResult.REFUSED) {
                if (added == 0) viewer.sendActionBar(Component.text("That doesn't go with what's in the pot."));
                break;
            }
            added++;
            if (!creative) clicked.subtract();
            if (res == PotManager.AddResult.STARTED) break;           // a full recipe: it's cooking now
        } while (shift && !clicked.isEmpty());
        if (added > 0) {
            from.setItem(slot, clicked.isEmpty() ? null : clicked);
            sound(Sound.BLOCK_WATER_AMBIENT, 0.6f, 1.4f);
        }
        render();
    }

    private void serve(boolean all) {
        PotManager.PotRecipe r = pots.recipeOf(pot);
        if (pot.state != PotManager.State.DONE || r == null) return;
        boolean creative = viewer.getGameMode() == GameMode.CREATIVE;
        int served = 0;
        do {
            ItemStack container = findContainer(r.container());
            if (container == null && !creative) {
                if (served == 0) viewer.sendActionBar(Component.text("You need a " + Ingredients.pretty(r.container()) + " to serve it."));
                break;
            }
            ItemStack food = pots.serve(pot);
            if (food == null) break;
            if (!creative) container.subtract();
            RemainderListener.give(viewer, food, 1);
            served++;
        } while (all && pot.state == PotManager.State.DONE);
        if (served > 0) sound(Sound.ITEM_BOTTLE_FILL, 0.8f, 0.9f);
        render();
    }

    /** The first stack in the player's inventory that the recipe's container token accepts. */
    private ItemStack findContainer(String token) {
        for (ItemStack s : viewer.getInventory().getContents()) {
            if (s != null && !s.isEmpty() && Ingredients.tokenMatches(token, Ingredients.keyOf(s))) return s;
        }
        return null;
    }

    /** The pot still exists and the player is close enough to reach it. */
    public boolean usable() {
        if (!pots.isActive(pot)) return false;
        Location at = pot.block.getLocation().add(0.5, 0.5, 0.5);
        return viewer.getWorld().equals(at.getWorld()) && viewer.getLocation().distanceSquared(at) <= 8 * 8;
    }

    // ------------------------------------------------------------------
    // Item helpers
    // ------------------------------------------------------------------

    private void sound(Sound s, float volume, float pitch) {
        Location at = pot.block.getLocation().add(0.5, 0.5, 0.5);
        at.getWorld().playSound(at, s, volume, pitch);
    }

    private static Component itemName(String id) {
        return Items.exists(id) ? Items.get(id, 1).effectiveName() : Component.text(id);
    }

    private static Component text(String s, NamedTextColor c) {
        return Component.text(s, c).decoration(TextDecoration.ITALIC, false);
    }

    private static Component gray(String s) {
        return text(s, NamedTextColor.GRAY);
    }

    private static ItemStack named(Material m, Component name, List<Component> lore) {
        ItemStack item = new ItemStack(m);
        item.editMeta(meta -> {
            meta.displayName(name);
            if (!lore.isEmpty()) meta.lore(lore);
        });
        return item;
    }

    private static void addLore(ItemStack item, Component line) {
        item.editMeta(meta -> {
            List<Component> lore = meta.lore() == null ? new ArrayList<>() : new ArrayList<>(meta.lore());
            lore.add(line);
            meta.lore(lore);
        });
    }
}
