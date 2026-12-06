package me.lothcat.farmingplus.Plugin.Managers.ManagerHelpers;

import me.lothcat.farmingplus.Plugin.Items;
import org.bukkit.Material;
import org.bukkit.inventory.ItemStack;

import java.util.ArrayList;
import java.util.Iterator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;

/**
 * Helpers for matching items against recipe ingredient tokens.
 * A token is a custom item id (lowercase), a vanilla material (UPPERCASE), or "#tag".
 * An item's "key" is its custom id, or its material name in UPPERCASE.
 */
public final class Ingredients {
    private Ingredients() {}

    public static String keyOf(ItemStack item) {
        String id = Items.idOf(item);
        return id != null ? id : item.getType().name();
    }

    public static ItemStack stackOf(String key) {
        if (Items.exists(key)) return Items.get(key, 1);
        Material m = Material.matchMaterial(key);
        return m == null ? null : new ItemStack(m);
    }

    public static boolean tokenMatches(String token, String key) {
        if (token.startsWith("#")) return Items.idsWithTag(token.substring(1)).contains(key);
        return token.equals(key);
    }

    /**
     * Gives each content item its own ingredient slot. Returns the slots left unfilled,
     * or null if some content item doesn't fit the recipe.
     */
    public static List<String> assign(List<String> recipe, List<String> contents) {
        List<String> remaining = new ArrayList<>(recipe);
        List<String> unmatched = new ArrayList<>();
        for (String c : contents) {
            if (!remaining.remove(c)) unmatched.add(c);                  // exact ingredients first
        }
        for (String c : unmatched) {
            boolean placed = false;
            for (Iterator<String> it = remaining.iterator(); it.hasNext(); ) {
                String token = it.next();
                if (token.startsWith("#") && tokenMatches(token, c)) {   // then tag slots
                    it.remove();
                    placed = true;
                    break;
                }
            }
            if (!placed) return null;
        }
        return remaining;
    }

    /** The first token that isn't a known item, material or tag, or null if all are fine. */
    public static String firstInvalid(List<String> tokens) {
        for (String token : tokens) {
            if (token.startsWith("#")) {
                if (Items.idsWithTag(token.substring(1)).isEmpty()) return token;
            } else if (!Items.exists(token)) {
                Material m = Material.matchMaterial(token);
                if (m == null || !m.isItem()) return token;
            }
        }
        return null;
    }

    /** "GOLDEN_CARROT" or "golden_carrot" -> "golden carrot" */
    public static String pretty(String key) {
        return key.startsWith("#") ? key.substring(1) : key.toLowerCase(Locale.ROOT).replace('_', ' ');
    }

    /** "2x moonberry, sugar" */
    public static String summary(List<String> contents) {
        Map<String, Integer> counts = new LinkedHashMap<>();
        for (String c : contents) counts.merge(c, 1, Integer::sum);
        StringBuilder sb = new StringBuilder();
        for (Map.Entry<String, Integer> e : counts.entrySet()) {
            if (sb.length() > 0) sb.append(", ");
            if (e.getValue() > 1) sb.append(e.getValue()).append("x ");
            sb.append(pretty(e.getKey()));
        }
        return sb.toString();
    }
}
