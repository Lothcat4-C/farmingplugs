package me.lothcat.farmingplus.Plugin.Listeners;

import me.lothcat.farmingplus.Plugin.Listeners.Menus.FishIndexMenu;
import me.lothcat.farmingplus.Plugin.Listeners.Menus.StatsMenu;
import org.bukkit.event.EventHandler;
import org.bukkit.event.Listener;
import org.bukkit.event.inventory.InventoryClickEvent;
import org.bukkit.event.inventory.InventoryDragEvent;
import org.bukkit.inventory.InventoryHolder;
import org.bukkit.plugin.java.JavaPlugin;

/** Read-only menus: nothing can be taken out or put in. */
public final class MenuListener implements Listener {
    private final JavaPlugin plugin;

    public MenuListener(JavaPlugin plugin) {
        this.plugin = plugin;
    }

    private static boolean isMenu(InventoryHolder holder) {
        return holder instanceof StatsMenu || holder instanceof FishIndexMenu;
    }

    @EventHandler
    public void onClick(InventoryClickEvent e) {
        InventoryHolder holder = e.getInventory().getHolder(false);
        if (!isMenu(holder)) return;
        e.setCancelled(true);
        if (holder instanceof FishIndexMenu menu && e.getClickedInventory() == e.getView().getTopInventory()) {
            int slot = e.getRawSlot();
            // Opening another inventory inside a click event isn't safe, so turn the page next tick
            plugin.getServer().getScheduler().runTask(plugin, () -> menu.click(slot));
        }
    }

    @EventHandler
    public void onDrag(InventoryDragEvent e) {
        if (isMenu(e.getInventory().getHolder(false))) e.setCancelled(true);
    }
}
