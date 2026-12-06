package me.lothcat.farmingplus.Plugin.Managers;

import me.lothcat.farmingplus.Plugin.Configs;
import me.lothcat.farmingplus.Plugin.Items;
import org.bukkit.configuration.ConfigurationSection;
import org.bukkit.entity.Player;
import org.bukkit.inventory.ItemStack;
import org.bukkit.plugin.java.JavaPlugin;

import java.util.EnumMap;
import java.util.HashMap;
import java.util.HashSet;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ThreadLocalRandom;

/**
 * Charms: custom items (from items.yml) that boost a stat while they're anywhere in the player's
 * inventory. Their stats are set in charms.yml. Each different charm counts once, however many
 * copies the player carries, and every stat has a cap.
 */
public final class CharmManager {

    public enum Stat {
        FISHING_SPEED("fishing-speed", 0.5),       // 0.15 = bites come 15% sooner
        FISHING_FORTUNE("fishing-fortune", 2.0),   // 0.25 = 25% chance of one extra fish; 1.5 = one extra + 50% chance of another
        CROP_FORTUNE("crop-fortune", 2.0);         // 0.25 = 25% more crop drops from ripe crops

        public final String key;
        final double defaultCap;

        Stat(String key, double defaultCap) {
            this.key = key;
            this.defaultCap = defaultCap;
        }
    }

    private final JavaPlugin plugin;
    private final Map<String, Map<Stat, Double>> charms = new HashMap<>();   // item id -> its stats
    private final Map<Stat, Double> caps = new EnumMap<>(Stat.class);

    public CharmManager(JavaPlugin plugin) {
        this.plugin = plugin;
    }

    public void load() {
        charms.clear();
        caps.clear();
        ConfigurationSection root = Configs.load(plugin, "charms.yml");

        ConfigurationSection capSection = root.getConfigurationSection("caps");
        for (Stat s : Stat.values()) {
            double cap = capSection == null ? s.defaultCap : capSection.getDouble(s.key, s.defaultCap);
            caps.put(s, Math.max(0, cap));
        }
        // Fishing speed above 100% would mean a negative wait time
        caps.put(Stat.FISHING_SPEED, Math.min(0.95, caps.get(Stat.FISHING_SPEED)));

        ConfigurationSection list = root.getConfigurationSection("charms");
        if (list != null) {
            for (String id : list.getKeys(false)) {
                ConfigurationSection c = list.getConfigurationSection(id);
                if (c == null) continue;
                if (!Items.exists(id)) {
                    plugin.getLogger().warning("charms.yml: '" + id + "' is not an item in items.yml, skipping.");
                    continue;
                }
                Map<Stat, Double> stats = new EnumMap<>(Stat.class);
                for (String key : c.getKeys(false)) {
                    Stat stat = statByKey(key);
                    if (stat == null) {
                        plugin.getLogger().warning("charms.yml: '" + id + "' has unknown stat '" + key + "'.");
                        continue;
                    }
                    stats.put(stat, c.getDouble(key));
                }
                if (!stats.isEmpty()) charms.put(id, stats);
            }
        }
        plugin.getLogger().info("Loaded " + charms.size() + " charms.");
    }

    private static Stat statByKey(String key) {
        String k = key.toLowerCase(Locale.ROOT);
        for (Stat s : Stat.values()) if (s.key.equals(k)) return s;
        return null;
    }

    public boolean isCharm(String itemId) { return itemId != null && charms.containsKey(itemId); }

    /**
     * The player's total for a stat from every different charm in their inventory (main inventory,
     * hotbar, armour and offhand), capped. Only worked out when something asks, such as a catch or a harvest.
     */
    public double total(Player p, Stat stat) {
        if (charms.isEmpty()) return 0;
        Set<String> counted = new HashSet<>();
        double sum = 0;
        for (ItemStack item : p.getInventory().getContents()) {
            String id = Items.idOf(item);
            if (id == null || !counted.add(id)) continue;
            Map<Stat, Double> stats = charms.get(id);
            if (stats != null) sum += stats.getOrDefault(stat, 0.0);
        }
        return Math.max(0, Math.min(caps.get(stat), sum));
    }

    /** Turns a fortune value into a whole number of extras: 1.3 means 1 extra, plus a 30% chance of a second. */
    public static int extras(double fortune) {
        if (fortune <= 0) return 0;
        int whole = (int) fortune;
        return whole + (ThreadLocalRandom.current().nextDouble() < fortune - whole ? 1 : 0);
    }

    /** Scales an amount by (1 + bonus), rounding the fraction up or down at random so the average is exact. */
    public static int boosted(int amount, double bonus) {
        if (bonus <= 0 || amount <= 0) return amount;
        double scaled = amount * (1 + bonus);
        int whole = (int) scaled;
        return whole + (ThreadLocalRandom.current().nextDouble() < scaled - whole ? 1 : 0);
    }
}
