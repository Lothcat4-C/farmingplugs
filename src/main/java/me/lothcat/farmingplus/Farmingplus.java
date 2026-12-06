package me.lothcat.farmingplus;

import com.mojang.brigadier.Command;
import com.mojang.brigadier.arguments.IntegerArgumentType;
import com.mojang.brigadier.arguments.StringArgumentType;
import com.mojang.brigadier.context.CommandContext;
import io.papermc.paper.command.brigadier.CommandSourceStack;
import io.papermc.paper.command.brigadier.Commands;
import io.papermc.paper.plugin.lifecycle.event.types.LifecycleEvents;
import me.lothcat.farmingplus.Plugin.Items;
import me.lothcat.farmingplus.Plugin.Listeners.*;
import me.lothcat.farmingplus.Plugin.Listeners.Menus.FishIndexMenu;
import me.lothcat.farmingplus.Plugin.Listeners.Menus.StatsMenu;
import me.lothcat.farmingplus.Plugin.Managers.BoardManager;
import me.lothcat.farmingplus.Plugin.Managers.CharmManager;
import me.lothcat.farmingplus.Plugin.Managers.CropManager;
import me.lothcat.farmingplus.Plugin.Managers.FishManager;
import me.lothcat.farmingplus.Plugin.Managers.JarManager;
import me.lothcat.farmingplus.Plugin.Managers.ManagerHelpers.StationRecipes;
import me.lothcat.farmingplus.Plugin.Managers.PoisonManager;
import me.lothcat.farmingplus.Plugin.Managers.PotManager;
import me.lothcat.farmingplus.Plugin.Managers.RackManager;
import me.lothcat.farmingplus.Plugin.Stats.CropStats;
import me.lothcat.farmingplus.Plugin.Stats.FishIndex;
import me.lothcat.farmingplus.Plugin.Visuals.Occupied;
import net.kyori.adventure.text.Component;
import org.bukkit.Chunk;
import org.bukkit.World;
import org.bukkit.command.CommandSender;
import org.bukkit.entity.Player;
import org.bukkit.permissions.Permission;
import org.bukkit.permissions.PermissionDefault;
import org.bukkit.plugin.java.JavaPlugin;


public final class Farmingplus extends JavaPlugin {
    private CropManager crops;
    private CropStats stats;
    private StationRecipes recipes;
    private JarManager jars;
    private PotManager pots;
    private BoardManager boards;
    private RackManager racks;
    private CharmManager charms;
    private FishManager fish;
    private FishIndex fishIndex;
    private PoisonManager poisons;


    @Override
    public void onEnable() {
        Items.init(this);
        Items.load(this);


        stats = new CropStats(this);
        pots = new PotManager(this);
        pots.load();
        crops = new CropManager(this);
        crops.load();
        jars = new JarManager(this);
        jars.load();
        boards = new BoardManager(this);
        boards.load();
        racks = new RackManager(this);
        racks.load();
        recipes = new StationRecipes(this);
        recipes.load();
        charms = new CharmManager(this);
        charms.load();
        fish = new FishManager(this);
        fish.load();
        fishIndex = new FishIndex(this);
        poisons = new PoisonManager(this);
        poisons.load();
        Occupied.register(crops::isCrop);
        Occupied.register(jars::isJar);
        Occupied.register(pots::isPot);
        Occupied.register(boards::isBoard);
        Occupied.register(racks::isRack);

        getServer().getPluginManager().registerEvents(recipes, this);
        PotListener potListener = new PotListener(pots);
        getServer().getPluginManager().registerEvents(potListener, this);
        getServer().getScheduler().runTaskTimer(this, pots::tick, 20L, 20L);
        // After the pot tick (same tick, run in scheduling order), so menus show this second's progress
        getServer().getScheduler().runTaskTimer(this, potListener::tickMenus, 20L, 20L);
        getServer().getPluginManager().registerEvents(new JarListener(jars), this);
        getServer().getPluginManager().registerEvents(new RemainderListener(), this);
        getServer().getScheduler().runTaskTimer(this, jars::tick, 20L, 20L);
        getServer().getPluginManager().registerEvents(new BoardListener(boards), this);
        getServer().getScheduler().runTaskTimer(this, boards::tick, 20L, 20L);
        getServer().getPluginManager().registerEvents(new RackListener(racks), this);
        getServer().getScheduler().runTaskTimer(this, racks::tick, 20L, 20L);
        getServer().getPluginManager().addPermission(new Permission("mycrops.give", PermissionDefault.OP));
        getServer().getPluginManager().addPermission(new Permission("mycrops.admin", PermissionDefault.OP));
        getServer().getPluginManager().registerEvents(new CropListener(crops, stats, charms), this);
        getServer().getPluginManager().registerEvents(new CropProtectionListener(crops), this);
        getServer().getPluginManager().registerEvents(new MenuListener(this), this);
        getServer().getPluginManager().registerEvents(new FishListener(fish, fishIndex, charms), this);
        getServer().getPluginManager().registerEvents(new PoisonListener(this, poisons), this);
        getServer().getScheduler().runTaskTimer(this, crops::tick, 20L, 20L);
        getServer().getScheduler().runTaskTimer(this, crops::flush, 100L, 100L);
        getServer().getScheduler().runTaskTimer(this, crops::drainPending, 1L, 1L);

        loadLoadedChunks();
        registerCommands();
    }

