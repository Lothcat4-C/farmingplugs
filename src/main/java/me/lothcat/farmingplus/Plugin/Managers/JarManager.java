package me.lothcat.farmingplus.Plugin.Managers;

import me.lothcat.farmingplus.Plugin.Configs;
import me.lothcat.farmingplus.Plugin.Items;
import org.bukkit.Chunk;
import org.bukkit.Location;
import org.bukkit.Material;
import org.bukkit.NamespacedKey;
import org.bukkit.Particle;
import org.bukkit.Sound;
import org.bukkit.World;
import org.bukkit.block.Block;
import org.bukkit.block.BlockFace;
import org.bukkit.configuration.ConfigurationSection;
import org.bukkit.entity.Interaction;
import org.bukkit.entity.ItemDisplay;
import org.bukkit.inventory.ItemStack;
import org.bukkit.persistence.PersistentDataContainer;
import org.bukkit.persistence.PersistentDataType;
import org.bukkit.plugin.java.JavaPlugin;
import org.bukkit.util.Transformation;
import org.joml.AxisAngle4f;
import org.joml.Vector3f;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.Iterator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;

/**
 * Jar stations. A jar is a placed item (display + hitbox, like crops) with four states:
 *   EMPTY       just placed
 *   FILLING     has ingredients, but they don't match a recipe yet
 *   PROCESSING  ingredients match a recipe; waiting for its time to pass
 *   DONE        holds a finished result (also used for decorative filled jars placed from items)
 *
 * Recipes are the entries with "type: jar" in recipes.yml.
 */
public final class JarManager {
    public static final String JAR_ID = "jar";                 // the empty jar item in items.yml
    public static final String WORKING_ID = "jar_working";     // optional look while mixing

    private static final float SCALE = 0.6f;                   // size of the jar model, in blocks
    private static final int MAX_INGREDIENTS = 6;

    public enum State { EMPTY, FILLING, PROCESSING, DONE }

    public enum AddResult { ADDED, STARTED, REFUSED }

    public record JarRecipe(String id, List<String> ingredients, String result, long millis) {}

    public static final class PlacedJar {
        public final Block block;
        final ItemDisplay display;
        final Interaction hitbox;
        final float yaw;
        public State state;
        final List<String> contents;
        String recipeId;
        long startedAt;
        String resultId;

        PlacedJar(Block block, ItemDisplay display, Interaction hitbox, float yaw, State state,
                  List<String> contents, String recipeId, long startedAt, String resultId) {
            this.block = block;
            this.display = display;
            this.hitbox = hitbox;
            this.yaw = yaw;
            this.state = state;
            this.contents = contents;
            this.recipeId = recipeId;
            this.startedAt = startedAt;
            this.resultId = resultId;
        }
    }

    private record ChunkRef(UUID world, long key) {
        static ChunkRef of(Block b) {
            return new ChunkRef(b.getWorld().getUID(), Chunk.getChunkKey(b.getX() >> 4, b.getZ() >> 4));
        }

        static ChunkRef of(Chunk c) {
            return new ChunkRef(c.getWorld().getUID(), c.getChunkKey());
        }
    }

    private final JavaPlugin plugin;
    private final NamespacedKey jarsKey;

    private final Map<String, JarRecipe> recipes = new LinkedHashMap<>();
    private final Set<String> resultIds = new HashSet<>();

    private final Map<Block, PlacedJar> jars = new HashMap<>();
    private final Map<UUID, PlacedJar> byHitbox = new HashMap<>();
    private final Map<ChunkRef, Set<PlacedJar>> byChunk = new HashMap<>();

    public JarManager(JavaPlugin plugin) {
        this.plugin = plugin;
        this.jarsKey = new NamespacedKey(plugin, "jars");
    }

    // ------------------------------------------------------------------
    // Recipes
    // ------------------------------------------------------------------

