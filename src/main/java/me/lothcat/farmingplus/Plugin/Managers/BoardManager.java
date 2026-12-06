package me.lothcat.farmingplus.Plugin.Managers;

import me.lothcat.farmingplus.Plugin.Configs;
import me.lothcat.farmingplus.Plugin.Items;
import me.lothcat.farmingplus.Plugin.Managers.ManagerHelpers.ChunkRef;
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
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ThreadLocalRandom;

/**
 * Cutting boards. A board is a placed item (display + hitbox, like jars and pots) that holds ONE ingredient.
 *
 *   1. Right-click the board with an ingredient that has a "type: board" recipe: it is laid on the board.
 *   2. Hit the board with the recipe's tool (a knife by default) "cuts" times: each hit is one chop.
 *   3. On the last chop the results pop off the board and the board is free again.
 *
 * There is no timer, so nothing is saved per second: the board only changes when a player uses it.
 * Recipes are the entries with "type: board" in recipes.yml.
 */
public final class BoardManager {
    public static final String BOARD_TAG = "cutting_board";       // any item with  tags: [cutting_board]  in items.yml is a board
    public static final String BOARD_ID = "cutting_board";        // the original board item: always a board, tagged or not
    public static final String DEFAULT_TOOL = "#knife";           // any item with  tags: [knife]  in items.yml

    // ---- tweak these to fit your resource pack models ----
    private static final float BOARD_SCALE = 0.9f;                // size of the board model, in blocks
    private static final float BOARD_TOP = 0.08f;                 // height of the board's top surface above the block
    private static final float FOOD_SCALE = 0.45f;                // size of the ingredient lying on the board
    private static final float SHRINK_TOTAL = 0.35f;             // how much smaller the ingredient is just before the last chop (0.35 = 35%)
    private static final int CHOP_ANIM_TICKS = 3;                 // how long the "squash" of a chop animates
    private static final int MAX_CUTS = 20;

    public enum ChopResult { CHOPPED, FINISHED, WRONG_TOOL, NOTHING }

    /** One output of a board recipe: item, amount range and chance (like crop drops). */
    public record Output(String item, int min, int max, double chance) {}

    public record BoardRecipe(String id, String input, String tool, int cuts, List<Output> outputs) {}

    public static final class PlacedBoard {
        public final Block block;
        final ItemDisplay display;
        final Interaction hitbox;
        final float yaw;
        public final String itemId;  // which board item it is (its wood type): its look, and what it drops
        ItemDisplay food;            // the ingredient lying on the board, or null when empty
        public String contents;      // ingredient key, or null
        String recipeId;
        public int cutsDone;

        PlacedBoard(Block block, ItemDisplay display, Interaction hitbox, float yaw, String itemId) {
            this.block = block;
            this.display = display;
            this.hitbox = hitbox;
            this.yaw = yaw;
            this.itemId = itemId;
        }
    }

    private final JavaPlugin plugin;
    private final NamespacedKey boardsKey;

    private final Map<String, BoardRecipe> recipes = new LinkedHashMap<>();

    private final Map<Block, PlacedBoard> boards = new HashMap<>();
    private final Map<UUID, PlacedBoard> byHitbox = new HashMap<>();
    private final Map<ChunkRef, Set<PlacedBoard>> byChunk = new HashMap<>();

    public BoardManager(JavaPlugin plugin) {
        this.plugin = plugin;
        this.boardsKey = new NamespacedKey(plugin, "boards");
    }

    // ------------------------------------------------------------------
    // Recipes
    // ------------------------------------------------------------------

