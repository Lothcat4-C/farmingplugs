package me.lothcat.farmingplus.Plugin.Managers;

import io.papermc.paper.datacomponent.DataComponentTypes;
import me.lothcat.farmingplus.Plugin.Configs;
import me.lothcat.farmingplus.Plugin.Items;
import org.bukkit.NamespacedKey;
import org.bukkit.Registry;
import org.bukkit.configuration.ConfigurationSection;
import org.bukkit.inventory.ItemStack;
import org.bukkit.persistence.PersistentDataType;
import org.bukkit.plugin.java.JavaPlugin;
import org.bukkit.potion.PotionEffect;
import org.bukkit.potion.PotionEffectType;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;

/**
 * Poisons from poisons.yml. A poison is an item from items.yml; used on food it marks the food in the
 * item's hidden data, so the food looks exactly the same. Whoever eats it gets the poison's effects.
 */
public final class PoisonManager {

    /**
     * @param delayTicks     ticks after eating before effects and damage hit
     * @param killAfterTicks ticks after eating until death, or -1 if it isn't lethal
     * @param covers         food items one poison item poisons (0 = the whole held stack)
     */
    public record Poison(String id, List<PotionEffect> effects, double damage,
                         int delayTicks, int killAfterTicks, int covers) {
        public boolean lethal() { return killAfterTicks >= 0; }
    }

    private final JavaPlugin plugin;
    private final NamespacedKey poisonKey;
    private final Map<String, Poison> poisons = new HashMap<>();

    public PoisonManager(JavaPlugin plugin) {
        this.plugin = plugin;
        this.poisonKey = new NamespacedKey(plugin, "poisoned_with");
    }

    public void load() {
        poisons.clear();
        ConfigurationSection root = Configs.load(plugin, "poisons.yml").getConfigurationSection("poisons");
        if (root == null) {
            plugin.getLogger().warning("poisons.yml has no 'poisons' section.");
            return;
        }
        for (String id : root.getKeys(false)) {
            ConfigurationSection s = root.getConfigurationSection(id);
            if (s == null) continue;
            if (!Items.exists(id)) {
                plugin.getLogger().warning("poisons.yml: '" + id + "' is not an item in items.yml, skipping.");
                continue;
            }
            if (isFood(Items.get(id, 1))) {
                // It would be eaten (or drunk) instead of used, and could poison other poisons
                plugin.getLogger().warning("poisons.yml: '" + id + "' is edible in items.yml; a poison item must not be food, skipping.");
                continue;
            }

            List<PotionEffect> effects = new ArrayList<>();
            for (Map<?, ?> raw : s.getMapList("effects")) {
                PotionEffectType type = effectType(raw.get("type"));
                if (type == null) {
                    plugin.getLogger().warning("poisons.yml: '" + id + "' has an unknown effect type: " + raw.get("type"));
                    continue;
                }
                int ticks = (int) Math.round(num(raw, "seconds", 5) * 20);
                int amplifier = (int) num(raw, "amplifier", 0);
                effects.add(new PotionEffect(type, Math.max(1, ticks), Math.max(0, amplifier)));
            }

            double damage = Math.max(0, s.getDouble("damage", 0));
            int delay = (int) Math.round(Math.max(0, s.getDouble("delay", 0)) * 20);
            int killAfter = s.contains("kill-after") ? (int) Math.round(Math.max(0, s.getDouble("kill-after")) * 20) : -1;
            int covers = Math.max(0, s.getInt("covers", 1));

            if (effects.isEmpty() && damage <= 0 && killAfter < 0) {
                plugin.getLogger().warning("poisons.yml: '" + id + "' does nothing (no effects, damage or kill-after).");
            }
            poisons.put(id, new Poison(id, List.copyOf(effects), damage, delay, killAfter, covers));
        }
        plugin.getLogger().info("Loaded " + poisons.size() + " poisons.");
    }

    private static PotionEffectType effectType(Object value) {
        if (value == null) return null;
        NamespacedKey key = NamespacedKey.fromString(value.toString().toLowerCase(Locale.ROOT));
        return key == null ? null : Registry.EFFECT.get(key);
    }

    private static double num(Map<?, ?> map, String key, double fallback) {
        return map.get(key) instanceof Number n ? n.doubleValue() : fallback;
    }

    // ------------------------------------------------------------------
    // Lookups
    // ------------------------------------------------------------------

    /** The poison this item is (a vial etc.), or null. */
    public Poison poisonItem(ItemStack item) {
        String id = Items.idOf(item);
        return id == null ? null : poisons.get(id);
    }

    /** Anything that can be eaten or drunk: vanilla foods, custom foods and drinks. */
    public static boolean isFood(ItemStack item) {
        return item != null && !item.isEmpty()
                && (item.hasData(DataComponentTypes.FOOD) || item.hasData(DataComponentTypes.CONSUMABLE));
    }

    /** The poison hidden in this food, or null if it's clean (or the poison was removed from the config). */
    public Poison poisonIn(ItemStack food) {
        if (food == null || food.isEmpty()) return null;
        String id = food.getPersistentDataContainer().get(poisonKey, PersistentDataType.STRING);
        return id == null ? null : poisons.get(id);
    }

    /** Marks the food (the whole stack it is) with the poison. Only hidden data changes. */
    public void mark(ItemStack food, Poison poison) {
        food.editPersistentDataContainer(pdc -> pdc.set(poisonKey, PersistentDataType.STRING, poison.id()));
    }
}
