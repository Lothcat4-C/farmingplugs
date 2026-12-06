package me.lothcat.farmingplus.Plugin.Listeners;


import io.papermc.paper.event.player.PrePlayerAttackEntityEvent;
import me.lothcat.farmingplus.Plugin.Items;
import me.lothcat.farmingplus.Plugin.Managers.ManagerHelpers.Ingredients;
import me.lothcat.farmingplus.Plugin.Managers.PotManager;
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

public final class PotListener implements Listener {
    private final PotManager pots;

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
    // Right-click a pot: serve food, add an ingredient, or check its status
    // ------------------------------------------------------------------

    @EventHandler
    public void onInteractPot(PlayerInteractEntityEvent e) {
        if (e.getHand() != EquipmentSlot.HAND) return;
        PotManager.PlacedPot pot = pots.byHitbox(e.getRightClicked().getUniqueId());
        if (pot == null) return;
        e.setCancelled(true);

        Player p = e.getPlayer();
        ItemStack held = p.getInventory().getItemInMainHand();
        boolean hasItem = !held.getType().isAir();

        // Holding a pot: don't interact with this one by accident while placing another beside it
        if (hasItem && pots.isPotItem(Items.idOf(held))) return;

        String key = hasItem ? Ingredients.keyOf(held) : null;

        // 1. Serve a portion into the recipe's container
        if (hasItem && pot.state == PotManager.State.DONE) {
            PotManager.PotRecipe recipe = pots.recipeOf(pot);
            if (recipe != null && Ingredients.tokenMatches(recipe.container(), key)) {
                ItemStack food = pots.serve(pot);
                if (food != null) {
                    if (p.getGameMode() != GameMode.CREATIVE) held.subtract();
                    RemainderListener.give(p, food, 1);
                    Location loc = pot.block.getLocation().add(0.5, 0.5, 0.5);
                    loc.getWorld().playSound(loc, Sound.ITEM_BOTTLE_FILL, 0.8f, 0.9f);
                    return;
                }
            }
        }

        // 2. Add an ingredient
        if (hasItem && pots.isIngredient(key)) {
            switch (pot.state) {
                case EMPTY, FILLING -> addIngredient(p, pot, held, key);
                case COOKING -> p.sendActionBar(Component.text("It's already cooking. Left-click the pot to take it back."));
                case DONE -> p.sendActionBar(Component.text("Serve the food first, or left-click the pot to pick it up."));
            }
            return;
        }

        // 3. Anything else (empty hand, an unrelated item): show what the pot is doing
        p.sendActionBar(Component.text(pots.status(pot)));
    }

    private void addIngredient(Player p, PotManager.PlacedPot pot, ItemStack held, String key) {
        Location loc = pot.block.getLocation().add(0.5, 0.5, 0.5);
        switch (pots.tryAdd(pot, key)) {
            case ADDED -> {
                if (p.getGameMode() != GameMode.CREATIVE) held.subtract();
                loc.getWorld().playSound(loc, Sound.BLOCK_WATER_AMBIENT, 0.6f, 1.4f);
                p.sendActionBar(Component.text("Added. In the pot: " + Ingredients.summary(pot.contents) + "."));
            }
            case STARTED -> {
                if (p.getGameMode() != GameMode.CREATIVE) held.subtract();
                loc.getWorld().playSound(loc, Sound.BLOCK_WATER_AMBIENT, 0.6f, 1.4f);
                p.sendActionBar(Component.text(pots.status(pot)));
            }
            case REFUSED -> p.sendActionBar(Component.text("That doesn't go with what's in the pot."));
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
