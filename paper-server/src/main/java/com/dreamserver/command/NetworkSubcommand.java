package com.dreamserver.command;

import com.dreamserver.network.ChunkPacketCache;
import com.dreamserver.network.AddressLimits;
import com.dreamserver.network.Bandwidth;
import com.dreamserver.network.CompressionCache;
import com.dreamserver.network.PacketFilter;
import com.dreamserver.template.GlobalSettings;
import com.dreamserver.ui.Card;
import com.velocitypowered.natives.compression.VelocityCompressor;
import com.velocitypowered.natives.util.MoreByteBufUtils;
import com.velocitypowered.natives.util.Natives;
import io.netty.buffer.ByteBuf;
import io.netty.buffer.ByteBufAllocator;
import io.netty.buffer.Unpooled;
import io.papermc.paper.configuration.GlobalConfiguration;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import net.minecraft.network.RegistryFriendlyByteBuf;
import net.minecraft.network.protocol.game.ClientboundLevelChunkWithLightPacket;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.level.chunk.LevelChunk;
import org.bukkit.Bukkit;
import org.bukkit.Chunk;
import org.bukkit.World;
import org.bukkit.command.CommandSender;
import org.bukkit.craftbukkit.CraftWorld;
import org.bukkit.entity.Player;

/** /dream network [info|bench] */
final class NetworkSubcommand {

    private static final String SPRITE = "item/ender_eye";
    static final List<String> ACTIONS = List.of("info", "bench");
    private static final int[] LEVELS = {1, 2, 3, 4, 6, 9};
    private static final int CHUNKS = 64, ROUNDS = 3;

    private NetworkSubcommand() {
    }

    static void execute(final CommandSender sender, final String[] args) {
        if (args.length > 1 && args[1].equalsIgnoreCase("bench")) bench(sender);
        else info(sender);
    }

    private static int level() {
        return GlobalConfiguration.get().misc.compressionLevel.or(-1);
    }

    private static void info(final CommandSender sender) {
        final GlobalSettings s = GlobalSettings.INSTANCE;
        final int threshold = MinecraftServer.getServer().getCompressionThreshold(), level = level();
        final long[] packets = ChunkPacketCache.stats(), compressed = CompressionCache.stats();
        final Card card = Card.of(Card.DREAM, SPRITE, "Network", "what is sent to players")
            .section("Compression")
            .stat("Made by", Natives.compress.getLoadedVariant())
            .stat("Packets from", threshold < 0 ? "never compressed" : threshold + " bytes")
            .stat("Level", level < 0 ? "default (6)" : level)
            .stat("Not compressed for", switch (s.networkUncompressed) {
                case "loopback" -> "this machine";
                case "private" -> "this machine and the local network";
                default -> "nobody";
            })
            .section("Order and pace")
            .statRaw("Chunks ahead first", Card.bool(s.networkLookFirst))
            .stat("Far mobs", s.networkFarDistance <= 0 ? "normal pace" : Math.max(2, s.networkFarFactor) + "x less often beyond " + s.networkFarDistance + " blocks")
            .section("Shared chunks")
            .statRaw("Same packet for everyone", Card.bool(s.networkShareChunks));
        if (s.networkShareChunks) card
            .stat("Built", share(packets[0], packets[1]))
            .stat("Compressed", share(compressed[0], compressed[1]))
            .stat("Memory", String.format(Locale.ROOT, "%.1f MB", (packets[3] + compressed[2]) / 1048576.0));
        final long[] left = PacketFilter.stats(); // {particles, sounds, unchanged}
        card.section("Not sent")
            .stat("Limit per player", s.networkMaxKb <= 0 ? "none" : s.networkMaxKb + " KB/s, only chunks wait")
            .stat("Particles", (s.networkParticlesPerTick <= 0 ? "all sent" : s.networkParticlesPerTick + " per tick") + cut(left[0]))
            .stat("Sounds", (s.networkSoundsPerTick <= 0 ? "no limit" : s.networkSoundsPerTick + " per tick") + (s.networkSkipSameSounds ? ", no repeats" : "") + cut(left[1]))
            .stat("Same score and tab", (s.networkSkipUnchanged ? "skipped" : "sent again") + cut(left[2]));
        final long[] small = CompressionCache.smallStats(), slow = Bandwidth.slowStats();
        card.section("Sending")
            .statRaw("Written together", Card.bool(s.networkSendTogether))
            .statRaw("Packets share a buffer", Card.bool(s.networkJoinPackets))
            .statRaw("Same text compressed once", Card.bool(s.networkCompressOnce));
        card.stat("Locator bar", s.networkLocatorTicks <= 0 ? "every movement" : s.networkLocatorTicks == 1 ? "once per tick" : "every " + s.networkLocatorTicks + " ticks");
        if (s.networkCompressOnce) card.stat("Small packets compressed", share(small[0], small[1]));
        card.section("Protection")
            .stat("Slow connections", s.networkSlowWaitKb <= 0 ? "chunks do not wait" : "chunks wait over " + s.networkSlowWaitKb + " KB" + (slow[0] == 0 ? "" : " (" + slow[0] + " ticks waited)"))
            .stat("Dropped when behind", s.networkSlowKickMb <= 0 ? "never" : "over " + s.networkSlowKickMb + " MB" + (slow[1] == 0 ? "" : " (" + slow[1] + " dropped)"))
            .stat("Open per address", s.networkAddressOpen <= 0 ? "no limit" : s.networkAddressOpen)
            .stat("New per address", s.networkAddressPerMinute <= 0 ? "no limit" : s.networkAddressPerMinute + " per minute")
            .stat("Refused", AddressLimits.refused());
        card.controls("/dream network bench", "Compare levels on real chunks", "/dream network bench")
            .send(sender);
    }

