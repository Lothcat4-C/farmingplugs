package me.lothcat.farmingplus.Plugin.Managers;

import io.papermc.paper.registry.RegistryAccess;
import io.papermc.paper.registry.RegistryKey;
import me.lothcat.farmingplus.Plugin.Configs;
import me.lothcat.farmingplus.Plugin.Items;
import org.bukkit.NamespacedKey;
import org.bukkit.Registry;
import org.bukkit.block.Biome;
import org.bukkit.configuration.ConfigurationSection;
import org.bukkit.plugin.java.JavaPlugin;

import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ThreadLocalRandom;
import java.util.regex.Pattern;

/**
 * Custom fish from fish.yml. Each fish is an item from items.yml, lives in some biomes, has a weight
 * (how common it is next to the other fish there) and a length range. When a vanilla fish is caught,
 * FishListener asks this class for a fish from the biome the bobber is in.
 */
public final class FishManager {

    public record FishType(String id, Set<String> biomes, double weight, double minLength, double maxLength) {
        public boolean livesIn(String biome) {
            return biomes.isEmpty() || biomes.contains(biome);
        }
    }

    /** One caught fish: its type and its length in cm (one decimal place). */
    public record Catch(FishType type, double length) {}

    /** Fish ids end up in player data keys, which only allow these characters. */
    private static final Pattern VALID_ID = Pattern.compile("[a-z0-9._-]+");

    private final JavaPlugin plugin;
    private final List<FishType> types = new ArrayList<>();          // in fish.yml order (the index uses it)
    private final Map<String, FishType> byId = new HashMap<>();

    public FishManager(JavaPlugin plugin) {
        this.plugin = plugin;
    }

    public void load() {
        types.clear();
        byId.clear();
        ConfigurationSection root = Configs.load(plugin, "fish.yml").getConfigurationSection("fish");
        if (root == null) {
            plugin.getLogger().warning("fish.yml has no 'fish' section.");
            return;
        }
        Registry<Biome> biomeRegistry = RegistryAccess.registryAccess().getRegistry(RegistryKey.BIOME);

        for (String id : root.getKeys(false)) {
            ConfigurationSection s = root.getConfigurationSection(id);
            if (s == null) continue;
            if (!VALID_ID.matcher(id).matches()) {
                plugin.getLogger().warning("fish.yml: '" + id + "' must use only lowercase letters, digits, '_', '-' or '.', skipping.");
                continue;
            }
            if (!Items.exists(id)) {
                plugin.getLogger().warning("fish.yml: '" + id + "' is not an item in items.yml, skipping.");
                continue;
            }

            Set<String> biomes = new LinkedHashSet<>();
            for (String b : s.getStringList("biomes")) {
                String full = (b.contains(":") ? b : "minecraft:" + b).toLowerCase(Locale.ROOT);
                NamespacedKey key = NamespacedKey.fromString(full);
                if (key == null || biomeRegistry.get(key) == null) {
                    // A typo here would make the fish impossible to catch without any other sign
                    plugin.getLogger().warning("fish.yml: '" + id + "' has unknown biome '" + b + "'.");
                    continue;
                }
                biomes.add(full);
            }
            if (!s.getStringList("biomes").isEmpty() && biomes.isEmpty()) {
                plugin.getLogger().warning("fish.yml: '" + id + "' has no valid biomes, skipping.");
                continue;
            }

            double weight = s.getDouble("weight", 10);
            if (weight <= 0) {
                plugin.getLogger().warning("fish.yml: '" + id + "' needs a weight above 0, skipping.");
                continue;
            }
            double min = Math.max(0.1, s.getDouble("length.min", 10));
            double max = Math.max(min, s.getDouble("length.max", min));

            FishType type = new FishType(id, Collections.unmodifiableSet(biomes), weight, min, max);
            types.add(type);
            byId.put(id, type);
        }
        plugin.getLogger().info("Loaded " + types.size() + " fish.");
    }

    public List<FishType> types() {
        return Collections.unmodifiableList(types);
    }

    public FishType get(String id) {
        return byId.get(id);
    }

    public boolean hasFishFor(String biome) {
        for (FishType t : types) if (t.livesIn(biome)) return true;
        return false;
    }

    /** Picks a fish that lives in this biome, weighted, and rolls its length. Null if none live here. */
    public Catch roll(String biome) {
        double total = 0;
        for (FishType t : types) if (t.livesIn(biome)) total += t.weight();
        if (total <= 0) return null;

        ThreadLocalRandom rng = ThreadLocalRandom.current();
        double pick = rng.nextDouble(total);
        FishType chosen = null;
        for (FishType t : types) {
            if (!t.livesIn(biome)) continue;
            chosen = t;                          // the last match is kept if rounding runs past the end
            pick -= t.weight();
            if (pick < 0) break;
        }
        return new Catch(chosen, rollLength(chosen, rng));
    }

    /**
     * Small fish are common and big ones are rare: the random number is squared, so half of all
     * catches land in the bottom quarter of the range and only about 1 in 20 in the top tenth.
     */
    private static double rollLength(FishType t, ThreadLocalRandom rng) {
        double u = rng.nextDouble();
        double length = t.minLength() + (t.maxLength() - t.minLength()) * u * u;
        return Math.round(length * 10) / 10.0;
    }
}