    /** Reads the "type: board" entries from recipes.yml. Call after Items.load(). */
    public void load() {
        recipes.clear();

        if (fallbackBoardItem() == null) {
            plugin.getLogger().warning("items.yml has no cutting board item (an item tagged '" + BOARD_TAG
                    + "', or one called '" + BOARD_ID + "'); cutting boards won't work until you add one.");
        }

        ConfigurationSection root = Configs.load(plugin, "recipes.yml").getConfigurationSection("recipes");
        if (root == null) return;

        for (String id : root.getKeys(false)) {
            ConfigurationSection s = root.getConfigurationSection(id);
            if (s == null || !"board".equalsIgnoreCase(s.getString("type"))) continue;

            String input = s.getString("input");
            String tool = s.getString("tool", DEFAULT_TOOL);
            if (input == null || input.startsWith("#")) {
                plugin.getLogger().warning("recipes.yml: board recipe '" + id + "' needs one 'input' item (tags are not allowed here).");
                continue;
            }
            String bad = Ingredients.firstInvalid(List.of(input, tool));
            if (bad != null) {
                plugin.getLogger().warning("recipes.yml: board recipe '" + id + "' has an unknown input or tool '" + bad + "'.");
                continue;
            }

            List<Output> outputs = readOutputs(id, s);
            if (outputs == null) continue;

            for (BoardRecipe other : recipes.values()) {
                if (other.input().equals(input)) {
                    plugin.getLogger().warning("recipes.yml: board recipes '" + other.id() + "' and '" + id
                            + "' both use '" + input + "' as input; only the first is used.");
                }
            }

            int cuts = Math.max(1, Math.min(MAX_CUTS, s.getInt("cuts", 3)));
            recipes.put(id, new BoardRecipe(id, input, tool, cuts, List.copyOf(outputs)));
        }
        plugin.getLogger().info("Loaded " + recipes.size() + " cutting board recipes.");
    }

    /**
     * Either the short form   result: x / amount: n
     * or a list               results: [ {item, min, max, chance}, ... ]   (for by-products like seeds or scraps).
     */
    private List<Output> readOutputs(String id, ConfigurationSection s) {
        List<Output> out = new ArrayList<>();
        String result = s.getString("result");
        if (result != null) {
            int amount = Math.max(1, Math.min(64, s.getInt("amount", 1)));
            out.add(new Output(result, amount, amount, 1.0));
        }
        for (Map<?, ?> raw : s.getMapList("results")) {
            Object item = raw.get("item");
            if (item == null) continue;
            int min = (int) num(raw, "min", 1);
            int max = (int) num(raw, "max", min);
            double chance = Math.max(0, Math.min(1, num(raw, "chance", 1.0)));
            out.add(new Output(item.toString(), Math.max(0, min), Math.max(min, max), chance));
        }

        if (out.isEmpty()) {
            plugin.getLogger().warning("recipes.yml: board recipe '" + id + "' needs a 'result' or a 'results' list.");
            return null;
        }
        for (Output o : out) {
            if (o.item().startsWith("#") || Ingredients.stackOf(o.item()) == null) {
                plugin.getLogger().warning("recipes.yml: board recipe '" + id + "' has an unknown result '" + o.item() + "'.");
                return null;
            }
        }
        return out;
    }

    private static double num(Map<?, ?> map, String key, double fallback) {
        return map.get(key) instanceof Number n ? n.doubleValue() : fallback;
    }

    /** The recipe that cuts this ingredient, or null. */
    public BoardRecipe recipeFor(String key) {
        for (BoardRecipe r : recipes.values()) {
            if (r.input().equals(key)) return r;
        }
        return null;
    }

    /** Any item tagged cutting_board, plus the original cutting_board item. */
    public boolean isBoardItem(String id) {
        if (id == null || !Items.exists(id)) return false;
        return BOARD_ID.equals(id) || Items.idsWithTag(BOARD_TAG).contains(id);
    }

    /**
     * The board item to use for a saved board whose own item was removed from items.yml:
     * cutting_board if it exists, otherwise the first tagged board. Null if there are no boards at all.
     */
    private String fallbackBoardItem() {
        if (Items.exists(BOARD_ID)) return BOARD_ID;
        for (String id : Items.idsWithTag(BOARD_TAG)) if (Items.exists(id)) return id;
        return null;
    }

    /** Could this item be used as a cutting tool in any board recipe? Used to decide what a left-click means. */
    public boolean isAnyTool(String key) {
        for (BoardRecipe r : recipes.values()) {
            if (Ingredients.tokenMatches(r.tool(), key)) return true;
        }
        return false;
    }

    // ------------------------------------------------------------------
    // Lookups
    // ------------------------------------------------------------------

    public boolean isBoard(Block b) { return boards.containsKey(b); }

    public PlacedBoard byHitbox(UUID id) { return byHitbox.get(id); }

    public BoardRecipe recipeOf(PlacedBoard b) { return b.recipeId == null ? null : recipes.get(b.recipeId); }

