package me.lothcat.farmingplus.Plugin.Managers;

import me.lothcat.farmingplus.Plugin.Configs;
import me.lothcat.farmingplus.Plugin.Items;
import me.lothcat.farmingplus.Plugin.Managers.ManagerHelpers.Ingredients;
import org.bukkit.Chunk;
import org.bukkit.Location;
import org.bukkit.NamespacedKey;
import org.bukkit.Particle;
import org.bukkit.Sound;
import org.bukkit.World;
import org.bukkit.block.Block;
import org.bukkit.block.BlockFace;
import org.bukkit.configuration.ConfigurationSection;
import org.bukkit.configuration.file.YamlConfiguration;
import org.bukkit.entity.Interaction;
import org.bukkit.entity.ItemDisplay;
import org.bukkit.inventory.ItemStack;
import org.bukkit.persistence.PersistentDataContainer;
import org.bukkit.persistence.PersistentDataType;
import org.bukkit.plugin.java.JavaPlugin;
import org.bukkit.util.Transformation;
import org.bukkit.util.Vector;
import org.joml.AxisAngle4f;
import org.joml.Vector3f;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ThreadLocalRandom;

/**
 * Drying racks. A rack is a placed item (display + hitbox, like jars and pots) with four hanging slots,
 * like the four slots of a vanilla campfire. Each slot dries on its own.
 *
 * Drying speed (1.0 = the recipe's "seconds"):
 *   biome rate      from "drying-settings" in recipes.yml (deserts fast, swamps slow, ...)
 *   x sun-bonus     when the rack can see the sky, during the day, in clear weather
 *   x 0             when rain or snow is falling on it (a roof keeps it drying)
 * Progress only advances while the speed is above 0, so a rack left in the rain simply waits.
 *
 * Recipes are the entries with "type: drying" in recipes.yml.
 */
public final class RackManager {
    public static final String RACK_ID = "drying_rack";          // the rack item in items.yml
    public static final int SLOTS = 4;

    // ---- tweak these to fit your resource pack model ----
    private static final float RACK_SCALE = 1.0f;                // size of the rack model, in blocks
    private static final float HANG_Y = 0.55f;                   // height of the hanging items' centre above the block
    private static final float HANG_SCALE = 0.4f;                // size of a hanging item
    private static final float[] HANG_X = {-0.3f, -0.1f, 0.1f, 0.3f};   // slot positions along the rack's bar
    private static final int SAVE_EVERY_TICKS = 10;              // progress is written to the chunk every ~10 s

    public enum AddResult { ADDED, FULL, REFUSED }

    public record DryingRecipe(String id, String input, String result, int amount, long millis) {}

    /** One hanging item. When done, key/amount are the result; otherwise key is the input still drying. */
    public static final class Slot {
        public String key;
        long progressMs;
        public boolean done;
        int amount;
        String recipeId;            // null when done, or when the recipe was removed from the config
        ItemDisplay display;

        Slot(String key, long progressMs, boolean done, int amount, String recipeId) {
            this.key = key;
            this.progressMs = progressMs;
            this.done = done;
            this.amount = amount;
            this.recipeId = recipeId;
        }
    }

    public static final class PlacedRack {
        public final Block block;
        final ItemDisplay display;
        final Interaction hitbox;
        final float yaw;
        public final Slot[] slots = new Slot[SLOTS];

