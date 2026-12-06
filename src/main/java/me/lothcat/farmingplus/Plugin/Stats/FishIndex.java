package me.lothcat.farmingplus.Plugin.Stats;

import org.bukkit.NamespacedKey;
import org.bukkit.entity.Player;
import org.bukkit.persistence.PersistentDataContainer;
import org.bukkit.persistence.PersistentDataType;
import org.bukkit.plugin.java.JavaPlugin;

/**
 * Each player's fish index, kept in their own player data (saved with the player like CropStats):
 * how many of each fish they've caught and the longest one.
 */
public final class FishIndex {

    public enum Result { NEW_SPECIES, NEW_RECORD, CAUGHT }

    private final JavaPlugin plugin;

    public FishIndex(JavaPlugin plugin) {
        this.plugin = plugin;
    }

    // Fish ids are checked by FishManager to be valid key characters
    private NamespacedKey caughtKey(String fishId) { return new NamespacedKey(plugin, "fish_caught_" + fishId); }
    private NamespacedKey bestKey(String fishId) { return new NamespacedKey(plugin, "fish_best_" + fishId); }

    public int caught(Player p, String fishId) {
        return p.getPersistentDataContainer().getOrDefault(caughtKey(fishId), PersistentDataType.INTEGER, 0);
    }

    /** The longest one caught in cm, or 0 if never caught. */
    public double best(Player p, String fishId) {
        return p.getPersistentDataContainer().getOrDefault(bestKey(fishId), PersistentDataType.DOUBLE, 0.0);
    }

    /** Counts a catch and keeps its length if it's the longest yet. */
    public Result record(Player p, String fishId, double length) {
        PersistentDataContainer pdc = p.getPersistentDataContainer();
        int before = caught(p, fishId);
        pdc.set(caughtKey(fishId), PersistentDataType.INTEGER, before + 1);

        double best = best(p, fishId);
        boolean record = length > best;
        if (record) pdc.set(bestKey(fishId), PersistentDataType.DOUBLE, length);

        if (before == 0) return Result.NEW_SPECIES;
        return record ? Result.NEW_RECORD : Result.CAUGHT;
    }
}
