package me.lothcat.farmingplus.Plugin.Managers.ManagerHelpers;

import org.bukkit.Chunk;
import org.bukkit.block.Block;

import java.util.UUID;

/** A map key for one chunk of one world. Every manager groups its placed things by chunk with this. */
public record ChunkRef(UUID world, long key) {
    public static ChunkRef of(Block b) {
        return new ChunkRef(b.getWorld().getUID(), Chunk.getChunkKey(b.getX() >> 4, b.getZ() >> 4));
    }

    public static ChunkRef of(Chunk c) {
        return new ChunkRef(c.getWorld().getUID(), c.getChunkKey());
    }
}
