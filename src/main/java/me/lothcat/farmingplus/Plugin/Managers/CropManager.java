package me.lothcat.farmingplus.Plugin.Managers;

import me.lothcat.farmingplus.Plugin.Configs;
import me.lothcat.farmingplus.Plugin.Items;
import me.lothcat.farmingplus.Plugin.Visuals.CropVisuals;
import org.bukkit.Bukkit;
import org.bukkit.Chunk;
import org.bukkit.Location;
import org.bukkit.Material;
import org.bukkit.NamespacedKey;
import org.bukkit.Particle;
import org.bukkit.Tag;
import org.bukkit.World;
import org.bukkit.block.Biome;
import org.bukkit.block.Block;
import org.bukkit.block.BlockFace;
import org.bukkit.configuration.ConfigurationSection;
import org.bukkit.entity.Interaction;
import org.bukkit.entity.ItemDisplay;
import org.bukkit.persistence.PersistentDataContainer;
import org.bukkit.persistence.PersistentDataType;
import org.bukkit.plugin.java.JavaPlugin;

import java.util.*;
import java.util.concurrent.ThreadLocalRandom;

public final class CropManager {

    // ------------------------------------------------------------------
    // Data types
    // ------------------------------------------------------------------

    private static final long SOIL_CHECK_MS = 10_000L;

    public record DropEntry(String item, int min, int max, double chance) {}

    public record WildSource(Set<Material> blocks, Set<String> biomes, DropEntry drop) {}
    private Set<Material> wildBlocks = EnumSet.noneOf(Material.class);
    private Set<Material> allSoils = EnumSet.noneOf(Material.class);

    public record CropType(String id, String seedId, int maxStage, long stageMillis,
                           Map<String, Double> biomeRates, double defaultRate,
                           List<DropEntry> ripeDrops, List<DropEntry> unripeDrops,
                           Set<Material> soils) {

        public double rateIn(Biome biome) {
            return biomeRates.getOrDefault(biome.getKey().toString(), defaultRate);
        }

        public boolean canGrowOn(Material material) { return soils.contains(material); }
    }

    /** Works out when this crop's stage will next change. Call whenever plantedAt or stage changes. */
    private void scheduleNext(PlacedCrop c) {
        if (c.stage >= c.type.maxStage() || c.rate <= 0) {
            c.nextStageAt = Long.MAX_VALUE;           // ripe, or can't grow: nothing to schedule
            return;
        }
        double needed = (c.stage + 1) * (double) c.type.stageMillis() / c.rate;   // ms since planting
        c.nextStageAt = c.plantedAt + (long) Math.ceil(needed);
    }

    public static final class PlacedCrop {

        public final CropType type;
        public final Block block;
        final ItemDisplay display;
        final Interaction hitbox;
        final CropVisuals.Look look;
        final double rate;
        long plantedAt;
        public int stage;
        long nextStageAt;
        long nextSoilCheckAt;

