package me.lothcat.farmingplus.Plugin;

import io.papermc.paper.datacomponent.DataComponentTypes;
import io.papermc.paper.datacomponent.item.Consumable;
import io.papermc.paper.datacomponent.item.FoodProperties;
import io.papermc.paper.datacomponent.item.UseRemainder;
import io.papermc.paper.datacomponent.item.consumable.ConsumeEffect;
import io.papermc.paper.datacomponent.item.consumable.ItemUseAnimation;
import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.format.TextDecoration;
import net.kyori.adventure.text.minimessage.MiniMessage;
import org.bukkit.Material;
import org.bukkit.NamespacedKey;
import org.bukkit.Registry;
import org.bukkit.configuration.ConfigurationSection;
import org.bukkit.configuration.MemoryConfiguration;
import org.bukkit.inventory.ItemStack;
import org.bukkit.persistence.PersistentDataType;
import org.bukkit.plugin.java.JavaPlugin;
import org.bukkit.potion.PotionEffect;
import org.bukkit.potion.PotionEffectType;

import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;

public final class Items {
    private static final MiniMessage MM = MiniMessage.miniMessage();

    /** Namespace used when an item's 'model:' in items.yml has no namespace. Must match your resource pack. */
    private static final String PACK_NAMESPACE = "mycrops";

    private static final Map<String, ItemStack> ITEMS = new LinkedHashMap<>();
    private static final Map<String, List<String>> TAGS = new HashMap<>();        // tag -> item ids
    private static final Map<String, String> REMAINDERS = new HashMap<>();        // item id -> what it leaves behind
    private static NamespacedKey idKey;

    private Items() {}

    public static void init(JavaPlugin plugin) {
        idKey = new NamespacedKey(plugin, "item_id");
    }

    /** (Re)loads every item from items.yml. */
    public static void load(JavaPlugin plugin) {
        ITEMS.clear();
        TAGS.clear();
        REMAINDERS.clear();

        ConfigurationSection root = Configs.load(plugin, "items.yml").getConfigurationSection("items");
        if (root == null) {
            plugin.getLogger().warning("items.yml has no 'items' section.");
            return;
        }

        for (String id : root.getKeys(false)) {
            ConfigurationSection s = root.getConfigurationSection(id);
            if (s == null) continue;

            Material material = Material.matchMaterial(s.getString("material", ""));
            if (material == null || !material.isItem()) {
                plugin.getLogger().warning("items.yml: '" + id + "' has an invalid material, skipping.");
                continue;
            }

            ItemStack item = new ItemStack(material);
            item.editMeta(meta -> {
                String name = s.getString("name");
                if (name != null) meta.displayName(text(name));

                List<String> lore = s.getStringList("lore");
                if (!lore.isEmpty()) meta.lore(lore.stream().map(Items::text).toList());

                String model = s.getString("model");
                if (model != null) {
                    NamespacedKey key = NamespacedKey.fromString(
                            model.contains(":") ? model : PACK_NAMESPACE + ":" + model);
                    if (key != null) meta.setItemModel(key);
                    else plugin.getLogger().warning("items.yml: '" + id + "' has an invalid model key.");
                }
                meta.getPersistentDataContainer().set(idKey, PersistentDataType.STRING, id);
            });

            applyFood(s, item);
            applyDurability(s, item);
            applyConsumable(plugin, id, s, item);

            for (String tag : s.getStringList("tags")) {
                TAGS.computeIfAbsent(tag.toLowerCase(Locale.ROOT), k -> new ArrayList<>()).add(id);
            }
            String remainder = s.getString("remainder");
            if (remainder != null) REMAINDERS.put(id, remainder);

            ITEMS.put(id, item);          // <- the last thing done for each item
        }

        // Second pass: remainders refer to other items, so apply them once every item exists.
        // A remainder can be a custom item id (lowercase) or a vanilla material (UPPERCASE, e.g. BOWL).
        for (Map.Entry<String, String> r : REMAINDERS.entrySet()) {
            ItemStack holder = ITEMS.get(r.getKey());
            ItemStack leftover = resolve(r.getValue());
            if (holder == null) continue;
            if (leftover == null) {
                plugin.getLogger().warning("items.yml: '" + r.getKey() + "' has unknown remainder '" + r.getValue() + "'.");
                continue;
            }
            holder.setData(DataComponentTypes.USE_REMAINDER, UseRemainder.useRemainder(leftover.clone()));
        }

        plugin.getLogger().info("Loaded " + ITEMS.size() + " items.");
    }

    /** A custom item id or a vanilla material name -> an ItemStack prototype, or null. */
    private static ItemStack resolve(String token) {
        if (token == null) return null;
        ItemStack custom = ITEMS.get(token);
        if (custom != null) return custom;
        Material m = Material.matchMaterial(token);
        return (m != null && m.isItem()) ? new ItemStack(m) : null;
    }

