package me.lothcat.farmingplus.Plugin.Listeners;

import io.papermc.paper.event.player.PrePlayerAttackEntityEvent;
import me.lothcat.farmingplus.Plugin.Items;
import me.lothcat.farmingplus.Plugin.Managers.CropManager;
import me.lothcat.farmingplus.Plugin.Stats.CropStats;
import me.lothcat.farmingplus.Plugin.Visuals.Occupied;
import net.kyori.adventure.text.Component;
import org.bukkit.GameMode;
import org.bukkit.Material;
import org.bukkit.block.Block;
import org.bukkit.block.BlockFace;
import org.bukkit.entity.Player;
import org.bukkit.event.EventHandler;
import org.bukkit.event.EventPriority;
import org.bukkit.event.Listener;
import org.bukkit.event.block.Action;
import org.bukkit.event.block.BlockBreakEvent;
import org.bukkit.event.player.PlayerInteractEntityEvent;
import org.bukkit.event.player.PlayerInteractEvent;
import org.bukkit.event.world.EntitiesLoadEvent;
import org.bukkit.event.world.EntitiesUnloadEvent;
import org.bukkit.inventory.EquipmentSlot;
import org.bukkit.inventory.ItemStack;
import org.bukkit.event.world.ChunkUnloadEvent;

import java.lang.annotation.Target;
import java.util.Locale;

public final class CropListener implements Listener {
    private final CropManager crops;
    private final CropStats stats;

    public CropListener(CropManager crops, CropStats stats) {
        this.crops = crops;
        this.stats = stats;
    }

    // ------------------------------------------------------------------
    // Planting
    // ------------------------------------------------------------------

    @EventHandler
    public void onPlant(PlayerInteractEvent e) {
        if (e.getHand() != EquipmentSlot.HAND || e.getAction() != Action.RIGHT_CLICK_BLOCK) return;
        String id = Items.idOf(e.getItem());
        if (id == null) return;
        CropManager.CropType type = crops.typeForSeed(id);
        if (type == null) return;

        e.setCancelled(true);                       // stop vanilla from using our seed item
        if (e.getBlockFace() != BlockFace.UP) return;
        Block soil = e.getClickedBlock();
        if (soil == null) return;

        Player p = e.getPlayer();
        if (!type.canGrowOn(soil.getType())) {
            p.sendActionBar(Component.text("This can't be planted on "
                    + soil.getType().name().toLowerCase(Locale.ROOT).replace('_', ' ') + "."));
            return;
        }

        Block target = soil.getRelative(BlockFace.UP);
        if (!target.getType().isAir() || Occupied.at(target)) return;

        if (type.rateIn(target.getBiome()) <= 0) {
            p.sendActionBar(Component.text("This can't grow in this biome."));
            return;
        }

        crops.plant(target, type);
        stats.add(p, type.id(), "planted", 1);
        if (p.getGameMode() != GameMode.CREATIVE) p.getInventory().getItemInMainHand().subtract();
    }

    // ------------------------------------------------------------------
    // Right-click on a crop: bone meal or harvest
    // ------------------------------------------------------------------

    @EventHandler
    public void onInteractCrop(PlayerInteractEntityEvent e) {
        if (e.getHand() != EquipmentSlot.HAND) return;
        CropManager.PlacedCrop crop = crops.byHitbox(e.getRightClicked().getUniqueId());
        if (crop == null) return;
        e.setCancelled(true);

        Player p = e.getPlayer();
        ItemStack held = p.getInventory().getItemInMainHand();
        if (held.getType() == Material.BONE_MEAL && crops.fertilize(crop)) {
            if (p.getGameMode() != GameMode.CREATIVE) held.subtract();
            return;                                   // fully grown + bone meal falls through to harvest
        }
        if (crops.harvest(crop)) stats.recordHarvest(p, crop.type.id());
    }

    // ------------------------------------------------------------------
    // Left-click on a crop: break it
    // ------------------------------------------------------------------

    @EventHandler
    public void onAttackCrop(PrePlayerAttackEntityEvent e) {
        CropManager.PlacedCrop crop = crops.byHitbox(e.getAttacked().getUniqueId());
        if (crop == null) return;
        e.setCancelled(true);                         // skip vanilla attack sounds/logic

        Player p = e.getPlayer();
        GameMode mode = p.getGameMode();
        if (mode == GameMode.ADVENTURE || mode == GameMode.SPECTATOR) return;

        // Give claim/protection plugins a chance to veto the break
        BlockBreakEvent breakEvent = new BlockBreakEvent(crop.block, p);
        if (!breakEvent.callEvent()) return;          // callEvent() returns false if cancelled

        boolean ripe = crop.stage >= crop.type.maxStage();
        crops.breakAt(crop.block, mode != GameMode.CREATIVE);
        if (ripe && mode != GameMode.CREATIVE) stats.recordHarvest(p, crop.type.id());
    }

    // ------------------------------------------------------------------
    // Wild seeds from breaking grass etc.
    // ------------------------------------------------------------------

    @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
    public void onBreakWild(BlockBreakEvent e) {
        if (e.getPlayer().getGameMode() == GameMode.CREATIVE || !e.isDropItems()) return;
        crops.rollWildDrops(e.getBlock());
    }

    // ------------------------------------------------------------------
    // Persistence hooks
    // ------------------------------------------------------------------

    @EventHandler
    public void onEntitiesLoad(EntitiesLoadEvent e) {
        crops.loadChunk(e.getChunk());
    }

    @EventHandler
    public void onEntitiesUnload(EntitiesUnloadEvent e) {
        crops.unloadChunk(e.getChunk());
    }

    @EventHandler
    public void onChunkUnload(ChunkUnloadEvent e) {
        crops.flushChunk(e.getChunk());
    }
}