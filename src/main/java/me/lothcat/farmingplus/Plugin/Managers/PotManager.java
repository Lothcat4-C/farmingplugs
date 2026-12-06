package me.lothcat.farmingplus.Plugin.Managers;

import me.lothcat.farmingplus.Plugin.Configs;
import me.lothcat.farmingplus.Plugin.Items;
import me.lothcat.farmingplus.Plugin.Managers.ManagerHelpers.ChunkRef;
import me.lothcat.farmingplus.Plugin.Managers.ManagerHelpers.Ingredients;
import org.bukkit.Chunk;
import org.bukkit.Location;
import org.bukkit.Material;
import org.bukkit.NamespacedKey;
import org.bukkit.Particle;
import org.bukkit.Sound;
import org.bukkit.World;
import org.bukkit.block.Block;
import org.bukkit.block.BlockFace;
import org.bukkit.block.data.Lightable;
import org.bukkit.configuration.ConfigurationSection;
import org.bukkit.entity.Interaction;
import org.bukkit.entity.ItemDisplay;
import org.bukkit.inventory.ItemStack;
import org.bukkit.persistence.PersistentDataContainer;
import org.bukkit.persistence.PersistentDataType;
import org.bukkit.plugin.java.JavaPlugin;
import org.bukkit.util.BoundingBox;
import org.bukkit.util.Transformation;
import org.joml.AxisAngle4f;
import org.joml.Vector3f;

import java.util.ArrayList;
import java.util.EnumSet;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;

/**
 * Cooking pots. A pot is a placed item (display + hitbox) that can sit on any solid block,
 * but only simmers while the block under it is a heat source.
 *
 *   EMPTY    just placed or emptied
 *   FILLING  has ingredients that don't match a recipe yet
 *   COOKING  ingredients match a recipe; progress only advances while heated
 *   DONE     food is ready; right-click with the recipe's container to serve one portion
 *
 * Recipes are the entries with "type: pot" in recipes.yml.
 */
public final class PotManager {
    public static final String POT_ID = "cooking_pot";           // the pot item in items.yml
    public static final String FULL_ID = "cooking_pot_full";     // optional look when it holds something
    public static final String CAMPFIRE_ID = "cooking_pot_campfire";            // optional look on a campfire
    public static final String CAMPFIRE_FULL_ID = "cooking_pot_campfire_full";  // optional look on a campfire, holding something

    private static final float SCALE = 0.8f;                     // size of the pot model, in blocks
    private static final int MAX_INGREDIENTS = 6;
    private static final int SAVE_EVERY_TICKS = 10;              // progress is written to the chunk every ~10 s

    private static final Set<Material> LIT_HEAT = EnumSet.of(Material.CAMPFIRE, Material.SOUL_CAMPFIRE,
            Material.FURNACE, Material.BLAST_FURNACE, Material.SMOKER);          // must be lit
    private static final Set<Material> ALWAYS_HEAT = EnumSet.of(Material.MAGMA_BLOCK);

    public enum State { EMPTY, FILLING, COOKING, DONE }

    public enum AddResult { ADDED, STARTED, REFUSED }

    public record PotRecipe(String id, List<String> ingredients, String container,
                            String result, int servings, long millis) {}

    public static final class PlacedPot {
        public final Block block;
        final ItemDisplay display;
        final Interaction hitbox;
        final float yaw;
        public State state;
        public final List<String> contents;
        String recipeId;
        long progressMs;
        int servingsLeft;
        boolean onCampfire;       // which look it's showing; checked each tick in case the block below changes

        public int servingsLeft() { return servingsLeft; }

        PlacedPot(Block block, ItemDisplay display, Interaction hitbox, float yaw, State state,
                  List<String> contents, String recipeId, long progressMs, int servingsLeft) {
            this.block = block;
            this.display = display;
            this.hitbox = hitbox;
            this.yaw = yaw;
            this.state = state;
            this.contents = contents;
            this.recipeId = recipeId;
            this.progressMs = progressMs;
            this.servingsLeft = servingsLeft;
        }
    }