        PlacedCrop(CropType type, Block block, ItemDisplay display, Interaction hitbox,
                   CropVisuals.Look look, double rate, long plantedAt, int stage) {
            this.type = type;
            this.block = block;
            this.display = display;
            this.hitbox = hitbox;
            this.look = look;
            this.rate = rate;
            this.plantedAt = plantedAt;
            this.stage = stage;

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

    // ------------------------------------------------------------------
    // State
    // ------------------------------------------------------------------

    private final JavaPlugin plugin;
    private final NamespacedKey cropsKey;

    private final Map<String, CropType> typesById = new LinkedHashMap<>();
    private final Map<String, CropType> typesBySeed = new HashMap<>();
    private final List<WildSource> wildSources = new ArrayList<>();

    private final Map<Block, PlacedCrop> crops = new HashMap<>();
    private final Map<UUID, PlacedCrop> byHitbox = new HashMap<>();
    private final Map<ChunkRef, Set<PlacedCrop>> byChunk = new HashMap<>();
    private final Map<ChunkRef, Chunk> dirty = new HashMap<>();

    private final Map<ChunkRef, ArrayDeque<Pending>> pending = new LinkedHashMap<>();

    private record Pending(CropType type, Block block, long plantedAt) {}
    private static final long SPAWN_BUDGET_NANOS = 2_000_000L;


    public CropManager(JavaPlugin plugin) {
        this.plugin = plugin;
        this.cropsKey = new NamespacedKey(plugin, "crops");
    }

    // ------------------------------------------------------------------
    // Lookups
    // ------------------------------------------------------------------

    public CropType typeForSeed(String seedId) { return typesBySeed.get(seedId); }

    public boolean isCrop(Block b) { return crops.containsKey(b); }

    public PlacedCrop byHitbox(UUID id) { return byHitbox.get(id); }

    public List<CropType> types() { return new ArrayList<>(typesById.values()); }

    private int stageFor(CropType t, long plantedAt, double rate) {
        double elapsed = Math.max(0, System.currentTimeMillis() - plantedAt);
        return (int) Math.min(t.maxStage(), elapsed * rate / t.stageMillis());
    }

    // ------------------------------------------------------------------
    // Config loading
    // ------------------------------------------------------------------

    private void register(CropType t) {
        typesById.put(t.id(), t);
        typesBySeed.put(t.seedId(), t);
    }

    public void load() {
        typesById.clear();
        typesBySeed.clear();
        wildSources.clear();
        wildBlocks = EnumSet.noneOf(Material.class);
        allSoils = EnumSet.noneOf(Material.class);
        typesById.clear();
        typesBySeed.clear();
        wildSources.clear();

        ConfigurationSection root = Configs.load(plugin, "crops.yml").getConfigurationSection("crops");
        if (root == null) {
            plugin.getLogger().warning("crops.yml has no 'crops' section.");
            return;
        }

        for (String id : root.getKeys(false)) {
            ConfigurationSection s = root.getConfigurationSection(id);
            if (s == null) continue;

            // --- required items ---
            String seed = s.getString("seed");
            int stages = Math.max(1, s.getInt("stages", 2));

            List<String> missing = new ArrayList<>();
            if (!Items.exists(seed)) missing.add(String.valueOf(seed));
            for (int i = 0; i <= stages; i++) {
                if (!Items.exists(id + "_stage" + i)) missing.add(id + "_stage" + i);
            }
            if (!missing.isEmpty()) {
                plugin.getLogger().warning("crops.yml: '" + id + "' skipped, missing items: " + missing);
                continue;
            }

            // --- biome growth rates ---
            Map<String, Double> biomes = new HashMap<>();
            ConfigurationSection b = s.getConfigurationSection("biomes");
            if (b != null) for (String key : b.getKeys(false)) biomes.put(key, b.getDouble(key));

            long stageMillis = Math.max(1000L, (long) (s.getDouble("stage-seconds", 60) * 1000));

            // --- drop tables ---
            List<DropEntry> ripe = parseDrops(s, "ripe-drops", id);
            String legacy = s.getString("drop");                       // old single-drop format still works
            if (ripe.isEmpty() && Items.exists(legacy)) {
                ripe = List.of(new DropEntry(legacy, Math.max(1, s.getInt("drop-min", 1)),
                        Math.max(1, s.getInt("drop-max", 3)), 1.0));
            }
            List<DropEntry> unripe = s.contains("unripe-drops")
                    ? parseDrops(s, "unripe-drops", id)
                    : List.of(new DropEntry(seed, 1, 1, 1.0));

            // --- soils ---
            Set<Material> soils = parseSoils(id, s.getStringList("soil"));
            if (soils.isEmpty()) {
                if (s.contains("soil")) {
                    plugin.getLogger().warning("crops.yml: '" + id + "' has no valid soil, using FARMLAND.");
                }
                soils.add(Material.FARMLAND);
            }

            register(new CropType(id, seed, stages, stageMillis, biomes,
                    s.getDouble("default-rate", 1.0), ripe, unripe, soils));
            loadWildSeeds(id, seed, s.getConfigurationSection("wild-seeds"));
        }
        Set<Material> all = EnumSet.noneOf(Material.class);
        for (WildSource w : wildSources) all.addAll(w.blocks());
        wildBlocks = all;
        Set<Material> soilUnion = EnumSet.noneOf(Material.class);
        for (CropType t : typesById.values()) soilUnion.addAll(t.soils());
        allSoils = soilUnion;

        plugin.getLogger().info("Loaded " + typesById.size() + " crops.");
    }

    /** True if some crop can grow on this block type. Allocation-free pre-check. */
    public boolean isSoil(Material material) { return allSoils.contains(material); }

    /** True if any crop is currently loaded anywhere. */
    public boolean hasCrops() { return !crops.isEmpty(); }

    private List<DropEntry> parseDrops(ConfigurationSection s, String key, String cropId) {
        List<DropEntry> out = new ArrayList<>();
        for (Map<?, ?> raw : s.getMapList(key)) {
            String item = String.valueOf(raw.get("item"));
            if (!Items.exists(item)) {
                plugin.getLogger().warning("crops.yml: '" + cropId + "' " + key
                        + " has unknown item '" + item + "', skipping.");
                continue;
            }
            int min = Math.max(0, (int) num(raw, "min", 1));
            int max = Math.min(64, Math.max(min, (int) num(raw, "max", min)));
            double chance = Math.max(0, Math.min(1, num(raw, "chance", 1.0)));
            out.add(new DropEntry(item, min, max, chance));
        }
        return out;
    }

    private void loadWildSeeds(String cropId, String seed, ConfigurationSection w) {
        if (w == null) return;

        Set<Material> blocks = new HashSet<>();
        for (String name : w.getStringList("from")) {
            Material m = Material.matchMaterial(name);
            if (m != null) blocks.add(m);
            else plugin.getLogger().warning("crops.yml: '" + cropId + "' wild-seeds has unknown block '" + name + "'.");
        }
        if (blocks.isEmpty()) return;

        Set<String> biomes = new HashSet<>();
        for (String b : w.getStringList("biomes")) biomes.add(b.contains(":") ? b : "minecraft:" + b);

        int min = Math.max(1, w.getInt("min", 1));
        int max = Math.min(64, Math.max(min, w.getInt("max", min)));
        double chance = Math.max(0, Math.min(1, w.getDouble("chance", 0.05)));
        wildSources.add(new WildSource(blocks, biomes, new DropEntry(seed, min, max, chance)));
    }

    private Set<Material> parseSoils(String cropId, List<String> names) {
        Set<Material> out = EnumSet.noneOf(Material.class);
        for (String name : names) {
            if (name.startsWith("#")) {                                   // block tag
                NamespacedKey key = NamespacedKey.fromString(name.substring(1).toLowerCase(Locale.ROOT));
                Tag<Material> tag = key == null ? null : Bukkit.getTag(Tag.REGISTRY_BLOCKS, key, Material.class);
                if (tag != null) out.addAll(tag.getValues());
                else plugin.getLogger().warning("crops.yml: '" + cropId + "' has unknown soil tag '" + name + "'.");
            } else {
                Material m = Material.matchMaterial(name);
                if (m != null && m.isBlock()) out.add(m);
                else plugin.getLogger().warning("crops.yml: '" + cropId + "' has unknown soil '" + name + "'.");
            }
        }
        return out;
    }

    private static double num(Map<?, ?> map, String key, double fallback) {
        return map.get(key) instanceof Number n ? n.doubleValue() : fallback;
    }

    // ------------------------------------------------------------------
    // Planting, harvesting, breaking
    // ------------------------------------------------------------------

    public void plant(Block block, CropType type) {
        PlacedCrop crop = spawnCrop(block, type, System.currentTimeMillis());
        save(block.getChunk());

        CropVisuals.setScale(crop.display, 0.01f, false);              // start tiny
        plugin.getServer().getScheduler().runTask(plugin, () -> {      // next tick: grow to size
            if (crop.display.isValid()) showStage(crop, true);
        });
    }

    /** Harvests a ripe crop and regrows it. Returns false if it wasn't ripe yet. */
    public boolean harvest(PlacedCrop c) {
        if (c.stage < c.type.maxStage()) return false;
        dropTable(c.block.getLocation().add(0.5, 0.5, 0.5), c.type.ripeDrops());
        c.plantedAt = System.currentTimeMillis();
        c.stage = 0;
        showStage(c, false);
        scheduleNext(c);
        save(c.block.getChunk());
        return true;
    }

    /** Breaks a crop like vanilla would: optionally rolls its drop table. */
    public void breakAt(Block b, boolean drop) {
        PlacedCrop c = crops.get(b);
        if (c == null) return;
        if (drop) {
            boolean ripe = c.stage >= c.type.maxStage();
            dropTable(b.getLocation().add(0.5, 0.5, 0.5), ripe ? c.type.ripeDrops() : c.type.unripeDrops());
        }
        removeCrop(c);
    }

    /** Removes a crop silently (no drops) if one exists at this block. */
    public void removeAt(Block b) {
        PlacedCrop c = crops.get(b);
        if (c != null) removeCrop(c);
    }

    /** Advances one growth stage. Returns false if already fully grown or unable to grow. */
    public boolean fertilize(PlacedCrop c) {
        if (c.stage >= c.type.maxStage() || c.rate <= 0) return false;
        c.plantedAt -= (long) Math.ceil(c.type.stageMillis() / c.rate);   // exactly one stage of growth
        c.stage = stageFor(c.type, c.plantedAt, c.rate);
        scheduleNext(c);
        showStage(c, true);
        c.block.getWorld().spawnParticle(Particle.HAPPY_VILLAGER,
                c.block.getLocation().add(0.5, 0.5, 0.5), 8, 0.3, 0.3, 0.3);
        save(c.block.getChunk());
        return true;
    }

    // ------------------------------------------------------------------
    // Drops
    // ------------------------------------------------------------------

    /** Rolls every entry independently: chance first, then a random amount between min and max. */
    private void dropTable(Location loc, List<DropEntry> table) {
        ThreadLocalRandom rng = ThreadLocalRandom.current();
        for (DropEntry d : table) {
            if (d.chance() < 1.0 && rng.nextDouble() >= d.chance()) continue;
            int amount = d.min() >= d.max() ? d.min() : rng.nextInt(d.min(), d.max() + 1);
            if (amount > 0) loc.getWorld().dropItemNaturally(loc, Items.get(d.item(), amount));
        }
    }

    /** Called when a player breaks a block: may drop wild seeds. */
    public void rollWildDrops(Block block) {
        if (!wildBlocks.contains(block.getType())) return;   // almost every break stops here
        String biome = block.getBiome().getKey().toString();
        Location loc = block.getLocation().add(0.5, 0.5, 0.5);
        for (WildSource w : wildSources) {
            if (!w.blocks().contains(block.getType())) continue;
            if (!w.biomes().isEmpty() && !w.biomes().contains(biome)) continue;
            dropTable(loc, List.of(w.drop()));
        }
    }

    // ------------------------------------------------------------------
    // Growth tick (called once per second)
    // ------------------------------------------------------------------

    public void tick() {
        long now = System.currentTimeMillis();
        List<PlacedCrop> dead = null;

        for (PlacedCrop c : crops.values()) {
            // Soil safety net, checked every few seconds per crop rather than every tick
            if (now >= c.nextSoilCheckAt) {
                c.nextSoilCheckAt = now + SOIL_CHECK_MS;
                if (!c.type.canGrowOn(c.block.getRelative(BlockFace.DOWN).getType())) {
                    if (dead == null) dead = new ArrayList<>();
                    dead.add(c);
                    continue;
                }
            }

            if (now < c.nextStageAt) continue;        // nothing to do yet: the common case

            int stage = stageFor(c.type, c.plantedAt, c.rate);
            if (stage != c.stage) {
                c.stage = stage;
                showStage(c, true);
            }
            scheduleNext(c);
        }

        if (dead != null) dead.forEach(this::removeCrop);
    }

    // ------------------------------------------------------------------
    // Persistence (chunk PDC is the source of truth; entities are just a view)
    // ------------------------------------------------------------------

    /** Respawn this chunk's saved crops. Safe to call twice for the same chunk. */
    public void loadChunk(Chunk chunk) {
        ChunkRef ref = ChunkRef.of(chunk);
        if (byChunk.containsKey(ref) || pending.containsKey(ref)) return;
        List<String> saved = chunk.getPersistentDataContainer()
                .get(cropsKey, PersistentDataType.LIST.strings());
        if (saved == null) return;

        ArrayDeque<Pending> queue = new ArrayDeque<>();
        for (String line : saved) {
            try {
                String[] p = line.split(";");           // type;x;y;z;plantedAt
                CropType type = typesById.get(p[0]);
                if (type == null) continue;
                Block block = chunk.getWorld().getBlockAt(
                        Integer.parseInt(p[1]), Integer.parseInt(p[2]), Integer.parseInt(p[3]));
                queue.add(new Pending(type, block, Long.parseLong(p[4])));
            } catch (RuntimeException ex) {
                plugin.getLogger().warning("Skipping bad crop entry: " + line);
            }
        }
        if (!queue.isEmpty()) pending.put(ref, queue);
    }

    /** Spawns queued crops, staying within a small time budget per tick. */
    public void drainPending() {
        if (pending.isEmpty()) return;
        long deadline = System.nanoTime() + SPAWN_BUDGET_NANOS;

        Iterator<Map.Entry<ChunkRef, ArrayDeque<Pending>>> it = pending.entrySet().iterator();
        while (it.hasNext()) {
            ArrayDeque<Pending> queue = it.next().getValue();
            while (!queue.isEmpty()) {
                Pending p = queue.pollFirst();
                Block b = p.block();
                boolean chunkLoaded = b.getWorld().isChunkLoaded(b.getX() >> 4, b.getZ() >> 4);
                if (chunkLoaded && !crops.containsKey(b)) spawnCrop(b, p.type(), p.plantedAt());
                if (System.nanoTime() >= deadline) return;      // resume next tick
            }
            it.remove();
        }
    }

    /** Forget this chunk's crops in memory. The entities are non-persistent, so the game discards them. */
    public void unloadChunk(Chunk chunk) {
        flushChunk(chunk);                                   // writes pending changes first
        pending.remove(ChunkRef.of(chunk));                  // new: drop crops still waiting to spawn
        Set<PlacedCrop> set = byChunk.remove(ChunkRef.of(chunk));
        if (set == null) return;
        for (PlacedCrop c : set) {
            crops.remove(c.block);
            byHitbox.remove(c.hitbox.getUniqueId());
        }
    }

    /** Marks the chunk's crop list as changed. It's written by flush() shortly after. */
    private void save(Chunk chunk) {
        dirty.put(ChunkRef.of(chunk), chunk);
    }

    /** Writes every changed chunk. Called every few seconds, and on shutdown or reload. */
    public void flush() {
        if (dirty.isEmpty()) return;
        for (Chunk c : dirty.values()) {
            if (c.isLoaded()) write(c);
        }
        dirty.clear();
    }

    /** Writes one chunk right now if it has pending changes. Used just before it unloads. */
    public void flushChunk(Chunk chunk) {
        if (dirty.remove(ChunkRef.of(chunk)) != null) write(chunk);
    }

    private void write(Chunk chunk) {
        ChunkRef ref = ChunkRef.of(chunk);
        PersistentDataContainer pdc = chunk.getPersistentDataContainer();
        Set<PlacedCrop> set = byChunk.get(ref);
        ArrayDeque<Pending> queued = pending.get(ref);

        boolean noSpawned = set == null || set.isEmpty();
        boolean noQueued = queued == null || queued.isEmpty();
        if (noSpawned && noQueued) {
            pdc.remove(cropsKey);
            return;
        }

        List<String> lines = new ArrayList<>();
        if (set != null) {
            for (PlacedCrop c : set) lines.add(lineOf(c.type.id(), c.block, c.plantedAt));
        }
        if (queued != null) {
            for (Pending p : queued) lines.add(lineOf(p.type().id(), p.block(), p.plantedAt()));
        }
        pdc.set(cropsKey, PersistentDataType.LIST.strings(), lines);
    }

    private static String lineOf(String typeId, Block b, long plantedAt) {
        return typeId + ";" + b.getX() + ";" + b.getY() + ";" + b.getZ() + ";" + plantedAt;
    }

    // ------------------------------------------------------------------
    // Entities and visuals
    // ------------------------------------------------------------------

    private PlacedCrop spawnCrop(Block block, CropType type, long plantedAt) {
        double rate = type.rateIn(block.getBiome());
        int stage = stageFor(type, plantedAt, rate);
        CropVisuals.Look look = CropVisuals.lookFor(block);
        float scale = CropVisuals.scaleFor(type, stage, look);

        World w = block.getWorld();
        Location base = block.getLocation().add(0.5, 0, 0.5);

        Location displayLoc = base.clone().add(look.dx(), CropVisuals.HALF_HEIGHT, look.dz());
        displayLoc.setYaw(look.yaw());

        ItemDisplay display = w.spawn(displayLoc, ItemDisplay.class, d -> {
            d.setItemStack(Items.get(type.id() + "_stage" + stage, 1));
            d.setItemDisplayTransform(ItemDisplay.ItemDisplayTransform.NONE);
            d.setTransformation(CropVisuals.transform(scale));
            d.setPersistent(false);
        });
        Interaction hitbox = w.spawn(base, Interaction.class, i -> {
            i.setInteractionWidth(0.8f);
            i.setInteractionHeight(0.8f);
            i.setResponsive(true);
            i.setPersistent(false);
        });

        PlacedCrop crop = new PlacedCrop(type, block, display, hitbox, look, rate, plantedAt, stage);
        crop.nextSoilCheckAt = System.currentTimeMillis()
                + ThreadLocalRandom.current().nextLong(SOIL_CHECK_MS);   // staggered so checks spread out
        scheduleNext(crop);
        crops.put(block, crop);
        byHitbox.put(hitbox.getUniqueId(), crop);
        byChunk.computeIfAbsent(ChunkRef.of(block), k -> new HashSet<>()).add(crop);
        return crop;
    }

    private void showStage(PlacedCrop c, boolean animate) {
        c.display.setItemStack(Items.get(c.type.id() + "_stage" + c.stage, 1));
        CropVisuals.setScale(c.display, CropVisuals.scaleFor(c.type, c.stage, c.look), animate);
    }

    private void removeCrop(PlacedCrop c) {
        c.display.remove();
        c.hitbox.remove();
        crops.remove(c.block);
        byHitbox.remove(c.hitbox.getUniqueId());

        ChunkRef ref = ChunkRef.of(c.block);
        Set<PlacedCrop> set = byChunk.get(ref);
        if (set != null) {
            set.remove(c);
            if (set.isEmpty()) byChunk.remove(ref);
        }
        save(c.block.getChunk());
    }

    /** On shutdown or reload: discard entities but keep the saved data. */
    public void removeAll() {
        flush();
        pending.clear();
        for (PlacedCrop c : crops.values()) {
            c.display.remove();
            c.hitbox.remove();
        }
        crops.clear();
        byHitbox.clear();
        byChunk.clear();
    }

}
