package me.lothcat.farmingplus.Plugin.Listeners;

import io.papermc.paper.event.block.BlockPreDispenseEvent;
import io.papermc.paper.event.player.PrePlayerAttackEntityEvent;
import me.lothcat.farmingplus.Plugin.Items;
import me.lothcat.farmingplus.Plugin.Managers.CharmManager;
import me.lothcat.farmingplus.Plugin.Managers.CropManager;
import me.lothcat.farmingplus.Plugin.Stats.CropStats;
import me.lothcat.farmingplus.Plugin.Visuals.Occupied;
import net.kyori.adventure.text.Component;
import org.bukkit.GameMode;
import org.bukkit.Location;
import org.bukkit.Material;
import org.bukkit.Sound;
import org.bukkit.block.Block;
import org.bukkit.block.BlockFace;
import org.bukkit.block.Dispenser;
import org.bukkit.block.data.Directional;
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
import org.bukkit.event.world.ChunkUnloadEvent;
import org.bukkit.inventory.EquipmentSlot;
import org.bukkit.inventory.Inventory;
import org.bukkit.inventory.ItemStack;

import java.util.Locale;

public final class CropListener implements Listener {
    private final CropManager crops;
    private final CropStats stats;
    private final CharmManager charms;

    public CropListener(CropManager crops, CropStats stats, CharmManager charms) {
        this.crops = crops;
        this.stats = stats;
        this.charms = charms;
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

        // A crop that is two blocks high from the moment it's planted needs the space above as well
        if (type.isTallAt(0)) {
            Block above = target.getRelative(BlockFace.UP);
            if (!above.getType().isAir() || Occupied.at(above)) {
                p.sendActionBar(Component.text("This needs two blocks of space to be planted."));
                return;
            }
        }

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
        if (isBoneMeal(held)) {
            if (crops.fertilize(crop)) {
                if (p.getGameMode() != GameMode.CREATIVE) held.subtract();
                return;
            }
            if (crops.needsRoomAbove(crop)) {
                p.sendActionBar(Component.text("It needs room above to grow any taller."));
                return;
            }
            // fully grown + bone meal falls through to harvest
        }
        if (crops.harvest(crop, charms.total(p, CharmManager.Stat.CROP_FORTUNE))) stats.recordHarvest(p, crop.type.id());
    }

    // ------------------------------------------------------------------
    // Dispensers with bone meal
    // ------------------------------------------------------------------

    /**
     * Vanilla bone meal only works on blocks, and our crops are entities on an air block, so a dispenser
     * on its own would just click and fail. This makes a dispenser grow the crop in front of it by one stage.
     *
     * BlockPreDispenseEvent is used (not BlockDispenseEvent) because the server stops before touching
     * the dispenser's slot when it's cancelled, so the one bone meal can be taken out here. After
     * BlockDispenseEvent the server writes the slot back and would undo that.
     */
    @EventHandler(ignoreCancelled = true)
    public void onDispenseBoneMeal(BlockPreDispenseEvent e) {
        if (!isBoneMeal(e.getItemStack())) return;
        Block dispenser = e.getBlock();
        if (dispenser.getType() != Material.DISPENSER) return;            // droppers just drop the item
        if (!(dispenser.getBlockData() instanceof Directional facing)) return;

        CropManager.PlacedCrop crop = crops.cropAt(dispenser.getRelative(facing.getFacing()));
        if (crop == null) return;                                          // not ours: vanilla handles it
        e.setCancelled(true);

        Location at = dispenser.getLocation().add(0.5, 0.5, 0.5);
        if (!crops.fertilize(crop)) {
            // Same as vanilla when bone meal can't be used: a click, and the bone meal stays put
            at.getWorld().playSound(at, Sound.BLOCK_DISPENSER_FAIL, 1f, 1.2f);
            return;
        }
        if (dispenser.getState(false) instanceof Dispenser d) {
            Inventory inv = d.getInventory();
            ItemStack slot = inv.getItem(e.getSlot());
            if (slot != null && isBoneMeal(slot)) {
                slot.subtract();
                inv.setItem(e.getSlot(), slot.isEmpty() ? null : slot);
            }
        }
        at.getWorld().playSound(at, Sound.BLOCK_DISPENSER_DISPENSE, 1f, 1f);
    }

    /** Plain vanilla bone meal (a custom item that happens to be made from bone meal doesn't count). */
    private static boolean isBoneMeal(ItemStack item) {
        return item != null && item.getType() == Material.BONE_MEAL && Items.idOf(item) == null;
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
        double fortune = ripe ? charms.total(p, CharmManager.Stat.CROP_FORTUNE) : 0;
        crops.breakAt(crop.block, mode != GameMode.CREATIVE, fortune);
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