    private static String cut(final long count) {
        return count == 0 ? "" : " (" + count + " cut)";
    }

    private static String share(final long again, final long made) {
        return made + " times, reused " + again + (again + made == 0 ? "" : " (" + 100 * again / (again + made) + "%)");
    }

    /** Size and time of every level on the chunks that are loaded now. Only reads; the work is done on another thread. */
    private static void bench(final CommandSender sender) {
        final World world = sender instanceof final Player player ? player.getWorld() : Bukkit.getWorlds().get(0);
        final ServerLevel level = ((CraftWorld) world).getHandle();
        final List<byte[]> packets = new ArrayList<>();
        long raw = 0, building = 0;
        for (final Chunk loaded : world.getLoadedChunks()) {
            if (packets.size() >= CHUNKS) break;
            final LevelChunk chunk = level.getChunkSource().getChunkNow(loaded.getX(), loaded.getZ());
            if (chunk == null) continue;
            final RegistryFriendlyByteBuf buffer = new RegistryFriendlyByteBuf(Unpooled.buffer(), level.registryAccess());
            ClientboundLevelChunkWithLightPacket packet = null;
            long best = Long.MAX_VALUE;
            for (int round = 0; round < 10; round++) {
                final long start = System.nanoTime();
                packet = new ClientboundLevelChunkWithLightPacket(chunk, level.getLightEngine(), null, null, false);
                best = Math.min(best, System.nanoTime() - start);
            }
            building += best;
            ClientboundLevelChunkWithLightPacket.STREAM_CODEC.encode(buffer, packet);
            final byte[] bytes = new byte[buffer.readableBytes()];
            buffer.readBytes(bytes);
            packets.add(bytes);
            raw += bytes.length;
        }
        if (packets.isEmpty()) {
            Card.error(sender, "No chunk of " + world.getName() + " is loaded. Run this from inside the game.");
            return;
        }
        final long total = raw, built = building / packets.size();
        Card.line(sender, Card.DIM, "item/clock_00", "Compressing " + packets.size() + " loaded chunks with every level...");
        Thread.ofPlatform().name("DreamServer-network-bench").daemon(true).start(() -> {
            final List<String> lines = new ArrayList<>();
            measure(packets, 6); // warm up
            for (final int at : LEVELS) {
                final double[] result = measure(packets, at); // {bytes, nanoseconds} of all packets
                lines.add(String.format(Locale.ROOT, "level %d%s: %.1f KB each (%.0f%%), %.0f µs each", at, at == 6 ? " (default)" : "", result[0] / packets.size() / 1024, 100 * result[0] / total, result[1] / packets.size() / 1000));
            }
            MinecraftServer.getServer().execute(() -> {
                final Card card = Card.of(Card.DREAM, SPRITE, "Compression levels", packets.size() + " chunks of " + world.getName()).section("Before: " + String.format(Locale.ROOT, "%.1f KB each, %.0f µs to build", total / 1024.0 / packets.size(), built / 1000.0));
                lines.forEach(card::bullet);
                card.note("Set it in dream.yml: paper-global.misc.compression-level. New connections use it.").send(sender);
            });
        });
    }

    private static double[] measure(final List<byte[]> packets, final int level) {
        long bytes = 0, best = Long.MAX_VALUE;
        final VelocityCompressor compressor = Natives.compress.get().create(level);
        try {
            for (int round = 0; round < ROUNDS; round++) {
                bytes = 0;
                long nanos = 0;
                for (final byte[] packet : packets) {
                    final ByteBuf in = MoreByteBufUtils.preferredBuffer(ByteBufAllocator.DEFAULT, compressor, packet.length), out = MoreByteBufUtils.preferredBuffer(ByteBufAllocator.DEFAULT, compressor, packet.length + 1);
                    try {
                        in.writeBytes(packet);
                        final long start = System.nanoTime();
                        compressor.deflate(in, out);
                        nanos += System.nanoTime() - start;
                        bytes += out.readableBytes();
                    } catch (final java.util.zip.DataFormatException ex) {
                        throw new IllegalStateException(ex);
                    } finally {
                        in.release();
                        out.release();
                    }
                }
                best = Math.min(best, nanos);
            }
        } finally {
            compressor.close();
        }
        return new double[] {bytes, best};
    }
}