    /** One line describing the board, for the action bar. */
    public String status(PlacedBoard b) {
        BoardRecipe r = recipeOf(b);
        if (b.contents == null || r == null) return "An empty cutting board. Put something on it to cut.";
        return Ingredients.pretty(b.contents) + ": " + b.cutsDone + "/" + r.cuts() + " cuts. Use a "
                + Ingredients.pretty(r.tool()) + ".";
    }

    // ------------------------------------------------------------------
    // Placing, using, picking up
    // ------------------------------------------------------------------

    /** Places a board made from this board item (check isBoardItem first). */
    public PlacedBoard place(Block target, float yaw, String itemId) {
        PlacedBoard board = spawn(target, yaw, itemId, null, null, 0);
        save(target.getChunk());
        return board;
    }

    /** Lays one ingredient on an empty board. Returns false if it can't be cut or the board is in use. */
    public boolean putOn(PlacedBoard b, String key) {
        if (b.contents != null) return false;
        BoardRecipe r = recipeFor(key);
        if (r == null) return false;

        b.contents = key;
        b.recipeId = r.id();
        b.cutsDone = 0;
        showFood(b, false);
        save(b.block.getChunk());
        return true;
    }

    /** Takes the (uncut or partly cut) ingredient back off the board, or null if it is empty. */
    public ItemStack takeOff(PlacedBoard b) {
        if (b.contents == null) return null;
        ItemStack item = Ingredients.stackOf(b.contents);
        clear(b);
        save(b.block.getChunk());
        return item;
    }

    /**
     * One chop with the tool the player is holding. On the last chop the results are dropped on top
     * of the board and returned in the result list (so the caller can e.g. count stats).
     */
    public ChopResult chop(PlacedBoard b, String toolKey, List<ItemStack> results) {
        BoardRecipe r = recipeOf(b);
        if (b.contents == null || r == null) return ChopResult.NOTHING;
        if (toolKey == null || !Ingredients.tokenMatches(r.tool(), toolKey)) return ChopResult.WRONG_TOOL;

        b.cutsDone++;
        Location top = top(b);
        ItemStack look = Ingredients.stackOf(b.contents);
        World w = b.block.getWorld();
        if (look != null) w.spawnParticle(Particle.ITEM, top, 6, 0.08, 0.02, 0.08, 0.06, look);

        if (b.cutsDone < r.cuts()) {
            w.playSound(top, Sound.BLOCK_WOOD_HIT, 0.7f, 1.4f + ThreadLocalRandom.current().nextFloat() * 0.3f);
            squash(b, r);
            save(b.block.getChunk());
            return ChopResult.CHOPPED;
        }

        // Last chop: hand out the results
        w.playSound(top, Sound.ENTITY_SHEEP_SHEAR, 0.8f, 1.2f);
        for (Output o : r.outputs()) {
            if (o.chance() < 1 && ThreadLocalRandom.current().nextDouble() >= o.chance()) continue;
            int amount = o.min() + (o.max() > o.min() ? ThreadLocalRandom.current().nextInt(o.max() - o.min() + 1) : 0);
            ItemStack proto = Ingredients.stackOf(o.item());
            if (amount <= 0 || proto == null) continue;
            proto.setAmount(amount);
            results.add(proto);
        }
        clear(b);
        save(b.block.getChunk());
        return ChopResult.FINISHED;
    }

    /** Removes the board and returns the board item plus whatever was lying on it. */
    public List<ItemStack> pickUp(PlacedBoard b) {
        List<ItemStack> out = new ArrayList<>();
        if (Items.exists(b.itemId)) out.add(Items.get(b.itemId, 1));     // the same wood it was placed as
        if (b.contents != null) {
            ItemStack s = Ingredients.stackOf(b.contents);
            if (s != null) out.add(s);
        }
        remove(b);
        return out;
    }

    private void clear(PlacedBoard b) {
        b.contents = null;
        b.recipeId = null;
        b.cutsDone = 0;
        if (b.food != null) {
            b.food.remove();
            b.food = null;
        }
    }

    // ------------------------------------------------------------------
    // Ticking (once per second): only checks the board still has something to stand on
    // ------------------------------------------------------------------