    private final JavaPlugin plugin;
    private final NamespacedKey potsKey;

    private final Map<String, PotRecipe> recipes = new LinkedHashMap<>();

    private final Map<Block, PlacedPot> pots = new HashMap<>();
    private final Map<UUID, PlacedPot> byHitbox = new HashMap<>();
    private final Map<ChunkRef, Set<PlacedPot>> byChunk = new HashMap<>();
    private final Map<ChunkRef, Chunk> dirty = new HashMap<>();
    private int tickCounter = 0;

    public PotManager(JavaPlugin plugin) {
        this.plugin = plugin;
        this.potsKey = new NamespacedKey(plugin, "pots");
    }

    // ------------------------------------------------------------------
    // Recipes
    // ------------------------------------------------------------------

    /** Reads the "type: pot" entries from recipes.yml. Call after ModItems.load(). */
    public void load() {
        recipes.clear();

        if (!Items.exists(POT_ID)) {
            plugin.getLogger().warning("items.yml has no '" + POT_ID + "' item; pots won't work until you add one.");
        }

        ConfigurationSection root = Configs.load(plugin, "recipes.yml").getConfigurationSection("recipes");
        if (root == null) return;

        for (String id : root.getKeys(false)) {
            ConfigurationSection s = root.getConfigurationSection(id);
            if (s == null || !"pot".equalsIgnoreCase(s.getString("type"))) continue;

            List<String> ingredients = s.getStringList("ingredients");
            String container = s.getString("container", "BOWL");
            String result = s.getString("result");

            if (ingredients.isEmpty() || ingredients.size() > MAX_INGREDIENTS) {
                plugin.getLogger().warning("recipes.yml: pot recipe '" + id + "' needs 1 to " + MAX_INGREDIENTS + " ingredients.");
                continue;
            }
            String bad = Ingredients.firstInvalid(ingredients);
            if (bad == null) bad = Ingredients.firstInvalid(List.of(container));
            if (bad != null) {
                plugin.getLogger().warning("recipes.yml: pot recipe '" + id + "' has an unknown ingredient or container '" + bad + "'.");
                continue;
            }
            if (!Items.exists(result)) {
                plugin.getLogger().warning("recipes.yml: pot recipe '" + id + "' has an unknown result '" + result + "'.");
                continue;
            }

            int servings = Math.max(1, Math.min(16, s.getInt("servings", 4)));
            long millis = Math.max(1000L, (long) (s.getDouble("seconds", 40) * 1000));
            recipes.put(id, new PotRecipe(id, List.copyOf(ingredients), container, result, servings, millis));
        }
        plugin.getLogger().info("Loaded " + recipes.size() + " pot recipes.");
    }

    private PotRecipe findExact(List<String> contents) {
        for (PotRecipe r : recipes.values()) {
            List<String> left = Ingredients.assign(r.ingredients(), contents);
            if (left != null && left.isEmpty()) return r;
        }
        return null;
    }

    /** Would the pot's contents plus this item still be heading toward some recipe? */
    private boolean canAccept(List<String> contents, String key) {
        List<String> next = new ArrayList<>(contents);
        next.add(key);
        for (PotRecipe r : recipes.values()) {
            if (Ingredients.assign(r.ingredients(), next) != null) return true;
        }
        return false;
    }

    public boolean isIngredient(String key) { return canAccept(List.of(), key); }

    public boolean isPotItem(String id) { return POT_ID.equals(id); }

    public PotRecipe recipeOf(PlacedPot p) { return recipes.get(p.recipeId); }

    // ------------------------------------------------------------------
    // Heat and support
    // ------------------------------------------------------------------

