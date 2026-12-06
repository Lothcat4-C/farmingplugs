package me.lothcat.farmingplus.Plugin.Listeners.Menus;

import me.lothcat.farmingplus.Plugin.Items;
import me.lothcat.farmingplus.Plugin.Managers.FishManager;
import me.lothcat.farmingplus.Plugin.Stats.FishIndex;
import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.format.NamedTextColor;
import net.kyori.adventure.text.format.TextDecoration;
import org.bukkit.Bukkit;
import org.bukkit.Material;
import org.bukkit.entity.Player;
import org.bukkit.inventory.Inventory;
import org.bukkit.inventory.InventoryHolder;
import org.bukkit.inventory.ItemStack;

import java.util.ArrayList;
import java.util.List;

/**
 * /fish index: every fish in fish.yml, 45 to a page. Caught fish show their real item with the count
 * and longest length; fish not caught yet show as a grey placeholder with where to find them.
 */
public final class FishIndexMenu implements InventoryHolder {
    private static final int PER_PAGE = 45;
    public static final int PREV_SLOT = 45;
    public static final int INFO_SLOT = 49;
    public static final int NEXT_SLOT = 53;
    private static final int MAX_BIOMES_SHOWN = 5;

    private final FishManager fish;
    private final FishIndex index;
    private final Player viewer;
    private final int page;
    private final int pages;
    private final Inventory inventory;

    public FishIndexMenu(FishManager fish, FishIndex index, Player viewer, int page) {
        this.fish = fish;
        this.index = index;
        this.viewer = viewer;
        List<FishManager.FishType> types = fish.types();
        this.pages = Math.max(1, (types.size() + PER_PAGE - 1) / PER_PAGE);
        this.page = Math.max(0, Math.min(pages - 1, page));

        int found = 0;
        for (FishManager.FishType t : types) if (index.caught(viewer, t.id()) > 0) found++;

        String title = "Fish Index (" + found + "/" + types.size() + ")" + (pages > 1 ? " " + (this.page + 1) + "/" + pages : "");
        inventory = Bukkit.createInventory(this, 54, Component.text(title));

        int start = this.page * PER_PAGE;
        for (int i = 0; i < PER_PAGE && start + i < types.size(); i++) {
            inventory.setItem(i, entry(types.get(start + i)));
        }

        if (this.page > 0) inventory.setItem(PREV_SLOT, button(Material.ARROW, "Previous page"));
        if (this.page < pages - 1) inventory.setItem(NEXT_SLOT, button(Material.ARROW, "Next page"));
        ItemStack info = button(Material.BOOK, "Found " + found + " of " + types.size() + " fish");
        inventory.setItem(INFO_SLOT, info);
    }

    private ItemStack entry(FishManager.FishType t) {
        int caught = index.caught(viewer, t.id());
        List<Component> lore = new ArrayList<>();
        ItemStack icon;
        if (caught > 0) {
            icon = Items.get(t.id(), 1);
            lore.add(line("Caught", caught + ""));
            lore.add(line("Longest", String.format("%.1f cm", index.best(viewer, t.id()))));
            lore.add(line("Size", String.format("%.1f - %.1f cm", t.minLength(), t.maxLength())));
        } else {
            icon = new ItemStack(Material.GRAY_DYE);
            Component name = Items.get(t.id(), 1).effectiveName();
            icon.editMeta(meta -> meta.displayName(name.color(NamedTextColor.DARK_GRAY)
                    .decoration(TextDecoration.ITALIC, false)));
            lore.add(Component.text("Not caught yet", NamedTextColor.RED).decoration(TextDecoration.ITALIC, false));
        }
        lore.add(line("Found in", where(t)));
        icon.editMeta(meta -> meta.lore(lore));
        return icon;
    }

    /** "River, Frozen River and 3 more", or "Anywhere" if it has no biome list. */
    private static String where(FishManager.FishType t) {
        if (t.biomes().isEmpty()) return "Anywhere";
        List<String> names = new ArrayList<>();
        for (String b : t.biomes()) {
            if (names.size() == MAX_BIOMES_SHOWN) break;
            names.add(pretty(b.substring(b.indexOf(':') + 1)));
        }
        String s = String.join(", ", names);
        int more = t.biomes().size() - names.size();
        return more > 0 ? s + " and " + more + " more" : s;
    }

    private static ItemStack button(Material m, String name) {
        ItemStack b = new ItemStack(m);
        b.editMeta(meta -> meta.displayName(Component.text(name, NamedTextColor.YELLOW).decoration(TextDecoration.ITALIC, false)));
        return b;
    }

    private static Component line(String label, String value) {
        return Component.text(label + ": ", NamedTextColor.GRAY)
                .append(Component.text(value, NamedTextColor.WHITE))
                .decoration(TextDecoration.ITALIC, false);
    }

    /** "frozen_river" -> "Frozen River" */
    private static String pretty(String id) {
        StringBuilder sb = new StringBuilder();
        for (String part : id.split("[_-]")) {
            if (part.isEmpty()) continue;
            if (sb.length() > 0) sb.append(' ');
            sb.append(Character.toUpperCase(part.charAt(0))).append(part.substring(1));
        }
        return sb.toString();
    }

    /** Handles a click in this menu (MenuListener has already cancelled it). */
    public void click(int rawSlot) {
        if (viewer.getOpenInventory().getTopInventory().getHolder(false) != this) return;   // closed it meanwhile
        if (rawSlot == PREV_SLOT && page > 0) open(page - 1);
        else if (rawSlot == NEXT_SLOT && page < pages - 1) open(page + 1);
    }

    private void open(int newPage) {
        viewer.openInventory(new FishIndexMenu(fish, index, viewer, newPage).getInventory());
    }

    @Override
    public Inventory getInventory() {
        return inventory;
    }
}
