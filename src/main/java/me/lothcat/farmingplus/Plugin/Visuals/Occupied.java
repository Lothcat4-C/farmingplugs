package me.lothcat.farmingplus.Plugin.Visuals;


import org.bukkit.block.Block;

import java.util.ArrayList;
import java.util.List;
import java.util.function.Predicate;

/**
 * One place to ask "is this block space already taken by one of our placed things?"
 * Each system (crops, jars, pots) registers a check once in onEnable.
 */
public final class Occupied {
    private static final List<Predicate<Block>> CHECKS = new ArrayList<>();

    private Occupied() {}

    public static void register(Predicate<Block> check) {
        CHECKS.add(check);
    }

    public static boolean at(Block block) {
        for (Predicate<Block> check : CHECKS) {
            if (check.test(block)) return true;
        }
        return false;
    }
}