    public boolean isHeated(Block potBlock) {
        Block below = potBlock.getRelative(BlockFace.DOWN);
        Material m = below.getType();
        if (ALWAYS_HEAT.contains(m)) return true;
        return LIT_HEAT.contains(m) && below.getBlockData() instanceof Lightable l && l.isLit();
    }

    /** A pot can stand on any solid block, plus campfires (which are shorter than a full block). */
    public boolean canSupport(Block block) {
        Material m = block.getType();
        return m.isSolid() || LIT_HEAT.contains(m);
    }

    /** The y coordinate of the top surface the pot stands on (campfires and slabs are lower than a full block). */
    private static double baseY(Block target) {
        Block below = target.getRelative(BlockFace.DOWN);
        BoundingBox box = below.getBoundingBox();
        return (below.isEmpty() || box.getHeight() <= 0) ? target.getY() : box.getMaxY();
    }

    // ------------------------------------------------------------------
    // Lookups
    // ------------------------------------------------------------------

    public boolean isPot(Block b) { return pots.containsKey(b); }

    public PlacedPot byHitbox(UUID id) { return byHitbox.get(id); }

    /** False once the pot has been picked up, broken or unloaded (an open menu then closes). */
    public boolean isActive(PlacedPot p) { return pots.get(p.block) == p; }

    public static int maxIngredients() { return MAX_INGREDIENTS; }

    /** How far through cooking it is, 0 to 1 (0 unless it's cooking). */
    public double progress(PlacedPot p) {
        PotRecipe r = recipes.get(p.recipeId);
        if (p.state != State.COOKING || r == null) return 0;
        return Math.min(1.0, p.progressMs / (double) r.millis());
    }

    public long secondsLeft(PlacedPot p) {
        PotRecipe r = recipes.get(p.recipeId);
        if (r == null) return 0;
        return Math.max(0, (r.millis() - p.progressMs + 999) / 1000);
    }

    /** One line describing what the pot is doing, for the action bar. */
    public String status(PlacedPot p) {
        PotRecipe r = recipes.get(p.recipeId);
        switch (p.state) {
            case FILLING:
                return "In the pot: " + Ingredients.summary(p.contents) + ".";
            case COOKING:
                return isHeated(p.block)
                        ? "Simmering... " + secondsLeft(p) + "s left."
                        : "Ready to cook, but it needs a heat source under it (a lit campfire or furnace).";
            case DONE:
                return r == null ? "Ready." : "Ready: " + p.servingsLeft + " servings. Serve with a "
                        + Ingredients.pretty(r.container()) + ".";
            default:
                return "Empty. Add ingredients.";
        }
    }

    // ------------------------------------------------------------------
    // Placing, adding, serving, picking up
    // ------------------------------------------------------------------

    public PlacedPot place(Block target, float yaw) {
        PlacedPot pot = spawn(target, State.EMPTY, new ArrayList<>(), null, 0L, 0, yaw);
        save(target.getChunk());
        return pot;
    }

    /** Adds one ingredient. The caller removes it from the player's hand when this returns ADDED or STARTED. */
    public AddResult tryAdd(PlacedPot p, String key) {
        if (!canAccept(p.contents, key)) return AddResult.REFUSED;

        p.contents.add(key);
        PotRecipe match = findExact(p.contents);
        if (match != null) {
            p.state = State.COOKING;
            p.recipeId = match.id();
            p.progressMs = 0;
        } else {
            p.state = State.FILLING;
        }
        refresh(p);
        save(p.block.getChunk());
        return match != null ? AddResult.STARTED : AddResult.ADDED;
    }

