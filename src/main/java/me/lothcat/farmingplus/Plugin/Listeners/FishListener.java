package me.lothcat.farmingplus.Plugin.Listeners;

import me.lothcat.farmingplus.Plugin.Items;
import me.lothcat.farmingplus.Plugin.Managers.CharmManager;
import me.lothcat.farmingplus.Plugin.Managers.FishManager;
import me.lothcat.farmingplus.Plugin.Stats.FishIndex;
import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.format.NamedTextColor;
import org.bukkit.Material;
import org.bukkit.Sound;
import org.bukkit.entity.FishHook;
import org.bukkit.entity.Item;
import org.bukkit.entity.Player;
import org.bukkit.event.EventHandler;
import org.bukkit.event.EventPriority;
import org.bukkit.event.Listener;
import org.bukkit.event.player.PlayerFishEvent;
import org.bukkit.inventory.ItemStack;

import java.util.Set;

/**
 * Fishing: custom fish replace vanilla fish in biomes that have some, and charms speed up bites and add
 * bonus catches. Treasure and junk are left to vanilla.
 */
public final class FishListener implements Listener {

    /** Everything in vanilla's "fish" loot table. Treasure and junk never contain these. */
    private static final Set<Material> VANILLA_FISH =
            Set.of(Material.COD, Material.SALMON, Material.TROPICAL_FISH, Material.PUFFERFISH);

    private final FishManager fish;
    private final FishIndex index;
    private final CharmManager charms;

    public FishListener(FishManager fish, FishIndex index, CharmManager charms) {
        this.fish = fish;
        this.index = index;
        this.charms = charms;
    }

    @EventHandler(priority = EventPriority.HIGH, ignoreCancelled = true)
    public void onFish(PlayerFishEvent e) {
        switch (e.getState()) {
            case FISHING -> speedUp(e.getPlayer(), e.getHook());
            case CAUGHT_FISH -> onCatch(e);
            default -> { }
        }
    }

    /**
     * The cast event fires after the bobber is made but before its first wait is rolled from its
     * min/max wait times (Lure is taken off after that), so shrinking them here shortens every bite.
     */
    private void speedUp(Player p, FishHook hook) {
        double speed = charms.total(p, CharmManager.Stat.FISHING_SPEED);
        if (speed <= 0) return;
        int min = Math.max(1, (int) Math.round(hook.getMinWaitTime() * (1 - speed)));
        int max = Math.max(min, (int) Math.round(hook.getMaxWaitTime() * (1 - speed)));
        hook.setWaitTime(min, max);
    }

    private void onCatch(PlayerFishEvent e) {
        if (!(e.getCaught() instanceof Item caughtItem)) return;
        ItemStack vanilla = caughtItem.getItemStack();
        if (!VANILLA_FISH.contains(vanilla.getType()) || Items.idOf(vanilla) != null) return;   // treasure, junk or not vanilla

        Player p = e.getPlayer();
        String biome = e.getHook().getLocation().getBlock().getBiome().getKey().toString();
        boolean custom = fish.hasFishFor(biome);

        if (custom) {
            FishManager.Catch c = fish.roll(biome);
            caughtItem.setItemStack(Items.get(c.type().id(), 1));
            announce(p, c, false);
        }

        // Fishing fortune: bonus catches straight into the inventory, each rolled on its own
        int extra = CharmManager.extras(charms.total(p, CharmManager.Stat.FISHING_FORTUNE));
        for (int i = 0; i < extra; i++) {
            if (custom) {
                FishManager.Catch c = fish.roll(biome);
                RemainderListener.give(p, Items.get(c.type().id(), 1), 1);
                announce(p, c, true);
            } else {
                RemainderListener.give(p, vanilla.asOne(), 1);
                p.sendMessage(Component.text("Bonus catch! ", NamedTextColor.AQUA)
                        .append(vanilla.effectiveName().color(NamedTextColor.WHITE)));
            }
        }
    }

    private void announce(Player p, FishManager.Catch c, boolean bonus) {
        Component name = Items.get(c.type().id(), 1).effectiveName();
        String length = String.format("%.1f cm", c.length());
        p.sendMessage(Component.text(bonus ? "Bonus catch! " : "You caught ", NamedTextColor.AQUA)
                .append(name)
                .append(Component.text(" (" + length + ")", NamedTextColor.GRAY)));

        switch (index.record(p, c.type().id(), c.length())) {
            case NEW_SPECIES -> {
                p.sendMessage(Component.text("New fish! It has been added to your fish index (/fish index).", NamedTextColor.GOLD));
                p.playSound(p.getLocation(), Sound.ENTITY_PLAYER_LEVELUP, 0.6f, 1.4f);
            }
            case NEW_RECORD -> {
                p.sendMessage(Component.text("New record! Your longest yet at " + length + ".", NamedTextColor.YELLOW));
                p.playSound(p.getLocation(), Sound.ENTITY_EXPERIENCE_ORB_PICKUP, 0.8f, 1.2f);
            }
            case CAUGHT -> { }
        }
    }
}