        PlacedRack(Block block, ItemDisplay display, Interaction hitbox, float yaw) {
            this.block = block;
            this.display = display;
            this.hitbox = hitbox;
            this.yaw = yaw;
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
    private final NamespacedKey racksKey;

    private final Map<String, DryingRecipe> recipes = new LinkedHashMap<>();
    private final Map<String, Double> biomeRates = new HashMap<>();
    private double defaultRate = 1.0;
    private double sunBonus = 1.5;

    private final Map<Block, PlacedRack> racks = new HashMap<>();
    private final Map<UUID, PlacedRack> byHitbox = new HashMap<>();
    private final Map<ChunkRef, Set<PlacedRack>> byChunk = new HashMap<>();
    private final Map<ChunkRef, Chunk> dirty = new HashMap<>();
    private int tickCounter = 0;

    public RackManager(JavaPlugin plugin) {
        this.plugin = plugin;
        this.racksKey = new NamespacedKey(plugin, "racks");
    }

    // ------------------------------------------------------------------
    // Recipes and settings
    // ------------------------------------------------------------------

    /** Reads "drying-settings" and the "type: drying" entries from recipes.yml. Call after Items.load(). */
    public void load() {
        recipes.clear();
        biomeRates.clear();

        if (!Items.exists(RACK_ID)) {
            plugin.getLogger().warning("items.yml has no '" + RACK_ID + "' item; drying racks won't work until you add one.");
        }

        YamlConfiguration file = Configs.load(plugin, "recipes.yml");

        ConfigurationSection settings = file.getConfigurationSection("drying-settings");
        defaultRate = settings == null ? 1.0 : Math.max(0, settings.getDouble("default-rate", 1.0));
        sunBonus = settings == null ? 1.5 : Math.max(0, settings.getDouble("sun-bonus", 1.5));
        ConfigurationSection biomes = settings == null ? null : settings.getConfigurationSection("biomes");
        if (biomes != null) {
            // keys are biome ids like "minecraft:desert" (same format as crops.yml)
            for (Map.Entry<String, Object> e : biomes.getValues(false).entrySet()) {
                if (e.getValue() instanceof Number n) biomeRates.put(e.getKey(), Math.max(0, n.doubleValue()));
            }
        }

        ConfigurationSection root = file.getConfigurationSection("recipes");
        if (root == null) return;

        for (String id : root.getKeys(false)) {
            ConfigurationSection s = root.getConfigurationSection(id);
            if (s == null || !"drying".equalsIgnoreCase(s.getString("type"))) continue;

            String input = s.getString("input");
            String result = s.getString("result");
            if (input == null || result == null) {
                plugin.getLogger().warning("recipes.yml: drying recipe '" + id + "' needs an 'input' and a 'result'.");
                continue;
            }
            String bad = Ingredients.firstInvalid(List.of(input));
            if (bad != null) {
                plugin.getLogger().warning("recipes.yml: drying recipe '" + id + "' has an unknown input '" + bad + "'.");
                continue;
            }
            if (result.startsWith("#") || Ingredients.stackOf(result) == null) {
                plugin.getLogger().warning("recipes.yml: drying recipe '" + id + "' has an unknown result '" + result + "'.");
                continue;
            }

            int amount = Math.max(1, Math.min(64, s.getInt("amount", 1)));
            long millis = Math.max(1000L, (long) (s.getDouble("seconds", 120) * 1000));
            recipes.put(id, new DryingRecipe(id, input, result, amount, millis));
        }
        plugin.getLogger().info("Loaded " + recipes.size() + " drying rack recipes.");
    }

    /** The recipe that dries this item, or null. */
    public DryingRecipe recipeFor(String key) {
        for (DryingRecipe r : recipes.values()) {
            if (Ingredients.tokenMatches(r.input(), key)) return r;
        }
        return null;
    }

    public boolean isRackItem(String id) { return RACK_ID.equals(id); }

    // ------------------------------------------------------------------
    // Drying conditions
    // ------------------------------------------------------------------

    /** Nothing solid (or leaves, or water) above the rack, so rain and sun reach it. */
    private static boolean underSky(Block b) {
        return b.getWorld().getHighestBlockYAt(b.getX(), b.getZ()) < b.getY();
    }

    /**
     * Rain or snow is falling on the rack. Biomes with no rainfall at all (deserts, savannas, badlands,
     * the Nether, the End) have humidity 0 and stay dry in a storm, exactly as in vanilla.
     */
    public boolean isGettingWet(Block b) {
        World w = b.getWorld();
        return w.hasStorm() && b.getHumidity() > 0 && underSky(b);
    }

    private boolean inSun(Block b) {
        World w = b.getWorld();
        return !w.hasStorm() && w.isDayTime() && underSky(b);
    }

    /** Current drying speed for this spot; 0 means paused. */
    public double rateAt(Block b) {
        if (isGettingWet(b)) return 0;
        double rate = biomeRates.getOrDefault(b.getBiome().getKey().toString(), defaultRate);
        if (inSun(b)) rate *= sunBonus;
        return rate;
    }

    // ------------------------------------------------------------------
    // Lookups
    // ------------------------------------------------------------------

    public boolean isRack(Block b) { return racks.containsKey(b); }

    public PlacedRack byHitbox(UUID id) { return byHitbox.get(id); }

    /** One line describing the rack, for the action bar. */
    public String status(PlacedRack r) {
        int ready = 0;
        int drying = 0;
        long longestLeftMs = 0;
        boolean stale = false;
        for (Slot s : r.slots) {
            if (s == null) continue;
            if (s.done) {
                ready++;
                continue;
            }
            DryingRecipe recipe = s.recipeId == null ? null : recipes.get(s.recipeId);
            if (recipe == null) {
                stale = true;
                continue;
            }
            drying++;
            longestLeftMs = Math.max(longestLeftMs, recipe.millis() - s.progressMs);
        }
        if (ready == 0 && drying == 0) {
            return stale ? "This no longer dries here. Take it back with an empty hand." : "An empty drying rack. Hang something on it.";
        }

        StringBuilder sb = new StringBuilder();
        if (drying > 0) {
            double rate = rateAt(r.block);
            sb.append("Drying ").append(drying).append(": ");
            if (rate <= 0) {
                sb.append("paused, it's getting rained on");
            } else {
                long secs = (long) Math.ceil(longestLeftMs / 1000.0 / rate);
                sb.append("about ").append(secs).append("s left");
                if (inSun(r.block)) sb.append(" (sunny, drying faster)");
            }
        }
        if (ready > 0) {
            if (sb.length() > 0) sb.append(". ");
            sb.append(ready).append(" ready, take with an empty hand");
        }
        return sb.append('.').toString();
    }

    // ------------------------------------------------------------------
    // Placing, hanging, taking, picking up
    // ------------------------------------------------------------------

    public PlacedRack place(Block target, float yaw) {
        PlacedRack rack = spawn(target, yaw, new Slot[SLOTS]);
        save(target.getChunk());
        return rack;
    }

    /** Hangs one item in the first free slot. The caller removes it from the player's hand on ADDED. */
    public AddResult hang(PlacedRack r, String key) {
        DryingRecipe recipe = recipeFor(key);
        if (recipe == null) return AddResult.REFUSED;
        for (int i = 0; i < SLOTS; i++) {
            if (r.slots[i] != null) continue;
            r.slots[i] = new Slot(key, 0, false, 1, recipe.id());
            showSlot(r, i);
            save(r.block.getChunk());
            return AddResult.ADDED;
        }
        return AddResult.FULL;
    }

    /**
     * Empty-hand use: takes every finished item. If nothing is finished, takes back the item
     * hung most recently instead (so a mistake can be undone). Returns what the player gets.
     */
    public List<ItemStack> take(PlacedRack r) {
        List<ItemStack> out = new ArrayList<>();
        for (int i = 0; i < SLOTS; i++) {
            Slot s = r.slots[i];
            if (s == null || !s.done) continue;
            addStack(out, s);
            clearSlot(r, i);
        }
        if (out.isEmpty()) {
            for (int i = SLOTS - 1; i >= 0; i--) {
                if (r.slots[i] == null) continue;
                addStack(out, r.slots[i]);
                clearSlot(r, i);
                break;
            }
        }
        if (!out.isEmpty()) save(r.block.getChunk());
        return out;
    }

    /** Removes the rack and returns the rack item plus everything hanging on it (dried or not). */
    public List<ItemStack> pickUp(PlacedRack r) {
        List<ItemStack> out = new ArrayList<>();
        if (Items.exists(RACK_ID)) out.add(Items.get(RACK_ID, 1));
        for (Slot s : r.slots) {
            if (s != null) addStack(out, s);
        }
        remove(r);
        return out;
    }

    private static void addStack(List<ItemStack> out, Slot s) {
        ItemStack item = Ingredients.stackOf(s.key);
        if (item == null) return;
        item.setAmount(Math.max(1, s.amount));
        out.add(item);
    }

    private void clearSlot(PlacedRack r, int i) {
        Slot s = r.slots[i];
        if (s != null && s.display != null) s.display.remove();
        r.slots[i] = null;
    }

    // ------------------------------------------------------------------
    // Ticking (once per second)
    // ------------------------------------------------------------------

    public void tick() {
        tickCounter++;
        List<PlacedRack> broken = null;

        for (PlacedRack r : racks.values()) {
            Block b = r.block;
            if (!b.getRelative(BlockFace.DOWN).getType().isSolid() || !b.getType().isAir()) {
                if (broken == null) broken = new ArrayList<>();
                broken.add(r);
                continue;
            }

            boolean anyDrying = false;
            for (Slot s : r.slots) {
                if (s != null && !s.done && s.recipeId != null) {
                    anyDrying = true;
                    break;
                }
            }
            if (!anyDrying) continue;

            double rate = rateAt(b);                     // worked out once per rack, not per slot
            if (rate <= 0) continue;
            long step = Math.round(1000 * rate);

            for (int i = 0; i < SLOTS; i++) {
                Slot s = r.slots[i];
                if (s == null || s.done || s.recipeId == null) continue;
                DryingRecipe recipe = recipes.get(s.recipeId);
                if (recipe == null) {                    // recipe was removed from the config
                    s.recipeId = null;
                    markDirty(r);
                    continue;
                }
                s.progressMs += step;
                markDirty(r);
                if (ThreadLocalRandom.current().nextInt(8) == 0) {
                    b.getWorld().spawnParticle(Particle.WHITE_ASH, slotLocation(r, i), 2, 0.05, 0.05, 0.05, 0);
                }
                if (s.progressMs >= recipe.millis()) finish(r, i, recipe);
            }
        }

        if (broken != null) {
            for (PlacedRack r : broken) {
                Location loc = r.block.getLocation().add(0.5, 0.5, 0.5);
                for (ItemStack item : pickUp(r)) loc.getWorld().dropItemNaturally(loc, item);
            }
        }
        if (tickCounter % SAVE_EVERY_TICKS == 0) flushDirty();
    }

    private void finish(PlacedRack r, int i, DryingRecipe recipe) {
        Slot s = r.slots[i];
        s.key = recipe.result();
        s.amount = recipe.amount();
        s.done = true;
        s.recipeId = null;
        s.progressMs = 0;
        showSlot(r, i);
        save(r.block.getChunk());

        Location loc = slotLocation(r, i);
        loc.getWorld().playSound(loc, Sound.BLOCK_GRASS_BREAK, 0.6f, 1.5f);
        loc.getWorld().spawnParticle(Particle.HAPPY_VILLAGER, loc, 3, 0.1, 0.1, 0.1);
    }

    // ------------------------------------------------------------------
    // Persistence (chunk PDC; entities are only a view)
    // ------------------------------------------------------------------

    public void loadChunk(Chunk chunk) {
        if (byChunk.containsKey(ChunkRef.of(chunk)) || !Items.exists(RACK_ID)) return;
        List<String> saved = chunk.getPersistentDataContainer().get(racksKey, PersistentDataType.LIST.strings());
        if (saved == null) return;

        for (String line : saved) {
            try {
                String[] p = line.split(";", -1);    // x;y;z;yaw;slot,slot,slot,slot   slot = - | key|progress|done|amount
                Block block = chunk.getWorld().getBlockAt(
                        Integer.parseInt(p[0]), Integer.parseInt(p[1]), Integer.parseInt(p[2]));
                float yaw = Float.parseFloat(p[3]);
                String[] parts = p[4].split(",", -1);
                Slot[] slots = new Slot[SLOTS];
                for (int i = 0; i < SLOTS && i < parts.length; i++) slots[i] = parseSlot(parts[i]);
                spawn(block, yaw, slots);
            } catch (RuntimeException ex) {
                plugin.getLogger().warning("Skipping bad drying rack entry: " + line);
            }
        }
    }

    private Slot parseSlot(String text) {
        if ("-".equals(text)) return null;
        String[] f = text.split("\\|", -1);
        String key = f[0];
        if (Ingredients.stackOf(key) == null) return null;          // item no longer exists at all
        long progress = Long.parseLong(f[1]);
        boolean done = Boolean.parseBoolean(f[2]);
        int amount = Integer.parseInt(f[3]);
        if (done) return new Slot(key, 0, true, amount, null);

        // Still drying: find its recipe again (it may have been renamed, changed or removed)
        DryingRecipe r = recipeFor(key);
        return new Slot(key, r == null ? progress : Math.min(progress, r.millis() - 1), false, amount,
                r == null ? null : r.id());
    }

    /** Called just before a chunk unloads, the last safe moment to write its data. */
    public void flushChunk(Chunk chunk) {
        if (dirty.remove(ChunkRef.of(chunk)) != null) write(chunk);
    }

    /** Forget this chunk's racks in memory; their entities are non-persistent. */
    public void unloadChunk(Chunk chunk) {
        flushChunk(chunk);
        Set<PlacedRack> set = byChunk.remove(ChunkRef.of(chunk));
        if (set == null) return;
        for (PlacedRack r : set) {
            racks.remove(r.block);
            byHitbox.remove(r.hitbox.getUniqueId());
        }
    }

    private void markDirty(PlacedRack r) {
        Chunk c = r.block.getChunk();
        dirty.put(ChunkRef.of(c), c);
    }

    private void flushDirty() {
        if (dirty.isEmpty()) return;
        for (Chunk c : dirty.values()) {
            if (c.isLoaded()) write(c);
        }
        dirty.clear();
    }

    /** Writes a chunk now (used for changes the player can see, like hanging an item). */
    private void save(Chunk chunk) {
        dirty.remove(ChunkRef.of(chunk));
        write(chunk);
    }

    private void write(Chunk chunk) {
        PersistentDataContainer pdc = chunk.getPersistentDataContainer();
        Set<PlacedRack> set = byChunk.get(ChunkRef.of(chunk));
        if (set == null || set.isEmpty()) {
            pdc.remove(racksKey);
            return;
        }
        List<String> lines = new ArrayList<>();
        for (PlacedRack r : set) {
            StringBuilder sb = new StringBuilder();
            sb.append(r.block.getX()).append(';').append(r.block.getY()).append(';').append(r.block.getZ())
                    .append(';').append(r.yaw).append(';');
            for (int i = 0; i < SLOTS; i++) {
                if (i > 0) sb.append(',');
                Slot s = r.slots[i];
                if (s == null) sb.append('-');
                else sb.append(s.key).append('|').append(s.progressMs).append('|').append(s.done).append('|').append(s.amount);
            }
            lines.add(sb.toString());
        }
        pdc.set(racksKey, PersistentDataType.LIST.strings(), lines);
    }

    // ------------------------------------------------------------------
    // Entities
    // ------------------------------------------------------------------

    /** Where slot i hangs: spread along the rack's bar, turned with the rack. */
    private static Location slotLocation(PlacedRack r, int i) {
        Vector along = new Vector(HANG_X[i], 0, 0).rotateAroundY(Math.toRadians(-r.yaw));
        return r.block.getLocation().add(0.5, HANG_Y, 0.5).add(along);
    }

    private void showSlot(PlacedRack r, int i) {
        Slot s = r.slots[i];
        if (s == null) return;
        ItemStack look = Ingredients.stackOf(s.key);
        if (look == null) return;
        look.setAmount(1);

        if (s.display != null && s.display.isValid()) {
            s.display.setItemStack(look);
            return;
        }
        Location loc = slotLocation(r, i);
        loc.setYaw(r.yaw);
        s.display = r.block.getWorld().spawn(loc, ItemDisplay.class, d -> {
            d.setItemStack(look);
            d.setItemDisplayTransform(ItemDisplay.ItemDisplayTransform.FIXED);
            d.setTransformation(new Transformation(new Vector3f(), new AxisAngle4f(),
                    new Vector3f(HANG_SCALE), new AxisAngle4f()));
            d.setPersistent(false);
        });
    }

    private PlacedRack spawn(Block block, float yaw, Slot[] slots) {
        World w = block.getWorld();
        Location base = block.getLocation().add(0.5, 0, 0.5);
        Location displayLoc = base.clone().add(0, RACK_SCALE / 2, 0);   // model is centred, so lift it by half its height
        displayLoc.setYaw(yaw);

        ItemDisplay display = w.spawn(displayLoc, ItemDisplay.class, d -> {
            d.setItemStack(Items.get(RACK_ID, 1));
            d.setItemDisplayTransform(ItemDisplay.ItemDisplayTransform.NONE);
            d.setTransformation(new Transformation(new Vector3f(), new AxisAngle4f(),
                    new Vector3f(RACK_SCALE), new AxisAngle4f()));
            d.setPersistent(false);
        });
        Interaction hitbox = w.spawn(base, Interaction.class, i -> {
            i.setInteractionWidth(0.9f);
            i.setInteractionHeight(RACK_SCALE);
            i.setResponsive(true);
            i.setPersistent(false);
        });

        PlacedRack rack = new PlacedRack(block, display, hitbox, yaw);
        for (int i = 0; i < SLOTS; i++) {
            rack.slots[i] = slots[i];
            showSlot(rack, i);
        }
        racks.put(block, rack);
        byHitbox.put(hitbox.getUniqueId(), rack);
        byChunk.computeIfAbsent(ChunkRef.of(block), k -> new HashSet<>()).add(rack);
        return rack;
    }

    private void remove(PlacedRack r) {
        despawn(r);
        racks.remove(r.block);
        byHitbox.remove(r.hitbox.getUniqueId());

        ChunkRef ref = ChunkRef.of(r.block);
        Set<PlacedRack> set = byChunk.get(ref);
        if (set != null) {
            set.remove(r);
            if (set.isEmpty()) byChunk.remove(ref);
        }
        save(r.block.getChunk());
    }

    private static void despawn(PlacedRack r) {
        r.display.remove();
        r.hitbox.remove();
        for (Slot s : r.slots) {
            if (s != null && s.display != null) s.display.remove();
        }
    }

    /** On shutdown or reload: write pending progress, then discard entities but keep the saved data. */
    public void removeAll() {
        flushDirty();
        for (PlacedRack r : racks.values()) despawn(r);
        racks.clear();
        byHitbox.clear();
        byChunk.clear();
    }
}