    /**
     * Takes one ingredient back out (filling or cooking only). Cooking stops and the pot checks again
     * whether what's left is a full recipe, which starts cooking from the beginning.
     * Returns the item to give back, or null if there's nothing at that position.
     */
    public ItemStack takeOut(PlacedPot p, int index) {
        if ((p.state != State.FILLING && p.state != State.COOKING) || index < 0 || index >= p.contents.size()) return null;
        String key = p.contents.remove(index);
        if (p.contents.isEmpty()) {
            p.state = State.EMPTY;
            p.recipeId = null;
        } else {
            PotRecipe match = findExact(p.contents);
            p.state = match != null ? State.COOKING : State.FILLING;
            p.recipeId = match != null ? match.id() : null;
        }
        p.progressMs = 0;
        refresh(p);
        save(p.block.getChunk());
        return Ingredients.stackOf(key);
    }

    /** Takes one portion of the finished food. The caller removes the container from the player's hand. */
    public ItemStack serve(PlacedPot p) {
        PotRecipe r = recipes.get(p.recipeId);
        if (p.state != State.DONE || r == null || !Items.exists(r.result())) return null;

        p.servingsLeft--;
        if (p.servingsLeft <= 0) {
            p.state = State.EMPTY;
            p.recipeId = null;
            p.servingsLeft = 0;
        }
        refresh(p);
        save(p.block.getChunk());
        return Items.get(r.result(), 1);
    }

    /** Removes the pot and returns the pot item plus whatever was inside (ingredients, or the remaining food). */
    public List<ItemStack> pickUp(PlacedPot p) {
        List<ItemStack> out = new ArrayList<>();
        if (Items.exists(POT_ID)) out.add(Items.get(POT_ID, 1));

        if (p.state == State.DONE) {
            PotRecipe r = recipes.get(p.recipeId);
            if (r != null && Items.exists(r.result()) && p.servingsLeft > 0) {
                out.add(Items.get(r.result(), p.servingsLeft));
            }
        } else {
            for (String key : p.contents) {
                ItemStack s = Ingredients.stackOf(key);
                if (s != null) out.add(s);
            }
        }
        remove(p);
        return out;
    }

    // ------------------------------------------------------------------
    // Ticking (once per second)
    // ------------------------------------------------------------------

    public void tick() {
        tickCounter++;
        List<PlacedPot> broken = null;

        for (PlacedPot p : pots.values()) {
            Block b = p.block;
            if (!canSupport(b.getRelative(BlockFace.DOWN)) || !b.getType().isAir()) {
                if (broken == null) broken = new ArrayList<>();
                broken.add(p);
                continue;
            }
            if (isOnCampfire(b) != p.onCampfire) refresh(p);    // the block below was swapped without breaking the pot
            if (p.state != State.COOKING) continue;

            PotRecipe r = recipes.get(p.recipeId);
            if (r == null) {                                   // recipe was removed from the config
                p.state = State.FILLING;
                p.recipeId = null;
                refresh(p);
                markDirty(p);
                continue;
            }
            if (!isHeated(b)) continue;                        // no heat, no progress

            p.progressMs += 1000;
            markDirty(p);
            Location steam = potCenter(p).add(0, SCALE / 2, 0);
            b.getWorld().spawnParticle(Particle.CAMPFIRE_COSY_SMOKE, steam, 1, 0.1, 0.0, 0.1, 0.01);
            if (p.progressMs >= r.millis()) finish(p, r);
        }

        if (broken != null) {
            for (PlacedPot p : broken) {
                Location loc = potCenter(p);
                for (ItemStack item : pickUp(p)) loc.getWorld().dropItemNaturally(loc, item);
            }
        }
        if (tickCounter % SAVE_EVERY_TICKS == 0) flushDirty();
    }

    private void finish(PlacedPot p, PotRecipe r) {
        p.state = State.DONE;
        p.servingsLeft = r.servings();
        p.contents.clear();
        refresh(p);
        save(p.block.getChunk());

        Location loc = potCenter(p).add(0, SCALE / 2, 0);
        loc.getWorld().playSound(loc, Sound.BLOCK_AMETHYST_BLOCK_CHIME, 1f, 0.9f);
        loc.getWorld().spawnParticle(Particle.HAPPY_VILLAGER, loc, 8, 0.25, 0.2, 0.25);
    }