    /** Reads the "type: jar" entries from recipes.yml. Call after ModItems.load(). */
    public void load() {
        recipes.clear();
        resultIds.clear();

        if (!Items.exists(JAR_ID)) {
            plugin.getLogger().warning("items.yml has no '" + JAR_ID + "' item; jars won't work until you add one.");
        }

        ConfigurationSection root = Configs.load(plugin, "recipes.yml").getConfigurationSection("recipes");
        if (root == null) return;

        for (String id : root.getKeys(false)) {
            ConfigurationSection s = root.getConfigurationSection(id);
            if (s == null || !"jar".equalsIgnoreCase(s.getString("type"))) continue;

            List<String> ingredients = s.getStringList("ingredients");
            String result = s.getString("result");

            if (ingredients.isEmpty() || ingredients.size() > MAX_INGREDIENTS) {
                plugin.getLogger().warning("recipes.yml: jar recipe '" + id + "' needs 1 to " + MAX_INGREDIENTS + " ingredients.");
                continue;
            }
            String bad = firstInvalid(ingredients);
            if (bad != null) {
                plugin.getLogger().warning("recipes.yml: jar recipe '" + id + "' has an unknown ingredient '" + bad + "'.");
                continue;
            }
            if (!Items.exists(result)) {
                plugin.getLogger().warning("recipes.yml: jar recipe '" + id + "' has an unknown result '" + result + "'.");
                continue;
            }

            long millis = Math.max(1000L, (long) (s.getDouble("seconds", 60) * 1000));
            recipes.put(id, new JarRecipe(id, List.copyOf(ingredients), result, millis));
            resultIds.add(result);
        }
        plugin.getLogger().info("Loaded " + recipes.size() + " jar recipes.");
    }