    @Override
    public void onDisable() {
        if (crops != null) crops.removeAll();   // saved data stays in the chunks
        if (jars != null) jars.removeAll();
        if (pots != null) pots.removeAll();
        if (boards != null) boards.removeAll();
        if (racks != null) racks.removeAll();
    }

    // ------------------------------------------------------------------
    // Commands (paper-plugin.yml has no 'commands:' section, so we use Brigadier)
    // ------------------------------------------------------------------

    private void registerCommands() {
        getLifecycleManager().registerEventHandler(LifecycleEvents.COMMANDS, event -> {
            Commands commands = event.registrar();

            // /moonitem <id> [amount]
            commands.register(
                    Commands.literal("moonitem")
                            .requires(src -> src.getSender().hasPermission("mycrops.give"))
                            .then(Commands.argument("id", StringArgumentType.word())
                                    .suggests((ctx, builder) -> {
                                        String typed = builder.getRemainingLowerCase();
                                        Items.ids().stream()
                                                .filter(id -> id.toLowerCase().startsWith(typed))
                                                .forEach(builder::suggest);
                                        return builder.buildFuture();
                                    })
                                    .executes(ctx -> give(ctx, 1))
                                    .then(Commands.argument("amount", IntegerArgumentType.integer(1, 64))
                                            .executes(ctx -> give(ctx, IntegerArgumentType.getInteger(ctx, "amount")))))
                            .build(),
                    "Give a custom item");

            // /crops stats   and   /crops reload
            commands.register(
                    Commands.literal("crops")
                            .then(Commands.literal("stats").executes(ctx -> {
                                if (!(ctx.getSource().getSender() instanceof Player p)) {
                                    ctx.getSource().getSender().sendMessage(Component.text("Players only."));
                                    return 0;
                                }
                                p.openInventory(new StatsMenu(crops, stats, p).getInventory());
                                return Command.SINGLE_SUCCESS;
                            }))
                            .then(Commands.literal("reload")
                                    .requires(src -> src.getSender().hasPermission("mycrops.admin"))
                                    .executes(ctx -> {
                                        reloadAll();
                                        ctx.getSource().getSender().sendMessage(Component.text("Items, crops, recipes, fish and charms reloaded."));
                                        return Command.SINGLE_SUCCESS;
                                    }))
                            .build(),
                    "Crop commands");

            // /fish index
            commands.register(
                    Commands.literal("fish")
                            .then(Commands.literal("index").executes(ctx -> {
                                if (!(ctx.getSource().getSender() instanceof Player p)) {
                                    ctx.getSource().getSender().sendMessage(Component.text("Players only."));
                                    return 0;
                                }
                                p.openInventory(new FishIndexMenu(fish, fishIndex, p, 0).getInventory());
                                return Command.SINGLE_SUCCESS;
                            }))
                            .build(),
                    "Fish commands");
        });
    }

    private int give(CommandContext<CommandSourceStack> ctx, int amount) {
        CommandSender sender = ctx.getSource().getSender();
        if (!(sender instanceof Player p)) {
            sender.sendMessage(Component.text("Only players can receive items."));
            return 0;
        }
        String id = StringArgumentType.getString(ctx, "id");
        if (!Items.exists(id)) {
            sender.sendMessage(Component.text("Unknown item: " + id));
            return 0;
        }
        p.getInventory().addItem(Items.get(id, amount));
        return Command.SINGLE_SUCCESS;
    }

    /** Re-reads items.yml, crops.yml, recipes.yml, fish.yml and charms.yml and respawns everything placed in loaded chunks. */
    private void reloadAll() {
        // Take everything down first (each writes its pending data), then load the configs, then respawn
        crops.removeAll();
        jars.removeAll();
        pots.removeAll();
        boards.removeAll();
        racks.removeAll();

        Items.load(this);
        crops.load();
        jars.load();
        pots.load();
        boards.load();
        racks.load();
        recipes.load();
        charms.load();
        fish.load();
        poisons.load();

        loadLoadedChunks();
    }

    /**
     * Respawns the saved stations and crops of every chunk that's already loaded (on enable and reload;
     * after that, chunk load events take over). One pass over the chunks for all managers.
     * Stations go first: crops are queued and spawn over the next ticks, and a tall crop checks
     * that no station stands in the block above it.
     */
    private void loadLoadedChunks() {
        for (World w : getServer().getWorlds()) {
            for (Chunk c : w.getLoadedChunks()) {
                pots.loadChunk(c);
                jars.loadChunk(c);
                boards.loadChunk(c);
                racks.loadChunk(c);
                crops.loadChunk(c);
            }
        }
    }
}