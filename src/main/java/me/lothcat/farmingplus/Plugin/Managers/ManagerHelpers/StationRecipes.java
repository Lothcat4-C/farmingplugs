package me.lothcat.farmingplus.Plugin.Managers.ManagerHelpers;

import me.lothcat.farmingplus.Plugin.Configs;
import me.lothcat.farmingplus.Plugin.Items;
import org.bukkit.Bukkit;
import org.bukkit.Keyed;
import org.bukkit.Material;
import org.bukkit.NamespacedKey;
import org.bukkit.configuration.ConfigurationSection;
import org.bukkit.entity.Player;
import org.bukkit.event.EventHandler;
import org.bukkit.event.Listener;
import org.bukkit.event.inventory.PrepareItemCraftEvent;
import org.bukkit.event.player.PlayerJoinEvent;
import org.bukkit.inventory.BlastingRecipe;
import org.bukkit.inventory.CampfireRecipe;
import org.bukkit.inventory.FurnaceRecipe;
import org.bukkit.inventory.ItemStack;
import org.bukkit.inventory.Recipe;
import org.bukkit.inventory.RecipeChoice;
import org.bukkit.inventory.ShapelessRecipe;
import org.bukkit.inventory.SmokingRecipe;
import org.bukkit.inventory.StonecuttingRecipe;
import org.bukkit.plugin.java.JavaPlugin;

import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;

/**
 * Recipes that use vanilla blocks.
 *   cutting  -> stonecutter
 *   campfire / smoker / furnace / blasting -> the matching vanilla block
 *   combine  -> crafting table (shapeless)
 * Recipes with "type: jar", "pot", "board" or "drying" are read by JarManager, PotManager, BoardManager and RackManager instead.
 * Ingredients can be custom item ids, vanilla materials (UPPERCASE), or "#tag" groups from items.yml.
 */
public final class StationRecipes implements Listener {
    private final JavaPlugin plugin;
    private final Set<NamespacedKey> registered = new HashSet<>();

    public StationRecipes(JavaPlugin plugin) {
        this.plugin = plugin;
    }

    // ------------------------------------------------------------------
    // Loading
    // ------------------------------------------------------------------

    /** (Re)registers every recipe from recipes.yml. Call after ModItems.load(). */
    public void load() {
        for (NamespacedKey key : registered) Bukkit.removeRecipe(key);
        registered.clear();

        ConfigurationSection root = Configs.load(plugin, "recipes.yml").getConfigurationSection("recipes");
        if (root == null) {
            plugin.getLogger().warning("recipes.yml has no 'recipes' section.");
            return;
        }

        for (String id : root.getKeys(false)) {
            ConfigurationSection s = root.getConfigurationSection(id);
            if (s == null) continue;

            String type = s.getString("type", "");
            if ("jar".equalsIgnoreCase(type) || "pot".equalsIgnoreCase(type) || "board".equalsIgnoreCase(type)
                    || "drying".equalsIgnoreCase(type)) continue;   // handled by their managers

            try {
                NamespacedKey key = new NamespacedKey(plugin, id.toLowerCase(Locale.ROOT));
                Recipe recipe = build(key, s);
                if (Bukkit.addRecipe(recipe)) registered.add(key);
                else plugin.getLogger().warning("recipes.yml: '" + id + "' could not be registered (duplicate id?).");
            } catch (IllegalArgumentException ex) {
                plugin.getLogger().warning("recipes.yml: '" + id + "' skipped: " + ex.getMessage());
            }
        }

        for (Player p : Bukkit.getOnlinePlayers()) p.discoverRecipes(registered);   // recipe book
        plugin.getLogger().info("Loaded " + registered.size() + " station recipes.");
    }

    private Recipe build(NamespacedKey key, ConfigurationSection s) {
        String type = s.getString("type", "").toLowerCase(Locale.ROOT);
        ItemStack result = itemOf(s.getString("result"), Math.max(1, Math.min(64, s.getInt("amount", 1))));
        int ticks = Math.max(1, (int) (s.getDouble("seconds", 10) * 20));
        float xp = (float) s.getDouble("xp", 0.1);

        return switch (type) {
            case "cutting"  -> new StonecuttingRecipe(key, result, choice(s.getString("input")));
            case "campfire" -> new CampfireRecipe(key, result, choice(s.getString("input")), xp, ticks);
            case "smoker"   -> new SmokingRecipe(key, result, choice(s.getString("input")), xp, ticks);
            case "furnace"  -> new FurnaceRecipe(key, result, choice(s.getString("input")), xp, ticks);
            case "blasting" -> new BlastingRecipe(key, result, choice(s.getString("input")), xp, ticks);
            case "combine"  -> shapeless(key, result, s.getStringList("ingredients"));
            default -> throw new IllegalArgumentException("unknown type '" + type + "'");
        };
    }

    private Recipe shapeless(NamespacedKey key, ItemStack result, List<String> ingredients) {
        if (ingredients.isEmpty() || ingredients.size() > 9) {
            throw new IllegalArgumentException("combine needs 1 to 9 ingredients");
        }
        ShapelessRecipe recipe = new ShapelessRecipe(key, result);
        for (String token : ingredients) recipe.addIngredient(choice(token));
        return recipe;
    }

    // ------------------------------------------------------------------
    // Item lookups
    // ------------------------------------------------------------------

    private ItemStack itemOf(String token, int amount) {
        if (token == null || token.isBlank()) throw new IllegalArgumentException("missing result");
        if (Items.exists(token)) return Items.get(token, amount);
        Material m = Material.matchMaterial(token);
        if (m != null && m.isItem()) return new ItemStack(m, amount);
        throw new IllegalArgumentException("unknown result item '" + token + "'");
    }

    private RecipeChoice choice(String token) {
        if (token == null || token.isBlank()) throw new IllegalArgumentException("missing ingredient");

        if (token.startsWith("#")) {                                   // tag group from items.yml
            List<ItemStack> items = new ArrayList<>();
            for (String id : Items.idsWithTag(token.substring(1))) items.add(Items.get(id, 1));
            if (items.isEmpty()) throw new IllegalArgumentException("no items have the tag '" + token + "'");
            return new RecipeChoice.ExactChoice(items);
        }
        if (Items.exists(token)) return new RecipeChoice.ExactChoice(Items.get(token, 1));

        Material m = Material.matchMaterial(token);
        if (m != null && m.isItem()) return new RecipeChoice.MaterialChoice(m);
        throw new IllegalArgumentException("unknown ingredient '" + token + "'");
    }

    // ------------------------------------------------------------------
    // Events
    // ------------------------------------------------------------------

    @EventHandler
    public void onJoin(PlayerJoinEvent e) {
        e.getPlayer().discoverRecipes(registered);
    }

    /** Custom items are vanilla items underneath, so stop them being used in vanilla crafting recipes. */
    @EventHandler
    public void onPrepareCraft(PrepareItemCraftEvent e) {
        Recipe recipe = e.getRecipe();
        if (recipe instanceof Keyed keyed && registered.contains(keyed.getKey())) return;   // one of ours

        for (ItemStack item : e.getInventory().getMatrix()) {
            if (item != null && Items.idOf(item) != null) {
                e.getInventory().setResult(null);
                return;
            }
        }
    }
}