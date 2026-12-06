package me.lothcat.farmingplus.Plugin.Listeners;


import io.papermc.paper.event.player.PrePlayerAttackEntityEvent;
import me.lothcat.farmingplus.Plugin.Items;
import me.lothcat.farmingplus.Plugin.Listeners.Menus.PotMenu;
import me.lothcat.farmingplus.Plugin.Managers.PotManager;
import me.lothcat.farmingplus.Plugin.Visuals.Occupied;
import org.bukkit.GameMode;
import org.bukkit.Location;
import org.bukkit.Sound;
import org.bukkit.block.Block;
import org.bukkit.block.BlockFace;
import org.bukkit.entity.Player;
import org.bukkit.event.EventHandler;
import org.bukkit.event.Listener;
import org.bukkit.event.block.Action;
import org.bukkit.event.block.BlockBreakEvent;
import org.bukkit.event.block.BlockPlaceEvent;
import org.bukkit.event.inventory.InventoryClickEvent;
import org.bukkit.event.inventory.InventoryCloseEvent;
import org.bukkit.event.inventory.InventoryDragEvent;
import org.bukkit.event.player.PlayerInteractEntityEvent;
import org.bukkit.event.player.PlayerInteractEvent;
import org.bukkit.event.world.ChunkUnloadEvent;
import org.bukkit.event.world.EntitiesLoadEvent;
import org.bukkit.event.world.EntitiesUnloadEvent;
import org.bukkit.inventory.EquipmentSlot;
import org.bukkit.inventory.Inventory;
import org.bukkit.inventory.ItemStack;

import java.util.ArrayList;
import java.util.HashSet;
import java.util.Set;

public final class PotListener implements Listener {
    private final PotManager pots;
    private final Set<PotMenu> openMenus = new HashSet<>();

    public PotListener(PotManager pots) {
        this.pots = pots;
    }

    // ------------------------------------------------------------------
    // Placing a pot
    // ------------------------------------------------------------------

    @EventHandler
    public void onPlacePot(PlayerInteractEvent e) {
        if (e.getHand() != EquipmentSlot.HAND || e.getAction() != Action.RIGHT_CLICK_BLOCK) return;
        if (!pots.isPotItem(Items.idOf(e.getItem()))) return;

        e.setCancelled(true);
        Block support = e.getClickedBlock();
        if (support == null || e.getBlockFace() != BlockFace.UP || !pots.canSupport(support)) return;

        Block target = support.getRelative(BlockFace.UP);
        if (!target.getType().isAir() || Occupied.at(target)) return;

        Player p = e.getPlayer();
        float yaw = Math.round((p.getLocation().getYaw() + 180f) / 45f) * 45f;   // face the player, snapped to 45 degrees
        pots.place(target, yaw);

        target.getWorld().playSound(target.getLocation().add(0.5, 0.5, 0.5), Sound.BLOCK_METAL_PLACE, 1f, 0.9f);
        if (p.getGameMode() != GameMode.CREATIVE) p.getInventory().getItemInMainHand().subtract();
    }

    // ------------------------------------------------------------------
    // Right-click a pot: open its menu
    // ------------------------------------------------------------------

    @EventHandler
    public void onInteractPot(PlayerInteractEntityEvent e) {
        if (e.getHand() != EquipmentSlot.HAND) return;
        PotManager.PlacedPot pot = pots.byHitbox(e.getRightClicked().getUniqueId());
        if (pot == null) return;
        e.setCancelled(true);

        Player p = e.getPlayer();
        // Holding a pot: don't open this one by accident while placing another beside it
        if (pots.isPotItem(Items.idOf(p.getInventory().getItemInMainHand()))) return;
        if (p.getGameMode() == GameMode.SPECTATOR) return;

        PotMenu menu = new PotMenu(pots, pot, p);
        p.openInventory(menu.getInventory());
        openMenus.add(menu);
    }

    // ------------------------------------------------------------------
    // The pot menu
    // ------------------------------------------------------------------

    @EventHandler
    public void onMenuClick(InventoryClickEvent e) {
        if (!(e.getView().getTopInventory().getHolder(false) instanceof PotMenu menu)) return;
        e.setCancelled(true);                                  // nothing moves by itself: the menu decides
        Inventory clicked = e.getClickedInventory();
        if (clicked == null) return;
        if (!e.getClick().isLeftClick() && !e.getClick().isRightClick()) return;   // no number keys, drops, double-clicks
        boolean shift = e.isShiftClick();
        if (clicked == e.getView().getTopInventory()) menu.clickTop(e.getSlot(), shift);
        else menu.clickBottom(clicked, e.getSlot(), shift);
    }

    @EventHandler
    public void onMenuDrag(InventoryDragEvent e) {
        if (e.getView().getTopInventory().getHolder(false) instanceof PotMenu) e.setCancelled(true);
    }

    @EventHandler
    public void onMenuClose(InventoryCloseEvent e) {
        if (e.getInventory().getHolder(false) instanceof PotMenu menu) openMenus.remove(menu);
    }

    /** Once a second: redraw open menus (progress, heat), and close any whose pot is gone or out of reach. */
    public void tickMenus() {
        if (openMenus.isEmpty()) return;
        for (PotMenu menu : new ArrayList<>(openMenus)) {
            Player viewer = menu.viewer();
            if (!viewer.isOnline() || viewer.getOpenInventory().getTopInventory().getHolder(false) != menu) {
                openMenus.remove(menu);
            } else if (!menu.usable()) {
                openMenus.remove(menu);
                viewer.closeInventory();
            } else {
                menu.render();
            }
        }
    }

    // ------------------------------------------------------------------
    // Left-click a pot: pick it up
    // ------------------------------------------------------------------

    @EventHandler
    public void onAttackPot(PrePlayerAttackEntityEvent e) {
        PotManager.PlacedPot pot = pots.byHitbox(e.getAttacked().getUniqueId());
        if (pot == null) return;
        e.setCancelled(true);

        Player p = e.getPlayer();
        GameMode mode = p.getGameMode();
        if (mode == GameMode.ADVENTURE || mode == GameMode.SPECTATOR) return;

        // Give claim/protection plugins a chance to veto it
        BlockBreakEvent check = new BlockBreakEvent(pot.block, p);
        if (!check.callEvent()) return;

        Location loc = pot.block.getLocation().add(0.5, 0.5, 0.5);
        for (ItemStack item : pots.pickUp(pot)) RemainderListener.give(p, item, item.getAmount());
        loc.getWorld().playSound(loc, Sound.ENTITY_ITEM_PICKUP, 0.6f, 1.0f);
    }

    // ------------------------------------------------------------------
    // Protection and persistence hooks
    // ------------------------------------------------------------------

    @EventHandler(ignoreCancelled = true)
    public void onBlockPlace(BlockPlaceEvent e) {
        if (pots.isPot(e.getBlock())) e.setCancelled(true);
    }

    @EventHandler
    public void onEntitiesLoad(EntitiesLoadEvent e) {
        pots.loadChunk(e.getChunk());
    }

    @EventHandler
    public void onEntitiesUnload(EntitiesUnloadEvent e) {
        pots.unloadChunk(e.getChunk());
    }

    /** Pot progress is saved in batches, so write any pending progress right before the chunk unloads. */
    @EventHandler
    public void onChunkUnload(ChunkUnloadEvent e) {
        pots.flushChunk(e.getChunk());
    }
}
