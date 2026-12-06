package me.lothcat.farmingplus.Plugin.Listeners;


import me.lothcat.farmingplus.Plugin.Items;
import org.bukkit.entity.Player;
import org.bukkit.event.EventHandler;
import org.bukkit.event.EventPriority;
import org.bukkit.event.Listener;
import org.bukkit.event.inventory.CraftItemEvent;
import org.bukkit.inventory.ItemStack;

import java.util.HashMap;
import java.util.Map;

/**
 * Items with "remainder: <item>" in items.yml (a custom id or a vanilla material like BOWL)
 * give that item back when used up.
 *  - Eating: handled by the vanilla use_remainder component (set in ModItems).
 *  - Crafting: handled here, because vanilla has no component for crafting leftovers.
 */
public final class RemainderListener implements Listener {

    @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
    public void onCraft(CraftItemEvent e) {
        if (!(e.getWhoClicked() instanceof Player p)) return;

        Map<String, Integer> perCraft = new HashMap<>();   // custom item id -> how many of it go into one craft
        int crafts = Integer.MAX_VALUE;

        for (ItemStack item : e.getInventory().getMatrix()) {   // the grid as it was before this craft
            if (item == null || item.getType().isAir()) continue;
            crafts = Math.min(crafts, item.getAmount());
            String id = Items.idOf(item);
            if (id != null && Items.remainderOf(id) != null) perCraft.merge(id, 1, Integer::sum);
        }
        if (perCraft.isEmpty() || crafts == Integer.MAX_VALUE) return;
        if (!e.isShiftClick()) crafts = 1;                     // shift-click crafts as many as the ingredients allow

        for (Map.Entry<String, Integer> entry : perCraft.entrySet()) {
            ItemStack leftover = Items.remainderStack(entry.getKey());
            if (leftover != null) give(p, leftover, entry.getValue() * crafts);
        }
    }

    /** Adds items to the player's inventory in stack-sized pieces, dropping whatever doesn't fit. */
    public static void give(Player p, ItemStack prototype, int amount) {
        int max = Math.max(1, prototype.getMaxStackSize());
        while (amount > 0) {
            ItemStack part = prototype.clone();
            part.setAmount(Math.min(max, amount));
            amount -= part.getAmount();
            for (ItemStack left : p.getInventory().addItem(part).values()) {
                p.getWorld().dropItemNaturally(p.getLocation(), left);
            }
        }
    }
}