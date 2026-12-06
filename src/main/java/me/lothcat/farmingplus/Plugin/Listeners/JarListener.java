package me.lothcat.farmingplus.Plugin.Listeners;

import io.papermc.paper.event.player.PrePlayerAttackEntityEvent;
import me.lothcat.farmingplus.Plugin.Items;
import me.lothcat.farmingplus.Plugin.Managers.CropManager;
import me.lothcat.farmingplus.Plugin.Managers.JarManager;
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
import org.bukkit.event.world.EntitiesLoadEvent;
import org.bukkit.event.world.EntitiesUnloadEvent;
import org.bukkit.inventory.EquipmentSlot;
import org.bukkit.inventory.ItemStack;

public final class JarListener implements Listener {
    private final JarManager jars;
    private final CropManager crops;

    public JarListener(JarManager jars, CropManager crops) {
        this.jars = jars;
        this.crops = crops;
    }

    // ------------------------------------------------------------------
    // Placing a jar (empty, or a finished one as decoration)
    // ------------------------------------------------------------------

    @EventHandler
    public void onPlaceJar(PlayerInteractEvent e) {
        if (e.getHand() != EquipmentSlot.HAND || e.getAction() != Action.RIGHT_CLICK_BLOCK) return;
        String id = Items.idOf(e.getItem());
        if (!jars.isJarItem(id)) return;

        e.setCancelled(true);
        Block support = e.getClickedBlock();
        if (support == null || e.getBlockFace() != BlockFace.UP || !support.getType().isSolid()) return;

        Block target = support.getRelative(BlockFace.UP);
        if (!target.getType().isAir() || crops.isCrop(target) || jars.isJar(target)) return;

        Player p = e.getPlayer();
        float yaw = Math.round((p.getLocation().getYaw() + 180f) / 45f) * 45f;   // face the player, snapped to 45 degrees
        if (id.equals(JarManager.JAR_ID)) jars.placeEmpty(target, yaw);
        else jars.placeFilled(target, id, yaw);

        target.getWorld().playSound(target.getLocation().add(0.5, 0.5, 0.5), Sound.BLOCK_GLASS_PLACE, 1f, 1f);
        if (p.getGameMode() != GameMode.CREATIVE) p.getInventory().getItemInMainHand().subtract();
    }

    // ------------------------------------------------------------------
    // Right-click a jar: add an ingredient, or pick it up
    // ------------------------------------------------------------------

    @EventHandler
    public void onInteractJar(PlayerInteractEntityEvent e) {
        if (e.getHand() != EquipmentSlot.HAND) return;
        JarManager.PlacedJar jar = jars.byHitbox(e.getRightClicked().getUniqueId());
        if (jar == null) return;
        e.setCancelled(true);

        Player p = e.getPlayer();
        ItemStack held = p.getInventory().getItemInMainHand();
        boolean hasItem = !held.getType().isAir();

        // Holding a jar: don't pick this one up by accident while placing another beside it
        if (hasItem && jars.isJarItem(Items.idOf(held))) return;

        if (hasItem) {
            String key = JarManager.keyOf(held);
            if (jars.isIngredient(key)) {
                if (jar.state == JarManager.State.EMPTY || jar.state == JarManager.State.FILLING) {
                    addIngredient(p, jar, held, key);
                    return;
                }
                if (jar.state == JarManager.State.PROCESSING) {
                    p.sendActionBar(Component.text("It's still working (" + jars.secondsLeft(jar)
                            + "s left). Click with an empty hand to take it back."));
                    return;
                }
                // DONE: fall through and pick it up
            }
        }
        pickUp(p, jar);
    }

    private void addIngredient(Player p, JarManager.PlacedJar jar, ItemStack held, String key) {
        Location loc = jar.block.getLocation().add(0.5, 0.4, 0.5);
        switch (jars.tryAdd(jar, key)) {
            case ADDED -> {
                if (p.getGameMode() != GameMode.CREATIVE) held.subtract();
                loc.getWorld().playSound(loc, Sound.ITEM_BOTTLE_FILL, 0.8f, 1.1f);
                p.sendActionBar(Component.text("Added to the jar."));
            }
            case STARTED -> {
                if (p.getGameMode() != GameMode.CREATIVE) held.subtract();
                loc.getWorld().playSound(loc, Sound.ITEM_BOTTLE_FILL, 0.8f, 1.1f);
                p.sendActionBar(Component.text("The jar is working... ready in " + jars.secondsLeft(jar) + "s."));
            }
            case REFUSED -> p.sendActionBar(Component.text("That doesn't go with what's in the jar."));
        }
    }

    // ------------------------------------------------------------------
    // Left-click a jar: pick it up
    // ------------------------------------------------------------------

    @EventHandler
    public void onAttackJar(PrePlayerAttackEntityEvent e) {
        JarManager.PlacedJar jar = jars.byHitbox(e.getAttacked().getUniqueId());
        if (jar == null) return;
        e.setCancelled(true);
        pickUp(e.getPlayer(), jar);
    }

    private void pickUp(Player p, JarManager.PlacedJar jar) {
        GameMode mode = p.getGameMode();
        if (mode == GameMode.ADVENTURE || mode == GameMode.SPECTATOR) return;

        // Give claim/protection plugins a chance to veto it
        BlockBreakEvent check = new BlockBreakEvent(jar.block, p);
        if (!check.callEvent()) return;

        Location loc = jar.block.getLocation().add(0.5, 0.4, 0.5);
        for (ItemStack item : jars.pickUp(jar)) RemainderListener.give(p, item, item.getAmount());
        loc.getWorld().playSound(loc, Sound.ENTITY_ITEM_PICKUP, 0.6f, 1.2f);
    }

    // ------------------------------------------------------------------
    // Protection and persistence hooks
    // ------------------------------------------------------------------

    @EventHandler(ignoreCancelled = true)
    public void onBlockPlace(BlockPlaceEvent e) {
        if (jars.isJar(e.getBlock())) e.setCancelled(true);
    }

    @EventHandler
    public void onEntitiesLoad(EntitiesLoadEvent e) {
        jars.loadChunk(e.getChunk());
    }

    @EventHandler
    public void onEntitiesUnload(EntitiesUnloadEvent e) {
        jars.unloadChunk(e.getChunk());
    }
}