    public void tick() {
        List<PlacedBoard> broken = null;
        for (PlacedBoard b : boards.values()) {
            if (!b.block.getRelative(BlockFace.DOWN).getType().isSolid() || !b.block.getType().isAir()) {
                if (broken == null) broken = new ArrayList<>();
                broken.add(b);
            }
        }
        if (broken == null) return;
        for (PlacedBoard b : broken) {
            Location loc = b.block.getLocation().add(0.5, 0.2, 0.5);
            for (ItemStack item : pickUp(b)) loc.getWorld().dropItemNaturally(loc, item);
        }
    }

    // ------------------------------------------------------------------
    // Persistence (chunk PDC; entities are only a view)
    // ------------------------------------------------------------------

    public void loadChunk(Chunk chunk) {
        // With no board item at all, leave the saved boards untouched until one is added back
        String fallback = fallbackBoardItem();
        if (byChunk.containsKey(ChunkRef.of(chunk)) || fallback == null) return;
        List<String> saved = chunk.getPersistentDataContainer().get(boardsKey, PersistentDataType.LIST.strings());
        if (saved == null) return;

        for (String line : saved) {
            try {
                String[] p = line.split(";", -1);      // x;y;z;yaw;contents;cutsDone;itemId
                Block block = chunk.getWorld().getBlockAt(
                        Integer.parseInt(p[0]), Integer.parseInt(p[1]), Integer.parseInt(p[2]));
                float yaw = Float.parseFloat(p[3]);
                String contents = "-".equals(p[4]) ? null : p[4];
                int cuts = Integer.parseInt(p[5]);
                // Boards saved before wood types have no item id: they were all cutting_board.
                // A board whose item was removed from items.yml becomes the fallback board.
                String itemId = p.length > 6 ? p[6] : BOARD_ID;
                if (!isBoardItem(itemId)) itemId = fallback;

                String recipeId = null;
                if (contents != null) {
                    BoardRecipe r = recipeFor(contents);
                    if (r != null) {
                        recipeId = r.id();
                        cuts = Math.min(cuts, r.cuts() - 1);      // recipe may have been changed to fewer cuts
                    } else if (Ingredients.stackOf(contents) == null) {
                        contents = null;                          // item no longer exists at all
                    }
                    // An item whose recipe was removed stays on the board, so it can still be taken back.
                }
                spawn(block, yaw, itemId, contents, recipeId, contents == null ? 0 : Math.max(0, cuts));
            } catch (RuntimeException ex) {
                plugin.getLogger().warning("Skipping bad cutting board entry: " + line);
            }
        }
    }

    /** Forget this chunk's boards in memory; their entities are non-persistent. Data was saved on every change. */
    public void unloadChunk(Chunk chunk) {
        Set<PlacedBoard> set = byChunk.remove(ChunkRef.of(chunk));
        if (set == null) return;
        for (PlacedBoard b : set) {
            boards.remove(b.block);
            byHitbox.remove(b.hitbox.getUniqueId());
        }
    }

    private void save(Chunk chunk) {
        PersistentDataContainer pdc = chunk.getPersistentDataContainer();
        Set<PlacedBoard> set = byChunk.get(ChunkRef.of(chunk));
        if (set == null || set.isEmpty()) {
            pdc.remove(boardsKey);
            return;
        }
        List<String> lines = new ArrayList<>();
        for (PlacedBoard b : set) {
            lines.add(b.block.getX() + ";" + b.block.getY() + ";" + b.block.getZ() + ";" + b.yaw + ";"
                    + (b.contents == null ? "-" : b.contents) + ";" + b.cutsDone + ";" + b.itemId);
        }
        pdc.set(boardsKey, PersistentDataType.LIST.strings(), lines);
    }

    // ------------------------------------------------------------------
    // Entities
    // ------------------------------------------------------------------

    private Location top(PlacedBoard b) {
        return b.block.getLocation().add(0.5, BOARD_TOP + 0.02, 0.5);
    }

    /** The ingredient's size for the number of chops done so far. */
    private static float foodScale(PlacedBoard b, BoardRecipe r) {
        float progress = r == null ? 0f : (float) b.cutsDone / r.cuts();
        return FOOD_SCALE * (1f - SHRINK_TOTAL * progress);
    }

    /** Lying flat: rotate the item -90 degrees around X so its face points up. */
    private static Transformation foodTransform(float scale, float squashY) {
        return new Transformation(new Vector3f(),
                new AxisAngle4f((float) -Math.PI / 2, 1, 0, 0),
                new Vector3f(scale, scale, scale * squashY),
                new AxisAngle4f());
    }