    private Location potCenter(PlacedPot p) {
        return new Location(p.block.getWorld(), p.block.getX() + 0.5, baseY(p.block), p.block.getZ() + 0.5);
    }

    // ------------------------------------------------------------------
    // Persistence (chunk PDC; entities are only a view)
    // ------------------------------------------------------------------

    public void loadChunk(Chunk chunk) {
        if (byChunk.containsKey(ChunkRef.of(chunk)) || !Items.exists(POT_ID)) return;
        List<String> saved = chunk.getPersistentDataContainer().get(potsKey, PersistentDataType.LIST.strings());
        if (saved == null) return;

        for (String line : saved) {
            try {
                String[] p = line.split(";", -1);   // x;y;z;state;recipe;progressMs;servings;yaw;contents
                Block block = chunk.getWorld().getBlockAt(
                        Integer.parseInt(p[0]), Integer.parseInt(p[1]), Integer.parseInt(p[2]));
                State state = State.valueOf(p[3]);
                String recipe = "-".equals(p[4]) ? null : p[4];
                long progress = Long.parseLong(p[5]);
                int servings = Integer.parseInt(p[6]);
                float yaw = Float.parseFloat(p[7]);
                List<String> contents = new ArrayList<>();
                if (!"-".equals(p[8])) for (String c : p[8].split(",")) contents.add(c);

                PotRecipe r = recipe == null ? null : recipes.get(recipe);
                if (state == State.COOKING && r == null) {
                    state = State.FILLING;
                    recipe = null;
                }
                if (state == State.DONE && (r == null || !Items.exists(r.result()))) {
                    state = State.EMPTY;
                    recipe = null;
                    servings = 0;
                }
                spawn(block, state, contents, recipe, progress, servings, yaw);
            } catch (RuntimeException ex) {
                plugin.getLogger().warning("Skipping bad pot entry: " + line);
            }
        }
    }

    /** Called just before a chunk unloads, the last safe moment to write its data. */
    public void flushChunk(Chunk chunk) {
        ChunkRef ref = ChunkRef.of(chunk);
        if (dirty.remove(ref) != null) write(chunk);
    }

    /** Forget this chunk's pots in memory; their entities are non-persistent. */
    public void unloadChunk(Chunk chunk) {
        flushChunk(chunk);                                      // write pending progress first
        Set<PlacedPot> set = byChunk.remove(ChunkRef.of(chunk));
        if (set == null) return;
        for (PlacedPot p : set) {
            pots.remove(p.block);
            byHitbox.remove(p.hitbox.getUniqueId());
        }
    }

    private void markDirty(PlacedPot p) {
        Chunk c = p.block.getChunk();
        dirty.put(ChunkRef.of(c), c);
    }

    private void flushDirty() {
        if (dirty.isEmpty()) return;
        for (Chunk c : dirty.values()) {
            if (c.isLoaded()) write(c);
        }
        dirty.clear();
    }

    /** Writes a chunk now (used for changes the player can see, like adding an ingredient). */
    private void save(Chunk chunk) {
        dirty.remove(ChunkRef.of(chunk));
        write(chunk);
    }

    private void write(Chunk chunk) {
        PersistentDataContainer pdc = chunk.getPersistentDataContainer();
        Set<PlacedPot> set = byChunk.get(ChunkRef.of(chunk));
        if (set == null || set.isEmpty()) {
            pdc.remove(potsKey);
            return;
        }
        List<String> lines = new ArrayList<>();
        for (PlacedPot p : set) lines.add(lineOf(p));
        pdc.set(potsKey, PersistentDataType.LIST.strings(), lines);
    }

    private static String lineOf(PlacedPot p) {
        return p.block.getX() + ";" + p.block.getY() + ";" + p.block.getZ() + ";" + p.state.name() + ";"
                + (p.recipeId == null ? "-" : p.recipeId) + ";" + p.progressMs + ";" + p.servingsLeft + ";"
                + p.yaw + ";" + (p.contents.isEmpty() ? "-" : String.join(",", p.contents));
    }

