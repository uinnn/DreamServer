package com.dreamserver.storage;

import com.dreamserver.template.GlobalSettings;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.nbt.ListTag;
import net.minecraft.nbt.Tag;
import net.minecraft.world.level.chunk.storage.RegionStorageInfo;

/**
 * Optionally leaves data the server can rebuild out of saved chunks (storage.save.drop-light / drop-heightmaps).
 * Light: the BlockLight/SkyLight arrays and the "lit" markers (isLightOn, starlight.light_version) are removed, so
 * Moonrise sees the chunk as unlit and relights it when it loads. Heightmaps: vanilla recomputes missing ones.
 * Works on a shallow copy; the chunk in memory is never changed.
 */
public final class ChunkSaveFilter {

    private ChunkSaveFilter() {
    }

    public static CompoundTag filter(final RegionStorageInfo info, final CompoundTag chunk) {
        if (info.type().equals("chunk")) LucidChunks.materialize(chunk); // never write an NBT chunk without its blocks
        return strip(info, chunk);
    }

    /** Chunk storage filtering without materializing Lucid markers (the Lucid writer consumes them). */
    public static CompoundTag strip(final CompoundTag chunk) {
        return strip(new RegionStorageInfo("lucid", net.minecraft.world.level.Level.OVERWORLD, "chunk"), chunk);
    }

    private static CompoundTag strip(final RegionStorageInfo info, final CompoundTag chunk) {
        final GlobalSettings s = GlobalSettings.INSTANCE;
        if (s.leanEntities && info.type().equals("entities")) {
            return EntitySaveFilter.filterChunk(chunk);
        }
        if ((!s.dropLight && !s.dropHeightmaps) || !info.type().equals("chunk")) {
            return chunk;
        }
        final CompoundTag copy = shallow(chunk);
        if (s.dropHeightmaps) {
            copy.remove("Heightmaps");
        }
        if (s.dropLight) {
            copy.remove("isLightOn");
            copy.remove("starlight.light_version");
            final ListTag sections = chunk.getListOrEmpty("sections");
            final ListTag stripped = new ListTag();
            for (int i = 0; i < sections.size(); i++) {
                final Tag tag = sections.get(i);
                if (tag instanceof CompoundTag section) {
                    final CompoundTag sectionCopy = shallow(section);
                    sectionCopy.remove("BlockLight");
                    sectionCopy.remove("SkyLight");
                    sectionCopy.remove("starlight.blocklight_state");
                    sectionCopy.remove("starlight.skylight_state");
                    stripped.add(sectionCopy);
                } else {
                    stripped.add(tag);
                }
            }
            copy.put("sections", stripped);
        }
        return copy;
    }

    private static CompoundTag shallow(final CompoundTag tag) {
        final CompoundTag copy = new CompoundTag();
        for (final String key : tag.keySet()) {
            copy.put(key, tag.get(key));
        }
        return copy;
    }
}
