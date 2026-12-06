package me.lothcat.farmingplus.Plugin.Stats;

import org.bukkit.Bukkit;
import org.bukkit.NamespacedKey;
import org.bukkit.advancement.Advancement;
import org.bukkit.entity.Player;
import org.bukkit.persistence.PersistentDataType;
import org.bukkit.plugin.java.JavaPlugin;

import java.util.Locale;

public final class CropStats {
    /** Must match the data/<namespace> folder in your advancements datapack. */
    private static final String NAMESPACE = "mycrops";

    /** Harvest counts that earn an advancement (harvest/<crop>_<tier>). */
    private static final int[] TIERS = {1, 10, 100};

    private final JavaPlugin plugin;

    public CropStats(JavaPlugin plugin) {
        this.plugin = plugin;
    }

    // Crop ids must be lowercase letters, digits, '_' or '-' for the key to be valid.
    private NamespacedKey key(String cropId, String stat) {
        return new NamespacedKey(plugin, stat + "_" + cropId.toLowerCase(Locale.ROOT));
    }

    public int get(Player p, String cropId, String stat) {
        return p.getPersistentDataContainer().getOrDefault(key(cropId, stat), PersistentDataType.INTEGER, 0);
    }

    /** Adds to a stat and returns the new total. */
    public int add(Player p, String cropId, String stat, int amount) {
        int total = get(p, cropId, stat) + amount;
        p.getPersistentDataContainer().set(key(cropId, stat), PersistentDataType.INTEGER, total);
        return total;
    }

    /** Counts a harvest and awards any advancement tiers reached. */
    public void recordHarvest(Player p, String cropId) {
        int total = add(p, cropId, "harvested", 1);
        for (int tier : TIERS) {
            if (total >= tier) award(p, "harvest/" + cropId.toLowerCase(Locale.ROOT) + "_" + tier);
        }
    }

    /** Safe to call repeatedly; silently does nothing if the advancement doesn't exist. */
    private void award(Player p, String path) {
        Advancement adv = Bukkit.getAdvancement(new NamespacedKey(NAMESPACE, path));
        if (adv != null) p.getAdvancementProgress(adv).awardCriteria("done");
    }
}