    // ------------------------------------------------------------------
    // Food / consumable components
    // ------------------------------------------------------------------

    private static void applyFood(ConfigurationSection s, ItemStack item) {
        ConfigurationSection f = s.getConfigurationSection("food");
        if (f == null) return;
        item.setData(DataComponentTypes.FOOD, FoodProperties.food()
                .nutrition(f.getInt("nutrition", 2))
                .saturation((float) f.getDouble("saturation", 0.5))
                .canAlwaysEat(f.getBoolean("always-edible", false))
                .build());
    }

    /** "durability: 250" makes the item a tool that wears out (e.g. a knife). Tools can't stack. */
    private static void applyDurability(ConfigurationSection s, ItemStack item) {
        int durability = s.getInt("durability", 0);
        if (durability <= 0) return;
        item.setData(DataComponentTypes.MAX_STACK_SIZE, 1);
        item.setData(DataComponentTypes.MAX_DAMAGE, durability);
        item.setData(DataComponentTypes.DAMAGE, 0);
    }

    private static void applyConsumable(JavaPlugin plugin, String id, ConfigurationSection s, ItemStack item) {
        ConfigurationSection c = s.getConfigurationSection("consumable");
        if (c == null) {
            if (s.getConfigurationSection("food") == null) return;   // not a food or drink at all
            c = new MemoryConfiguration();                           // food only: use eating defaults
        }

        var builder = Consumable.consumable()
                .consumeSeconds((float) c.getDouble("seconds", 1.6));

        String anim = c.getString("animation", "EAT").toUpperCase();
        try {
            builder.animation(ItemUseAnimation.valueOf(anim));
        } catch (IllegalArgumentException ex) {
            plugin.getLogger().warning("items.yml: '" + id + "' has unknown animation '" + anim + "', using EAT.");
            builder.animation(ItemUseAnimation.EAT);
        }

        for (Map<?, ?> raw : c.getMapList("effects")) {
            PotionEffectType type = effectType(raw.get("type"));
            if (type == null) {
                plugin.getLogger().warning("items.yml: '" + id + "' has an unknown effect type: " + raw.get("type"));
                continue;
            }
            int ticks = (int) (num(raw, "seconds", 5) * 20);
            int amplifier = (int) num(raw, "amplifier", 0);
            float chance = (float) Math.max(0, Math.min(1, num(raw, "chance", 1.0)));
            builder.addEffect(ConsumeEffect.applyStatusEffects(
                    List.of(new PotionEffect(type, ticks, amplifier)), chance));
        }

        item.setData(DataComponentTypes.CONSUMABLE, builder.build());
    }

    private static PotionEffectType effectType(Object value) {
        if (value == null) return null;
        NamespacedKey key = NamespacedKey.fromString(value.toString().toLowerCase());
        return key == null ? null : Registry.EFFECT.get(key);
    }

    private static double num(Map<?, ?> map, String key, double fallback) {
        return map.get(key) instanceof Number n ? n.doubleValue() : fallback;
    }

    // ------------------------------------------------------------------
    // Lookups
    // ------------------------------------------------------------------

    private static Component text(String s) {
        return MM.deserialize(s).decoration(TextDecoration.ITALIC, false);
    }

    /** A fresh copy of the item. Check exists(id) first. */
    public static ItemStack get(String id, int amount) {
        ItemStack copy = ITEMS.get(id).clone();
        copy.setAmount(amount);
        return copy;
    }

    public static boolean exists(String id) {
        return id != null && ITEMS.containsKey(id);
    }

    public static Set<String> ids() {
        return Collections.unmodifiableSet(ITEMS.keySet());
    }

    /** Ids of every item that has this tag in items.yml (empty if none). */
    public static List<String> idsWithTag(String tag) {
        return TAGS.getOrDefault(tag.toLowerCase(Locale.ROOT), List.of());
    }

    /** The configured remainder of an item (custom id or vanilla material name), or null. */
    public static String remainderOf(String id) {
        return REMAINDERS.get(id);
    }

    /** A copy of the item this one leaves behind when used up, or null. Works for custom and vanilla remainders. */
    public static ItemStack remainderStack(String id) {
        ItemStack leftover = resolve(REMAINDERS.get(id));
        return leftover == null ? null : leftover.clone();
    }

    /**
     * Returns the custom item id of a stack, or null if it isn't one of ours.
     * Reads the item's data directly instead of through getItemMeta(), which builds a full copy
     * of the item's meta on every call. This runs on every click, so that copy adds up.
     */
    public static String idOf(ItemStack item) {
        if (item == null || item.isEmpty()) return null;
        return item.getPersistentDataContainer().get(idKey, PersistentDataType.STRING);
    }
}