    private void showFood(PlacedBoard b, boolean animate) {
        ItemStack look = b.contents == null ? null : Ingredients.stackOf(b.contents);
        if (look == null) return;
        float scale = foodScale(b, recipeOf(b));

        if (b.food == null || !b.food.isValid()) {
            Location loc = top(b);
            loc.setYaw(b.yaw);
            b.food = b.block.getWorld().spawn(loc, ItemDisplay.class, d -> {
                d.setItemStack(look);
                d.setItemDisplayTransform(ItemDisplay.ItemDisplayTransform.FIXED);
                d.setTransformation(foodTransform(scale, 1f));
                d.setPersistent(false);
            });
        } else {
            b.food.setItemStack(look);
            b.food.setInterpolationDelay(0);
            b.food.setInterpolationDuration(animate ? CHOP_ANIM_TICKS : 0);
            b.food.setTransformation(foodTransform(scale, 1f));
        }
    }

    /** A small press-down when the knife hits, then the ingredient settles a bit smaller than before. */
    private void squash(PlacedBoard b, BoardRecipe r) {
        if (b.food == null || !b.food.isValid()) {
            showFood(b, false);
            return;
        }
        float scale = foodScale(b, r);
        b.food.setInterpolationDelay(0);
        b.food.setInterpolationDuration(CHOP_ANIM_TICKS);
        b.food.setTransformation(foodTransform(scale * 1.08f, 0.6f));
        ItemDisplay food = b.food;
        plugin.getServer().getScheduler().runTaskLater(plugin, () -> {
            if (!food.isValid()) return;
            food.setInterpolationDelay(0);
            food.setInterpolationDuration(CHOP_ANIM_TICKS);
            food.setTransformation(foodTransform(scale, 1f));
        }, CHOP_ANIM_TICKS);
    }

    private PlacedBoard spawn(Block block, float yaw, String itemId, String contents, String recipeId, int cutsDone) {
        World w = block.getWorld();
        Location base = block.getLocation().add(0.5, 0, 0.5);
        Location displayLoc = base.clone().add(0, BOARD_SCALE / 2, 0);   // model is centred, so lift it by half its height
        displayLoc.setYaw(yaw);

        ItemDisplay display = w.spawn(displayLoc, ItemDisplay.class, d -> {
            d.setItemStack(Items.get(itemId, 1));
            d.setItemDisplayTransform(ItemDisplay.ItemDisplayTransform.NONE);
            d.setTransformation(new Transformation(new Vector3f(), new AxisAngle4f(),
                    new Vector3f(BOARD_SCALE), new AxisAngle4f()));
            d.setPersistent(false);
        });
        Interaction hitbox = w.spawn(base, Interaction.class, i -> {
            i.setInteractionWidth(0.8f);
            i.setInteractionHeight(0.25f);          // low and wide, easy to click, but leaves room to see over it
            i.setResponsive(true);
            i.setPersistent(false);
        });

        PlacedBoard board = new PlacedBoard(block, display, hitbox, yaw, itemId);
        board.contents = contents;
        board.recipeId = recipeId;
        board.cutsDone = cutsDone;
        boards.put(block, board);
        byHitbox.put(hitbox.getUniqueId(), board);
        byChunk.computeIfAbsent(ChunkRef.of(block), k -> new HashSet<>()).add(board);
        showFood(board, false);
        return board;
    }

    private void remove(PlacedBoard b) {
        b.display.remove();
        b.hitbox.remove();
        if (b.food != null) b.food.remove();
        boards.remove(b.block);
        byHitbox.remove(b.hitbox.getUniqueId());

        ChunkRef ref = ChunkRef.of(b.block);
        Set<PlacedBoard> set = byChunk.get(ref);
        if (set != null) {
            set.remove(b);
            if (set.isEmpty()) byChunk.remove(ref);
        }
        save(b.block.getChunk());
    }

    /** On shutdown or reload: discard entities but keep the saved data. */
    public void removeAll() {
        for (PlacedBoard b : boards.values()) {
            b.display.remove();
            b.hitbox.remove();
            if (b.food != null) b.food.remove();
        }
        boards.clear();
        byHitbox.clear();
        byChunk.clear();
    }
}
