package me.lothcat.farmingplus.Plugin.Listeners;

import me.lothcat.farmingplus.Plugin.Managers.CropManager;
import org.bukkit.GameMode;
import org.bukkit.Material;
import org.bukkit.block.Block;
import org.bukkit.block.BlockFace;
import org.bukkit.event.EventHandler;
import org.bukkit.event.EventPriority;
import org.bukkit.event.Listener;
import org.bukkit.event.block.Action;
import org.bukkit.event.block.BlockBreakEvent;
import org.bukkit.event.block.BlockExplodeEvent;
import org.bukkit.event.block.BlockFadeEvent;
import org.bukkit.event.block.BlockFormEvent;
import org.bukkit.event.block.BlockFromToEvent;
import org.bukkit.event.block.BlockPistonExtendEvent;
import org.bukkit.event.block.BlockPistonRetractEvent;
import org.bukkit.event.block.BlockPlaceEvent;
import org.bukkit.event.entity.EntityChangeBlockEvent;
import org.bukkit.event.entity.EntityExplodeEvent;
import org.bukkit.event.player.PlayerBucketEmptyEvent;
import org.bukkit.event.player.PlayerInteractEvent;

import java.util.List;

public final class CropProtectionListener implements Listener {
    private final CropManager crops;

    public CropProtectionListener(CropManager crops) {
        this.crops = crops;
    }

    private boolean cropAbove(Block soil) {
        return crops.isCrop(soil.getRelative(BlockFace.UP));
    }

    /** Trampling only ever applies to farmland. */
    private boolean isProtectedSoil(Block b) {
        return b.getType() == Material.FARMLAND && cropAbove(b);
    }

    // ---- Soil is broken: the crop breaks with it ----
    @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
    public void onBreak(BlockBreakEvent e) {
        if (!crops.isSoil(e.getBlock().getType())) return;       // new: stone, logs, etc. stop here
        boolean drop = e.getPlayer().getGameMode() != GameMode.CREATIVE;
        crops.breakAt(e.getBlock().getRelative(BlockFace.UP), drop);
    }

    // ---- Nobody builds inside a crop's space (both blocks of a tall crop) ----
    @EventHandler(ignoreCancelled = true)
    public void onPlace(BlockPlaceEvent e) {
        if (crops.isCrop(e.getBlock())) e.setCancelled(true);
    }

    // ---- ...or empties a bucket into it ----
    @EventHandler(ignoreCancelled = true)
    public void onBucket(PlayerBucketEmptyEvent e) {
        if (crops.isCrop(e.getBlock())) e.setCancelled(true);
    }

    // ---- Snow doesn't settle inside a crop's space (a vanilla crop block would stop it too) ----
    @EventHandler(ignoreCancelled = true)
    public void onForm(BlockFormEvent e) {
        if (crops.hasCrops() && crops.isCrop(e.getBlock())) e.setCancelled(true);
    }

    // ---- Water / lava washes the crop away ----
    // Fluids fire this constantly, so skip the lookup entirely when no crops are loaded.
    @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
    public void onFlow(BlockFromToEvent e) {
        if (crops.hasCrops()) crops.breakAt(e.getToBlock(), true);
    }

    // ---- Explosions that destroy the soil take the crop with them ----
    @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
    public void onEntityExplode(EntityExplodeEvent e) {
        explode(e.blockList());
    }

    @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
    public void onBlockExplode(BlockExplodeEvent e) {
        explode(e.blockList());
    }

    private void explode(List<Block> blocks) {
        if (!crops.hasCrops()) return;
        for (Block b : blocks) crops.breakAt(b.getRelative(BlockFace.UP), false);
    }


    // ---- Fading / drying: soil holding a crop stays as it is ----
    @EventHandler(ignoreCancelled = true)
    public void onFade(BlockFadeEvent e) {
        Block b = e.getBlock();
        if (crops.isSoil(b.getType()) && cropAbove(b)) e.setCancelled(true);
    }

    // ---- Trampling by players ----
    @EventHandler
    public void onPlayerTrample(PlayerInteractEvent e) {
        if (e.getAction() != Action.PHYSICAL) return;
        Block b = e.getClickedBlock();
        if (b != null && isProtectedSoil(b)) e.setCancelled(true);
    }

    // ---- Trampling by mobs, or a falling block landing in a crop's space ----
    @EventHandler(ignoreCancelled = true)
    public void onEntityChangeBlock(EntityChangeBlockEvent e) {
        Block b = e.getBlock();
        if (isProtectedSoil(b) || crops.isCrop(b)) e.setCancelled(true);
    }

    // ---- Pistons: refuse to move anything touching a crop ----
    @EventHandler(ignoreCancelled = true)
    public void onPistonExtend(BlockPistonExtendEvent e) {
        if (crops.isCrop(e.getBlock().getRelative(e.getDirection()))) {   // the piston head's own space
            e.setCancelled(true);
            return;
        }
        if (touchesCrop(e.getBlocks(), e.getDirection())) e.setCancelled(true);
    }

    @EventHandler(ignoreCancelled = true)
    public void onPistonRetract(BlockPistonRetractEvent e) {
        if (touchesCrop(e.getBlocks(), e.getDirection())) e.setCancelled(true);
    }

    private boolean touchesCrop(List<Block> moved, BlockFace dir) {
        if (!crops.hasCrops()) return false;
        BlockFace back = dir.getOppositeFace();
        for (Block b : moved) {
            if (crops.isSoil(b.getType()) && cropAbove(b)) return true;       // moving the soil
            if (nextToCrop(b.getRelative(dir)) || nextToCrop(b.getRelative(back))) return true;   // into a crop's space
        }
        return false;
    }

    private boolean nextToCrop(Block dest) {
        return crops.isCrop(dest) || cropAbove(dest);
    }
}