    // ------------------------------------------------------------------
    // Entities
    // ------------------------------------------------------------------

    /** Any campfire under the pot, lit or not, normal or soul. */
    private static boolean isOnCampfire(Block potBlock) {
        Material below = potBlock.getRelative(BlockFace.DOWN).getType();
        return below == Material.CAMPFIRE || below == Material.SOUL_CAMPFIRE;
    }

    /**
     * Which item the placed pot shows. Every look except cooking_pot is optional in items.yml:
     *   on a campfire:  cooking_pot_campfire_full (holding something), else cooking_pot_campfire,
     *                   else the normal looks below
     *   anywhere else:  cooking_pot_full (holding something), else cooking_pot
     */
    private static ItemStack visual(State state, boolean onCampfire) {
        boolean full = state != State.EMPTY;
        if (onCampfire) {
            if (full && Items.exists(CAMPFIRE_FULL_ID)) return Items.get(CAMPFIRE_FULL_ID, 1);
            if (Items.exists(CAMPFIRE_ID)) return Items.get(CAMPFIRE_ID, 1);
        }
        if (full && Items.exists(FULL_ID)) return Items.get(FULL_ID, 1);
        return Items.get(POT_ID, 1);
    }

    private void refresh(PlacedPot p) {
        p.onCampfire = isOnCampfire(p.block);
        p.display.setItemStack(visual(p.state, p.onCampfire));
    }

    private PlacedPot spawn(Block block, State state, List<String> contents, String recipeId,
                            long progressMs, int servingsLeft, float yaw) {
        World w = block.getWorld();
        double baseY = baseY(block);
        Location base = new Location(w, block.getX() + 0.5, baseY, block.getZ() + 0.5);
        Location displayLoc = base.clone().add(0, SCALE / 2, 0);   // model is centred, so lift it by half its height
        displayLoc.setYaw(yaw);

        boolean onCampfire = isOnCampfire(block);
        ItemDisplay display = w.spawn(displayLoc, ItemDisplay.class, d -> {
            d.setItemStack(visual(state, onCampfire));
            d.setItemDisplayTransform(ItemDisplay.ItemDisplayTransform.NONE);
            d.setTransformation(new Transformation(new Vector3f(), new AxisAngle4f(),
                    new Vector3f(SCALE), new AxisAngle4f()));
            d.setPersistent(false);
        });
        Interaction hitbox = w.spawn(base, Interaction.class, i -> {
            i.setInteractionWidth(0.8f);
            i.setInteractionHeight(SCALE);
            i.setResponsive(true);
            i.setPersistent(false);
        });

        PlacedPot pot = new PlacedPot(block, display, hitbox, yaw, state, contents, recipeId, progressMs, servingsLeft);
        pot.onCampfire = onCampfire;
        pots.put(block, pot);
        byHitbox.put(hitbox.getUniqueId(), pot);
        byChunk.computeIfAbsent(ChunkRef.of(block), k -> new HashSet<>()).add(pot);
        return pot;
    }

    private void remove(PlacedPot p) {
        p.display.remove();
        p.hitbox.remove();
        pots.remove(p.block);
        byHitbox.remove(p.hitbox.getUniqueId());

        ChunkRef ref = ChunkRef.of(p.block);
        Set<PlacedPot> set = byChunk.get(ref);
        if (set != null) {
            set.remove(p);
            if (set.isEmpty()) byChunk.remove(ref);
        }
        save(p.block.getChunk());
    }

    /** On shutdown or reload: write pending progress, then discard entities but keep the saved data. */
    public void removeAll() {
        flushDirty();
        for (PlacedPot p : pots.values()) {
            p.display.remove();
            p.hitbox.remove();
        }
        pots.clear();
        byHitbox.clear();
        byChunk.clear();
    }
}