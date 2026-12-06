package me.lothcat.farmingplus.Plugin.Listeners;

import io.papermc.paper.event.player.PrePlayerAttackEntityEvent;
import me.lothcat.farmingplus.Plugin.Items;
import me.lothcat.farmingplus.Plugin.Managers.BoardManager;
import me.lothcat.farmingplus.Plugin.Managers.ManagerHelpers.Ingredients;
import me.lothcat.farmingplus.Plugin.Visuals.Occupied;
import net.kyori.adventure.text.Component;
import org.bukkit.GameMode;
import org.bukkit.Location;
import org.bukkit.Sound;
import org.bukkit.block.Block;
import org.bukkit.block.BlockFace;
import org.bukkit.entity.Item;
import org.bukkit.entity.Player;
import org.bukkit.event.EventHandler;
import org.bukkit.event.Listener;
import org.bukkit.event.block.Action;
import org.bukkit.event.block.BlockBreakEvent;
import org.bukkit.event.block.BlockPlaceEvent;
import org.bukkit.event.player.PlayerInteractEntityEvent;
import org.bukkit.event.player.PlayerInteractEvent;
import org.bukkit.event.player.PlayerQuitEvent;
import org.bukkit.event.world.EntitiesLoadEvent;
import org.bukkit.event.world.EntitiesUnloadEvent;
import org.bukkit.inventory.EquipmentSlot;
import org.bukkit.inventory.ItemStack;
import org.bukkit.util.Vector;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;

/**
 * Cutting board controls:
 *   right-click with an ingredient   lay it on the board
 *   left- or right-click with a knife  chop (several chops per recipe)
 *   right-click with an empty hand   take the ingredient back
 *   left-click with anything else    pick the board up (with whatever is on it)
 */
public final class BoardListener implements Listener {
    private static final long CHOP_COOLDOWN_MS = 250;   // stops click-spam from finishing a recipe instantly

    private final BoardManager boards;
    private final Map<UUID, Long> lastChop = new HashMap<>();

    public BoardListener(BoardManager boards) {
        this.boards = boards;
    }

    // ------------------------------------------------------------------
    // Placing a board
    // ------------------------------------------------------------------

    @EventHandler
    public void onPlaceBoard(PlayerInteractEvent e) {
        if (e.getHand() != EquipmentSlot.HAND || e.getAction() != Action.RIGHT_CLICK_BLOCK) return;
        if (!boards.isBoardItem(Items.idOf(e.getItem()))) return;

        e.setCancelled(true);
        Block support = e.getClickedBlock();
        if (support == null || e.getBlockFace() != BlockFace.UP || !support.getType().isSolid()) return;

        Block target = support.getRelative(BlockFace.UP);
        if (!target.getType().isAir() || Occupied.at(target)) return;

        Player p = e.getPlayer();
        float yaw = Math.round((p.getLocation().getYaw() + 180f) / 45f) * 45f;   // face the player, snapped to 45 degrees
        boards.place(target, yaw);

        target.getWorld().playSound(target.getLocation().add(0.5, 0.1, 0.5), Sound.BLOCK_WOOD_PLACE, 1f, 1.1f);
        if (p.getGameMode() != GameMode.CREATIVE) p.getInventory().getItemInMainHand().subtract();
    }

    // ------------------------------------------------------------------
    // Right-click a board
    // ------------------------------------------------------------------

    @EventHandler
    public void onInteractBoard(PlayerInteractEntityEvent e) {
        if (e.getHand() != EquipmentSlot.HAND) return;
        BoardManager.PlacedBoard board = boards.byHitbox(e.getRightClicked().getUniqueId());
        if (board == null) return;
        e.setCancelled(true);

        Player p = e.getPlayer();
        ItemStack held = p.getInventory().getItemInMainHand();
        boolean hasItem = !held.getType().isAir();

        // Holding a board: don't interact with this one by accident while placing another beside it
        if (hasItem && boards.isBoardItem(Items.idOf(held))) return;

        String key = hasItem ? Ingredients.keyOf(held) : null;

        // 1. Chop with the right tool
        if (hasItem && board.contents != null && boards.isAnyTool(key)) {
            p.swingMainHand();
            chop(p, board, held, key);
            return;
        }

        // 2. Lay an ingredient on the board
        if (hasItem && boards.recipeFor(key) != null) {
            if (board.contents != null) {
                p.sendActionBar(Component.text("There's already something on the board. Take it off with an empty hand."));
                return;
            }
            if (boards.putOn(board, key)) {
                if (p.getGameMode() != GameMode.CREATIVE) held.subtract();
                Location loc = board.block.getLocation().add(0.5, 0.1, 0.5);
                loc.getWorld().playSound(loc, Sound.BLOCK_WOOD_STEP, 0.8f, 1.3f);
                p.sendActionBar(Component.text(boards.status(board)));
            }
            return;
        }

        // 3. Empty hand: take the ingredient back
        if (!hasItem && board.contents != null) {
            ItemStack back = boards.takeOff(board);
            if (back != null) RemainderListener.give(p, back, back.getAmount());
            Location loc = board.block.getLocation().add(0.5, 0.1, 0.5);
            loc.getWorld().playSound(loc, Sound.ENTITY_ITEM_PICKUP, 0.5f, 1.3f);
            return;
        }

        // 4. Anything else: say what the board is doing
        p.sendActionBar(Component.text(boards.status(board)));
    }

