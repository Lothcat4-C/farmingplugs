package me.lothcat.farmingplus.Plugin.Listeners;

import io.papermc.paper.event.player.PrePlayerAttackEntityEvent;
import me.lothcat.farmingplus.Plugin.Items;
import me.lothcat.farmingplus.Plugin.Managers.ManagerHelpers.Ingredients;
import me.lothcat.farmingplus.Plugin.Managers.RackManager;
import me.lothcat.farmingplus.Plugin.Visuals.Occupied;
import net.kyori.adventure.text.Component;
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
import org.bukkit.event.player.PlayerInteractEntityEvent;
import org.bukkit.event.player.PlayerInteractEvent;
import org.bukkit.event.world.ChunkUnloadEvent;
import org.bukkit.event.world.EntitiesLoadEvent;
import org.bukkit.event.world.EntitiesUnloadEvent;
import org.bukkit.inventory.EquipmentSlot;
import org.bukkit.inventory.ItemStack;

import java.util.List;

/**
 * Drying rack controls:
 *   right-click with something dryable   hang one on the rack (up to 4)
 *   right-click with an empty hand       take everything that's dry (or, if nothing is, the last thing hung)
 *   right-click with anything else       see how the drying is going
 *   left-click                           pick the rack up, with everything on it
 */
public final class RackListener implements Listener {
    private final RackManager racks;

    public RackListener(RackManager racks) {
        this.racks = racks;
    }

    // ------------------------------------------------------------------
    // Placing a rack
    // ------------------------------------------------------------------

    @EventHandler
    public void onPlaceRack(PlayerInteractEvent e) {
        if (e.getHand() != EquipmentSlot.HAND || e.getAction() != Action.RIGHT_CLICK_BLOCK) return;
        if (!racks.isRackItem(Items.idOf(e.getItem()))) return;

        e.setCancelled(true);
        Block support = e.getClickedBlock();
        if (support == null || e.getBlockFace() != BlockFace.UP || !support.getType().isSolid()) return;

        Block target = support.getRelative(BlockFace.UP);
        if (!target.getType().isAir() || Occupied.at(target)) return;

        Player p = e.getPlayer();
        // Face the player, snapped to 90 degrees so the bar lines up with the block grid
        float yaw = Math.round((p.getLocation().getYaw() + 180f) / 90f) * 90f;
        racks.place(target, yaw);

        target.getWorld().playSound(target.getLocation().add(0.5, 0.5, 0.5), Sound.BLOCK_WOOD_PLACE, 1f, 1f);
        if (p.getGameMode() != GameMode.CREATIVE) p.getInventory().getItemInMainHand().subtract();
    }

    // ------------------------------------------------------------------
    // Right-click a rack: hang, take, or check
    // ------------------------------------------------------------------

    @EventHandler
    public void onInteractRack(PlayerInteractEntityEvent e) {
        if (e.getHand() != EquipmentSlot.HAND) return;
        RackManager.PlacedRack rack = racks.byHitbox(e.getRightClicked().getUniqueId());
        if (rack == null) return;
        e.setCancelled(true);

        Player p = e.getPlayer();
        ItemStack held = p.getInventory().getItemInMainHand();
        boolean hasItem = !held.getType().isAir();

        // Holding a rack: don't interact with this one by accident while placing another beside it
        if (hasItem && racks.isRackItem(Items.idOf(held))) return;

        Location loc = rack.block.getLocation().add(0.5, 0.6, 0.5);

        if (hasItem && racks.recipeFor(Ingredients.keyOf(held)) != null) {
            switch (racks.hang(rack, Ingredients.keyOf(held))) {
                case ADDED -> {
                    if (p.getGameMode() != GameMode.CREATIVE) held.subtract();
                    loc.getWorld().playSound(loc, Sound.BLOCK_WOOL_PLACE, 0.7f, 1.2f);
                    p.sendActionBar(Component.text(racks.status(rack)));
                }
                case FULL -> p.sendActionBar(Component.text("The rack is full (" + RackManager.SLOTS + " items)."));
                case REFUSED -> p.sendActionBar(Component.text(racks.status(rack)));
            }
            return;
        }

        if (!hasItem) {
            List<ItemStack> taken = racks.take(rack);
            if (!taken.isEmpty()) {
                for (ItemStack item : taken) RemainderListener.give(p, item, item.getAmount());
                loc.getWorld().playSound(loc, Sound.ENTITY_ITEM_PICKUP, 0.5f, 1.2f);
                return;
            }
        }
        p.sendActionBar(Component.text(racks.status(rack)));
    }

    // ------------------------------------------------------------------
    // Left-click a rack: pick it up
    // ------------------------------------------------------------------

    @EventHandler
    public void onAttackRack(PrePlayerAttackEntityEvent e) {
        RackManager.PlacedRack rack = racks.byHitbox(e.getAttacked().getUniqueId());
        if (rack == null) return;
        e.setCancelled(true);

        Player p = e.getPlayer();
        GameMode mode = p.getGameMode();
        if (mode == GameMode.ADVENTURE || mode == GameMode.SPECTATOR) return;

        // Give claim/protection plugins a chance to veto it
        BlockBreakEvent check = new BlockBreakEvent(rack.block, p);
        if (!check.callEvent()) return;

        Location loc = rack.block.getLocation().add(0.5, 0.5, 0.5);
        for (ItemStack item : racks.pickUp(rack)) RemainderListener.give(p, item, item.getAmount());
        loc.getWorld().playSound(loc, Sound.ENTITY_ITEM_PICKUP, 0.6f, 1.0f);
    }

    // ------------------------------------------------------------------
    // Protection and persistence hooks
    // ------------------------------------------------------------------

    @EventHandler(ignoreCancelled = true)
    public void onBlockPlace(BlockPlaceEvent e) {
        if (racks.isRack(e.getBlock())) e.setCancelled(true);
    }

    @EventHandler
    public void onEntitiesLoad(EntitiesLoadEvent e) {
        racks.loadChunk(e.getChunk());
    }

    @EventHandler
    public void onEntitiesUnload(EntitiesUnloadEvent e) {
        racks.unloadChunk(e.getChunk());
    }

    /** Rack progress is saved in batches, so write any pending progress right before the chunk unloads. */
    @EventHandler
    public void onChunkUnload(ChunkUnloadEvent e) {
        racks.flushChunk(e.getChunk());
    }
}
