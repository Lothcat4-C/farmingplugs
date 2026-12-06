package me.lothcat.farmingplus.Plugin.Listeners;

import me.lothcat.farmingplus.Plugin.Managers.PoisonManager;
import net.kyori.adventure.text.Component;
import org.bukkit.GameMode;
import org.bukkit.NamespacedKey;
import org.bukkit.Sound;
import org.bukkit.damage.DamageSource;
import org.bukkit.damage.DamageType;
import org.bukkit.entity.Player;
import org.bukkit.event.EventHandler;
import org.bukkit.event.EventPriority;
import org.bukkit.event.Listener;
import org.bukkit.event.block.Action;
import org.bukkit.event.entity.PlayerDeathEvent;
import org.bukkit.event.player.PlayerInteractEvent;
import org.bukkit.event.player.PlayerItemConsumeEvent;
import org.bukkit.event.player.PlayerJoinEvent;
import org.bukkit.event.player.PlayerQuitEvent;
import org.bukkit.inventory.EquipmentSlot;
import org.bukkit.inventory.ItemStack;
import org.bukkit.persistence.PersistentDataType;
import org.bukkit.plugin.java.JavaPlugin;

import java.util.HashMap;
import java.util.Map;
import java.util.UUID;

/**
 * Poisoning food: hold a poison in the offhand and food in the main hand, then right-click.
 * Eating poisoned food applies the poison. A lethal poison's death is saved on the player, so logging
 * out doesn't escape it: it lands when they come back (if it's due by then).
 */
public final class PoisonListener implements Listener {
    /** Holding right-click repeats the use every few ticks; ignore repeats this close together. */
    private static final long REPEAT_MS = 400;

    private final JavaPlugin plugin;
    private final PoisonManager poisons;
    private final NamespacedKey deathAtKey;
    private final Map<UUID, Long> lastUse = new HashMap<>();

    public PoisonListener(JavaPlugin plugin, PoisonManager poisons) {
        this.plugin = plugin;
        this.poisons = poisons;
        this.deathAtKey = new NamespacedKey(plugin, "poison_death_at");
    }

    // ------------------------------------------------------------------
    // Poisoning food
    // ------------------------------------------------------------------

    @EventHandler(priority = EventPriority.LOW)
    public void onUse(PlayerInteractEvent e) {
        if (e.getAction() != Action.RIGHT_CLICK_AIR && e.getAction() != Action.RIGHT_CLICK_BLOCK) return;
        Player p = e.getPlayer();
        PoisonManager.Poison poison = poisons.poisonItem(p.getInventory().getItemInOffHand());
        if (poison == null) return;

        // With a poison in the offhand, right-click never eats, places or uses anything
        e.setCancelled(true);
        if (e.getHand() != EquipmentSlot.HAND) return;           // the offhand's own event: already stopped

        long now = System.currentTimeMillis();
        Long last = lastUse.get(p.getUniqueId());
        if (last != null && now - last < REPEAT_MS) return;
        lastUse.put(p.getUniqueId(), now);

        ItemStack food = p.getInventory().getItemInMainHand();
        if (!PoisonManager.isFood(food) || poisons.poisonItem(food) != null) {
            p.sendActionBar(Component.text("Hold food in your main hand to poison it."));
            return;
        }
        PoisonManager.Poison already = poisons.poisonIn(food);
        if (already != null && already.id().equals(poison.id())) {
            p.sendActionBar(Component.text("That's already poisoned with this."));
            return;
        }

        int covers = poison.covers() <= 0 ? food.getAmount() : poison.covers();
        if (food.getAmount() > covers) {
            // Only part of the stack: the poisoned part stays in the hand, the clean rest goes to the inventory
            ItemStack clean = food.clone();
            clean.setAmount(food.getAmount() - covers);
            food.setAmount(covers);
            poisons.mark(food, poison);
            p.getInventory().setItemInMainHand(food);
            RemainderListener.give(p, clean, clean.getAmount());
        } else {
            poisons.mark(food, poison);
            p.getInventory().setItemInMainHand(food);
        }

        if (p.getGameMode() != GameMode.CREATIVE) {
            ItemStack vial = p.getInventory().getItemInOffHand();
            vial.subtract();
            p.getInventory().setItemInOffHand(vial.isEmpty() ? null : vial);
        }
        // Only the poisoner hears it
        p.playSound(p.getLocation(), Sound.ITEM_BOTTLE_EMPTY, 0.5f, 1.3f);
        p.sendActionBar(Component.text("Poisoned " + covers + " item" + (covers == 1 ? "" : "s") + "."));
    }

    // ------------------------------------------------------------------
    // Eating it
    // ------------------------------------------------------------------

    @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
    public void onEat(PlayerItemConsumeEvent e) {
        PoisonManager.Poison poison = poisons.poisonIn(e.getItem());
        if (poison == null) return;
        Player p = e.getPlayer();

        // At least one tick later, so the food's own effects (or milk clearing effects) happen first
        plugin.getServer().getScheduler().runTaskLater(plugin, () -> {
            if (!p.isOnline() || p.isDead()) return;
            if (!poison.effects().isEmpty()) p.addPotionEffects(poison.effects());
            if (poison.damage() > 0) p.damage(poison.damage(), DamageSource.builder(DamageType.MAGIC).build());
        }, Math.max(1, poison.delayTicks()));

        if (poison.lethal()) {
            long dueAt = System.currentTimeMillis() + poison.killAfterTicks() * 50L;
            Long existing = p.getPersistentDataContainer().get(deathAtKey, PersistentDataType.LONG);
            if (existing == null || dueAt < existing) {
                p.getPersistentDataContainer().set(deathAtKey, PersistentDataType.LONG, dueAt);
            }
            scheduleDeath(p, Math.max(1, poison.killAfterTicks()));
        }
    }

    private void scheduleDeath(Player p, long ticks) {
        plugin.getServer().getScheduler().runTaskLater(plugin, () -> {
            // After logging out this Player object stays offline for good; onJoin schedules again for the new one
            Player now = p;
            if (!now.isOnline()) return;
            Long due = now.getPersistentDataContainer().get(deathAtKey, PersistentDataType.LONG);
            if (due == null) return;                              // already died since
            long left = due - System.currentTimeMillis();
            if (left > 50) {                                      // a later poison was replaced by a sooner one, or the reverse
                scheduleDeath(now, left / 50);
                return;
            }
            now.getPersistentDataContainer().remove(deathAtKey);
            if (now.isDead() || now.getGameMode() == GameMode.CREATIVE || now.getGameMode() == GameMode.SPECTATOR) return;
            // Magic damage ignores armour. A totem of undying can still save them, like any other death.
            now.damage(100_000, DamageSource.builder(DamageType.MAGIC).build());
        }, ticks);
    }

    @EventHandler
    public void onJoin(PlayerJoinEvent e) {
        Player p = e.getPlayer();
        Long due = p.getPersistentDataContainer().get(deathAtKey, PersistentDataType.LONG);
        if (due == null) return;
        long left = due - System.currentTimeMillis();
        scheduleDeath(p, Math.max(20, left / 50));                // at least a second after joining
    }

    @EventHandler
    public void onQuit(PlayerQuitEvent e) {
        lastUse.remove(e.getPlayer().getUniqueId());
    }

    @EventHandler
    public void onDeath(PlayerDeathEvent e) {
        e.getPlayer().getPersistentDataContainer().remove(deathAtKey);   // dying any way ends the poison
    }
}
