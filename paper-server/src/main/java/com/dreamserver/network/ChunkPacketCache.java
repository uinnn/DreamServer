package com.dreamserver.network;

import com.dreamserver.template.GlobalSettings;
import java.util.ArrayDeque;
import net.minecraft.network.protocol.game.ClientboundLevelChunkWithLightPacket;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.level.chunk.LevelChunk;

/**
 * The packet of a chunk, kept for the next player who needs the same chunk (network.chunks.share). Everything that
 * changes what players see counts up {@link LevelChunk#dreamVersion}: blocks, biomes, light and block entities. A kept
 * packet is only used while that number is the same. Server thread only.
 */
public final class ChunkPacketCache {

    /** Kept in the chunk itself. */
    public record Entry(ClientboundLevelChunkWithLightPacket packet, int version, long expires) {
    }

    private record Kept(LevelChunk chunk, Entry entry) {
    }

    private static final ArrayDeque<Kept> KEPT = new ArrayDeque<>(); // oldest first
    private static long hits, built, bytes;
    /** More than one player: nothing is kept for a single one. Also read by the network threads. */
    static volatile boolean useful;

    private ChunkPacketCache() {
    }

    public static ClientboundLevelChunkWithLightPacket get(final ServerLevel level, final LevelChunk chunk, final boolean modifyBlocks) {
        // anti-xray also looks at the chunks around, so its packets are never shared
        if (modifyBlocks || !useful) return build(level, chunk, modifyBlocks);
        final long now = System.nanoTime();
        final Entry old = chunk.dreamPacket;
        if (old != null && old.version == chunk.dreamVersion && now < old.expires) {
            hits++;
            return old.packet;
        }
        final int version = chunk.dreamVersion; // building only reads
        final ClientboundLevelChunkWithLightPacket packet = build(level, chunk, false);
        built++;
        final Entry entry = new Entry(packet, version, now + Math.max(1, GlobalSettings.INSTANCE.networkShareSeconds) * 1_000_000_000L);
        chunk.dreamPacket = entry;
        KEPT.add(new Kept(chunk, entry));
        bytes += size(entry);
        final long limit = Math.max(8, GlobalSettings.INSTANCE.networkShareMb) * 1048576L;
        while (bytes > limit) forget(KEPT.poll());
        return packet;
    }

    private static ClientboundLevelChunkWithLightPacket build(final ServerLevel level, final LevelChunk chunk, final boolean modifyBlocks) {
        return new ClientboundLevelChunkWithLightPacket(chunk, level.getLightEngine(), null, null, modifyBlocks);
    }

    private static long size(final Entry entry) {
        return entry.packet.chunkData().getReadBuffer().readableBytes() + 4096L; // light is usually a few KB
    }

    private static void forget(final Kept kept) {
        bytes -= size(kept.entry);
        if (kept.chunk.dreamPacket == kept.entry) kept.chunk.dreamPacket = null;
    }

    /** Every tick: decides whether sharing makes sense now and lets go of old packets. */
    public static void tick(final MinecraftServer server) {
        useful = GlobalSettings.INSTANCE.networkShareChunks && server.getPlayerCount() > 1;
        final long now = System.nanoTime();
        while (!KEPT.isEmpty() && (!useful || now >= KEPT.peek().entry.expires)) forget(KEPT.poll());
        if (!useful) CompressionCache.clear();
    }

    /** {packets used again, packets made, kept now, bytes kept}. */
    public static long[] stats() {
        return new long[] {hits, built, KEPT.size(), bytes};
    }
}