    private String firstInvalid(List<String> tokens) {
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

    // ------------------------------------------------------------------
    // Item keys and ingredient matching
    // ------------------------------------------------------------------

    /** A custom item's id, or the vanilla material name in UPPERCASE. */
    public static String keyOf(ItemStack item) {
        String id = Items.idOf(item);
        return id != null ? id : item.getType().name();
    }

    private static ItemStack stackOf(String key) {
        if (Items.exists(key)) return Items.get(key, 1);
        Material m = Material.matchMaterial(key);
        return m == null ? null : new ItemStack(m);
    }

    private static boolean tokenMatches(String token, String key) {
        if (token.startsWith("#")) return Items.idsWithTag(token.substring(1)).contains(key);
        return token.equals(key);
    }

    /**
     * Gives each content item its own ingredient slot. Returns the slots left unfilled,
     * or null if some content item doesn't fit this recipe.
     */
    private static List<String> assign(List<String> recipe, List<String> contents) {
        List<String> remaining = new ArrayList<>(recipe);
        List<String> unmatched = new ArrayList<>();
        for (String c : contents) {
            if (!remaining.remove(c)) unmatched.add(c);            // exact ingredients first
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

    private JarRecipe findExact(List<String> contents) {
        for (JarRecipe r : recipes.values()) {
            List<String> left = assign(r.ingredients(), contents);
            if (left != null && left.isEmpty()) return r;
        }
        return null;
    }

    /** Would the jar's contents plus this item still be heading toward some recipe? */
    private boolean canAccept(List<String> contents, String key) {
        List<String> next = new ArrayList<>(contents);
        next.add(key);
        for (JarRecipe r : recipes.values()) {
            if (assign(r.ingredients(), next) != null) return true;
        }
        return false;
    }

    /** Is this item an ingredient of at least one jar recipe? */
    public boolean isIngredient(String key) {
        return canAccept(List.of(), key);
    }

    /** The empty jar, or any item that a jar recipe produces (those can be placed as decoration). */
    public boolean isJarItem(String id) {
        return id != null && (id.equals(JAR_ID) || resultIds.contains(id));
    }

    // ------------------------------------------------------------------
    // Lookups
    // ------------------------------------------------------------------

    public boolean isJar(Block b) { return jars.containsKey(b); }

    public PlacedJar byHitbox(UUID id) { return byHitbox.get(id); }

    public long secondsLeft(PlacedJar j) {
        JarRecipe r = recipes.get(j.recipeId);
        if (r == null) return 0;
        return Math.max(0, (j.startedAt + r.millis() - System.currentTimeMillis() + 999) / 1000);
    }

    // ------------------------------------------------------------------
    // Placing, adding, picking up
    // ------------------------------------------------------------------

    public PlacedJar placeEmpty(Block block, float yaw) {
        PlacedJar jar = spawn(block, State.EMPTY, new ArrayList<>(), null, 0L, null, yaw);
        save(block.getChunk());
        return jar;
    }

    /** Places a finished jar as a decoration. Picking it up gives the same item back. */
    public PlacedJar placeFilled(Block block, String resultId, float yaw) {
        PlacedJar jar = spawn(block, State.DONE, new ArrayList<>(), null, 0L, resultId, yaw);
        save(block.getChunk());
        return jar;
    }

    /** Adds one ingredient. The caller removes it from the player's hand when this returns ADDED or STARTED. */
    public AddResult tryAdd(PlacedJar j, String key) {
        if (!canAccept(j.contents, key)) return AddResult.REFUSED;

        j.contents.add(key);
        JarRecipe match = findExact(j.contents);
        if (match != null) {
            j.state = State.PROCESSING;
            j.recipeId = match.id();
            j.startedAt = System.currentTimeMillis();
        } else {
            j.state = State.FILLING;
        }
        refresh(j);
        save(j.block.getChunk());
        return match != null ? AddResult.STARTED : AddResult.ADDED;
    }

    /**
     * Removes the jar and returns what the player should get:
     *   DONE -> the finished item; otherwise the empty jar plus any ingredients put in.
     */
    public List<ItemStack> pickUp(PlacedJar j) {
        List<ItemStack> out = new ArrayList<>();
        if (j.state == State.DONE && Items.exists(j.resultId)) {
            out.add(Items.get(j.resultId, 1));
        } else {
            if (Items.exists(JAR_ID)) out.add(Items.get(JAR_ID, 1));
            for (String key : j.contents) {
                ItemStack s = stackOf(key);
                if (s != null) out.add(s);
            }
        }
        remove(j);
        return out;
    }

    // ------------------------------------------------------------------
    // Ticking (once per second)
    // ------------------------------------------------------------------

    public void tick() {
        long now = System.currentTimeMillis();
        List<PlacedJar> broken = null;

        for (PlacedJar j : jars.values()) {
            Block b = j.block;
            // Support removed, or something (water, a block) now occupies the jar's space
            if (!b.getRelative(BlockFace.DOWN).getType().isSolid() || !b.getType().isAir()) {
                if (broken == null) broken = new ArrayList<>();
                broken.add(j);
                continue;
            }
            if (j.state != State.PROCESSING) continue;

            JarRecipe r = recipes.get(j.recipeId);
            if (r == null) {                                   // recipe was removed from the config
                j.state = State.FILLING;
                j.recipeId = null;
                refresh(j);
                save(b.getChunk());
            } else if (now >= j.startedAt + r.millis()) {
                finish(j, r);
            }
        }

        if (broken != null) {
            for (PlacedJar j : broken) {
                Location loc = j.block.getLocation().add(0.5, 0.3, 0.5);
                for (ItemStack item : pickUp(j)) loc.getWorld().dropItemNaturally(loc, item);
            }
        }
    }

    private void finish(PlacedJar j, JarRecipe r) {
        j.state = State.DONE;
        j.resultId = r.result();
        j.contents.clear();
        j.recipeId = null;
        refresh(j);
        save(j.block.getChunk());

        Location loc = j.block.getLocation().add(0.5, 0.4, 0.5);
        loc.getWorld().playSound(loc, Sound.BLOCK_AMETHYST_BLOCK_CHIME, 1f, 1.2f);
        loc.getWorld().spawnParticle(Particle.HAPPY_VILLAGER, loc, 8, 0.2, 0.2, 0.2);
    }

    // ------------------------------------------------------------------
    // Persistence (chunk PDC; entities are only a view)
    // ------------------------------------------------------------------

    public void loadChunk(Chunk chunk) {
        if (byChunk.containsKey(ChunkRef.of(chunk))) return;
        List<String> saved = chunk.getPersistentDataContainer().get(jarsKey, PersistentDataType.LIST.strings());
        if (saved == null) return;

        for (String line : saved) {
            try {
                String[] p = line.split(";", -1);        // x;y;z;state;result;recipe;startedAt;yaw;contents
                Block block = chunk.getWorld().getBlockAt(
                        Integer.parseInt(p[0]), Integer.parseInt(p[1]), Integer.parseInt(p[2]));
                State state = State.valueOf(p[3]);
                String result = un(p[4]);
                String recipe = un(p[5]);
                long startedAt = Long.parseLong(p[6]);
                float yaw = Float.parseFloat(p[7]);
                List<String> contents = new ArrayList<>();
                if (!"-".equals(p[8])) for (String c : p[8].split(",")) contents.add(c);

                if (state == State.DONE && !Items.exists(result)) continue;   // item no longer exists
                if (state == State.PROCESSING && !recipes.containsKey(recipe)) {
                    state = State.FILLING;
                    recipe = null;
                }
                spawn(block, state, contents, recipe, startedAt, result, yaw);
            } catch (RuntimeException ex) {
                plugin.getLogger().warning("Skipping bad jar entry: " + line);
            }
        }
    }

    /** Forget this chunk's jars in memory; their entities are non-persistent. Data was saved on every change. */
    public void unloadChunk(Chunk chunk) {
        Set<PlacedJar> set = byChunk.remove(ChunkRef.of(chunk));
        if (set == null) return;
        for (PlacedJar j : set) {
            jars.remove(j.block);
            byHitbox.remove(j.hitbox.getUniqueId());
        }
    }

    private void save(Chunk chunk) {
        PersistentDataContainer pdc = chunk.getPersistentDataContainer();
        Set<PlacedJar> set = byChunk.get(ChunkRef.of(chunk));
        if (set == null || set.isEmpty()) {
            pdc.remove(jarsKey);
            return;
        }
        List<String> lines = new ArrayList<>();
        for (PlacedJar j : set) lines.add(lineOf(j));
        pdc.set(jarsKey, PersistentDataType.LIST.strings(), lines);
    }

    private static String lineOf(PlacedJar j) {
        return j.block.getX() + ";" + j.block.getY() + ";" + j.block.getZ() + ";" + j.state.name() + ";"
                + nz(j.resultId) + ";" + nz(j.recipeId) + ";" + j.startedAt + ";" + j.yaw + ";"
                + (j.contents.isEmpty() ? "-" : String.join(",", j.contents));
    }

    private static String nz(String s) { return s == null || s.isEmpty() ? "-" : s; }

    private static String un(String s) { return "-".equals(s) ? null : s; }

    // ------------------------------------------------------------------
    // Entities
    // ------------------------------------------------------------------

    private static ItemStack visual(State state, String resultId) {
        return switch (state) {
            case EMPTY -> Items.get(JAR_ID, 1);
            case FILLING, PROCESSING ->
                    Items.get(Items.exists(WORKING_ID) ? WORKING_ID : JAR_ID, 1);
            case DONE -> Items.get(resultId, 1);
        };
    }

    private void refresh(PlacedJar j) {
        j.display.setItemStack(visual(j.state, j.resultId));
    }

    private PlacedJar spawn(Block block, State state, List<String> contents, String recipeId,
                            long startedAt, String resultId, float yaw) {
        World w = block.getWorld();
        Location base = block.getLocation().add(0.5, 0, 0.5);
        Location displayLoc = base.clone().add(0, SCALE / 2, 0);   // model is centred, so lift it by half its height
        displayLoc.setYaw(yaw);

        ItemDisplay display = w.spawn(displayLoc, ItemDisplay.class, d -> {
            d.setItemStack(visual(state, resultId));
            d.setItemDisplayTransform(ItemDisplay.ItemDisplayTransform.NONE);
            d.setTransformation(new Transformation(new Vector3f(), new AxisAngle4f(),
                    new Vector3f(SCALE), new AxisAngle4f()));
            d.setPersistent(false);
        });
        Interaction hitbox = w.spawn(base, Interaction.class, i -> {
            i.setInteractionWidth(0.55f);
            i.setInteractionHeight(SCALE);
            i.setResponsive(true);
            i.setPersistent(false);
        });

        PlacedJar jar = new PlacedJar(block, display, hitbox, yaw, state, contents, recipeId, startedAt, resultId);
        jars.put(block, jar);
        byHitbox.put(hitbox.getUniqueId(), jar);
        byChunk.computeIfAbsent(ChunkRef.of(block), k -> new HashSet<>()).add(jar);
        return jar;
    }

    private void remove(PlacedJar j) {
        j.display.remove();
        j.hitbox.remove();
        jars.remove(j.block);
        byHitbox.remove(j.hitbox.getUniqueId());

        ChunkRef ref = ChunkRef.of(j.block);
        Set<PlacedJar> set = byChunk.get(ref);
        if (set != null) {
            set.remove(j);
            if (set.isEmpty()) byChunk.remove(ref);
        }
        save(j.block.getChunk());
    }

    /** On shutdown or reload: discard entities but keep the saved data. */
    public void removeAll() {
        for (PlacedJar j : jars.values()) {
            j.display.remove();
            j.hitbox.remove();
        }
        jars.clear();
        byHitbox.clear();
        byChunk.clear();
    }
}