    // ------------------------------------------------------------------
    // Left-click a board: chop if holding a knife, otherwise pick it up
    // ------------------------------------------------------------------

    @EventHandler
    public void onAttackBoard(PrePlayerAttackEntityEvent e) {
        BoardManager.PlacedBoard board = boards.byHitbox(e.getAttacked().getUniqueId());
        if (board == null) return;
        e.setCancelled(true);

        Player p = e.getPlayer();
        ItemStack held = p.getInventory().getItemInMainHand();
        String key = held.getType().isAir() ? null : Ingredients.keyOf(held);

        // A knife never picks the board up, so a missed chop can't knock it off the table
        if (key != null && boards.isAnyTool(key)) {
            if (board.contents != null) chop(p, board, held, key);
            else p.sendActionBar(Component.text(boards.status(board)));
            return;
        }
        pickUp(p, board);
    }

    private void chop(Player p, BoardManager.PlacedBoard board, ItemStack held, String key) {
        long now = System.currentTimeMillis();
        Long last = lastChop.get(p.getUniqueId());
        if (last != null && now - last < CHOP_COOLDOWN_MS) return;
        lastChop.put(p.getUniqueId(), now);

        List<ItemStack> results = new ArrayList<>();
        switch (boards.chop(board, key, results)) {
            case CHOPPED -> {
                damageTool(p, held);
                p.sendActionBar(Component.text(boards.status(board)));
            }
            case FINISHED -> {
                damageTool(p, held);
                Location top = board.block.getLocation().add(0.5, 0.2, 0.5);
                for (ItemStack item : results) {
                    Item dropped = top.getWorld().dropItem(top, item);
                    dropped.setVelocity(new Vector(0, 0.2, 0));     // a little hop off the board
                }
            }
            case WRONG_TOOL -> {
                BoardManager.BoardRecipe r = boards.recipeOf(board);
                p.sendActionBar(Component.text(r == null ? "This can't be cut."
                        : "You need a " + Ingredients.pretty(r.tool()) + " to cut this."));
            }
            case NOTHING -> p.sendActionBar(Component.text(boards.status(board)));
        }
    }

    /** One point of durability, like any tool use. Respects Unbreaking and breaks the tool at 0. */
    private static void damageTool(Player p, ItemStack held) {
        if (p.getGameMode() == GameMode.CREATIVE) return;
        held.damage(1, p);
    }

    private void pickUp(Player p, BoardManager.PlacedBoard board) {
        GameMode mode = p.getGameMode();
        if (mode == GameMode.ADVENTURE || mode == GameMode.SPECTATOR) return;

        // Give claim/protection plugins a chance to veto it
        BlockBreakEvent check = new BlockBreakEvent(board.block, p);
        if (!check.callEvent()) return;

        Location loc = board.block.getLocation().add(0.5, 0.1, 0.5);
        for (ItemStack item : boards.pickUp(board)) RemainderListener.give(p, item, item.getAmount());
        loc.getWorld().playSound(loc, Sound.ENTITY_ITEM_PICKUP, 0.6f, 1.0f);
    }

    // ------------------------------------------------------------------
    // Protection and persistence hooks
    // ------------------------------------------------------------------

    @EventHandler(ignoreCancelled = true)
    public void onBlockPlace(BlockPlaceEvent e) {
        if (boards.isBoard(e.getBlock())) e.setCancelled(true);
    }

    @EventHandler
    public void onEntitiesLoad(EntitiesLoadEvent e) {
        boards.loadChunk(e.getChunk());
    }

    @EventHandler
    public void onEntitiesUnload(EntitiesUnloadEvent e) {
        boards.unloadChunk(e.getChunk());
    }

    @EventHandler
    public void onQuit(PlayerQuitEvent e) {
        lastChop.remove(e.getPlayer().getUniqueId());
    }
}
