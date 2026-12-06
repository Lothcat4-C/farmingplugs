package me.lothcat.farmingplus.Plugin.Listeners.Menus;

import me.lothcat.farmingplus.Plugin.Items;
import me.lothcat.farmingplus.Plugin.Managers.CropManager;
import me.lothcat.farmingplus.Plugin.Stats.CropStats;
import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.format.NamedTextColor;
import net.kyori.adventure.text.format.TextDecoration;
import org.bukkit.Bukkit;
import org.bukkit.entity.Player;
import org.bukkit.inventory.Inventory;
import org.bukkit.inventory.InventoryHolder;
import org.bukkit.inventory.ItemStack;

import java.util.List;

public final class StatsMenu implements InventoryHolder {
    private final Inventory inventory;

    public StatsMenu(CropManager crops, CropStats stats, Player viewer) {
        List<CropManager.CropType> types = crops.types();
        int rows = Math.max(1, Math.min(6, (types.size() + 8) / 9));
        inventory = Bukkit.createInventory(this, rows * 9, Component.text("Crop Stats"));

        int slot = 0;
        for (CropManager.CropType t : types) {
            if (slot >= rows * 9) break;

            ItemStack icon = Items.get(t.id(), 1);   // the ripe look
            int planted = stats.get(viewer, t.id(), "planted");
            int harvested = stats.get(viewer, t.id(), "harvested");

            icon.editMeta(meta -> {
                meta.displayName(Component.text(pretty(t.id()), NamedTextColor.AQUA)
                        .decoration(TextDecoration.ITALIC, false));
                meta.lore(List.of(line("Planted", planted), line("Harvested", harvested)));
            });
            inventory.setItem(slot++, icon);
        }
    }

    @Override
    public Inventory getInventory() {
        return inventory;
    }

    private static Component line(String label, int value) {
        return Component.text(label + ": ", NamedTextColor.GRAY)
                .append(Component.text(value, NamedTextColor.WHITE))
                .decoration(TextDecoration.ITALIC, false);
    }

    /** "golden_moonberry" -> "Golden Moonberry" */
    private static String pretty(String id) {
        StringBuilder sb = new StringBuilder();
        for (String part : id.split("[_-]")) {
            if (part.isEmpty()) continue;
            if (sb.length() > 0) sb.append(' ');
            sb.append(Character.toUpperCase(part.charAt(0))).append(part.substring(1));
        }
        return sb.toString();
    }
}
