package com.dreamserver.world;

import it.unimi.dsi.fastutil.longs.Long2IntOpenHashMap;
import it.unimi.dsi.fastutil.longs.Long2ObjectOpenHashMap;
import java.util.ArrayList;
import java.util.IdentityHashMap;
import java.util.List;
import java.util.Map;
import net.kyori.adventure.text.minimessage.MiniMessage;
import net.kyori.adventure.text.minimessage.tag.resolver.Placeholder;
import net.minecraft.core.BlockPos;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.level.ChunkPos;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.chunk.LevelChunk;
import org.jspecify.annotations.Nullable;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * Brings areas back by themselves: after some time, when enough is broken, or when the last player left. How much is broken
 * is counted when blocks change, not by looking at the whole area. Server thread only.
 */
public final class AreaClock {

    private static final Logger LOGGER = LoggerFactory.getLogger("DreamServer");
    private static final String MESSAGE = "<#C77DFF><area> <white>is back in <#C77DFF><seconds>s";
    /** Chunks looked at per area and second when nothing is known about them yet. */
    private static final int CHUNKS_PER_SECOND = 8;

    /** What is known while the server runs. */
    static final class Live {
        Areas.@Nullable Look look; // what the area should be
        long nextAt; // milliseconds; 0: not started
        long pausedUntil;
        long emptySince;
        boolean visited, due, loading;
        Areas.Cause cause = Areas.Cause.TIME;
        int countdown = -1;
        final Long2IntOpenHashMap broken = new Long2IntOpenHashMap(); // by chunk; missing: not looked at yet
        int brokenTotal;
    }

    /** Read on every block change, so a plain field. */
    private static boolean watching;
    private static Map<Level, Long2ObjectOpenHashMap<List<Areas.Area>>> byChunk = new IdentityHashMap<>();

    private AreaClock() {
    }

    // ------------------------------------------------------------------ how much is broken

    /** From every block change of every world. */
    public static void changed(final LevelChunk chunk, final BlockPos pos, final BlockState old, final BlockState now) {
        if (!watching || old.isAir() == now.isAir()) return;
        final Long2ObjectOpenHashMap<List<Areas.Area>> world = byChunk.get(chunk.getLevel());
        final List<Areas.Area> here = world == null ? null : world.get(chunk.getPos().pack());
        if (here == null) return;
        for (final Areas.Area area : here) {
            final Live live = area.live;
            if (live.look == null || !live.broken.containsKey(chunk.getPos().pack()) || !live.look.solid(pos.getX() - area.x, pos.getY() - area.y, pos.getZ() - area.z)) continue;
            final int by = now.isAir() ? 1 : -1;
            live.broken.addTo(chunk.getPos().pack(), by);
            live.brokenTotal += by;
        }
    }

    private static int count(final Areas.Area area, final Areas.Look look, final LevelChunk chunk) {
        final int baseX = chunk.getPos().getMinBlockX(), baseZ = chunk.getPos().getMinBlockZ(), minY = chunk.getMinY();
        int broken = 0;
        for (int y = 0; y < look.model().sizeY; y++) {
            final var section = chunk.getSections()[area.y + y - minY >> 4];
            for (int z = Math.max(baseZ, area.z); z <= Math.min(baseZ + 15, area.z + look.model().sizeZ - 1); z++) {
                for (int x = Math.max(baseX, area.x); x <= Math.min(baseX + 15, area.x + look.model().sizeX - 1); x++) {
                    if (section.getBlockState(x & 15, area.y + y & 15, z & 15).isAir() && look.solid(x - area.x, y, z - area.z)) broken++;
                }
            }
        }
        return broken;
    }

    /** 0 to 1; chunks nobody has seen since the start count as whole. Negative when it is not known yet. */
    public static double broken(final Areas.Area area) {
        final Areas.Look look = area.live.look;
        return look == null ? -1 : look.solidCount() <= 0 ? 0 : Math.clamp(area.live.brokenTotal / look.solidCount(), 0, 1);
    }

    /** After the settings or the list of areas changed. */
    static void refresh() {
        watching = false;
        byChunk = new IdentityHashMap<>();
        for (final Areas.Area area : Areas.all().values()) {
            final ServerLevel level = area.level();
            if (level == null || area.live.look == null || !counts(area)) continue;
            final Long2ObjectOpenHashMap<List<Areas.Area>> world = byChunk.computeIfAbsent(level, k -> new Long2ObjectOpenHashMap<>());
            for (final ChunkPos pos : chunks(area, area.live.look)) world.computeIfAbsent(pos.pack(), k -> new ArrayList<>()).add(area);
            watching = true;
        }
    }

    private static boolean counts(final Areas.Area area) {
        return area.percent > 0 || area.counted;
    }

    private static List<ChunkPos> chunks(final Areas.Area area, final Areas.Look look) {
        return Areas.chunks(new BlockPos(area.x, area.y, area.z), new BlockPos(area.x + look.model().sizeX - 1, area.y, area.z + look.model().sizeZ - 1));
    }

    // ------------------------------------------------------------------ every second

    static void tick() {
        if (MinecraftServer.currentTick % 20 != 0) return;
        final long now = System.currentTimeMillis();
        for (final Map.Entry<String, Areas.Area> entry : List.copyOf(Areas.all().entrySet())) {
            final Areas.Area area = entry.getValue();
            if (area.every <= 0 && area.percent <= 0 && area.empty <= 0 && !area.counted) continue;
            final ServerLevel level = area.level();
            if (level == null || Areas.busy(area) || now < area.live.pausedUntil) continue;
            second(entry.getKey(), area, level, now);
        }
    }

    private static void second(final String name, final Areas.Area area, final ServerLevel level, final long now) {
        final Live live = area.live;
        if (live.look == null) {
            if (live.loading) return;
            live.loading = true;
            Areas.look(level, area, (look, error) -> {
                live.loading = false;
                live.look = look;
                if (look == null) pause(name, live, error);
                else refresh();
            });
            return;
        }
        final List<ServerPlayer> inside = Areas.inside(level, area, live.look);
        if (counts(area)) {
            int looked = 0;
            for (final ChunkPos pos : chunks(area, live.look)) {
                if (looked >= CHUNKS_PER_SECOND) break;
                if (live.broken.containsKey(pos.pack())) continue;
                final LevelChunk chunk = level.getChunkSource().getChunkNow(pos.x(), pos.z());
                if (chunk == null) continue;
                final int broken = count(area, live.look, chunk);
                live.broken.put(pos.pack(), broken);
                live.brokenTotal += broken;
                looked++;
            }
        }
        if (!live.due && live.countdown < 0) {
            if (area.every > 0) {
                if (live.nextAt == 0) live.nextAt = now + area.every * 1000L;
                final long left = Math.round((live.nextAt - now) / 1000.0);
                if (left <= 0) due(live, Areas.Cause.TIME);
                else if (area.warn.contains((int) left)) warn(name, area, inside, (int) left);
            }
            if (!live.due && area.percent > 0 && broken(area) * 100 >= area.percent) {
                live.cause = Areas.Cause.BROKEN;
                live.countdown = area.warn.stream().filter(s -> s <= 10).mapToInt(s -> s).max().orElse(0);
            }
            if (!live.due && area.empty > 0) {
                if (!inside.isEmpty()) {
                    live.visited = true;
                    live.emptySince = now;
                } else if (live.visited && now - live.emptySince >= area.empty * 1000L) {
                    due(live, Areas.Cause.EMPTY);
                }
            }
        }
        if (live.countdown >= 0) {
            if (live.countdown == 0) due(live, live.cause);
            else if (area.warn.contains(live.countdown)) warn(name, area, inside, live.countdown);
            live.countdown--;
        }
        // with nobody near, the chunks are not loaded just for this: it waits until somebody comes
        if (!live.due || chunks(area, live.look).stream().noneMatch(pos -> level.getChunkSource().getChunkNow(pos.x(), pos.z()) != null)) return;
        Areas.reset(area, name, false, false, live.cause, result -> { }, why -> pause(name, live, why));
    }

    private static void due(final Live live, final Areas.Cause cause) {
        live.due = true;
        live.cause = cause;
    }

    /** Tried again after a minute, so that a problem does not fill the log. */
    private static void pause(final String name, final Live live, final @Nullable String why) {
        live.pausedUntil = System.currentTimeMillis() + 60_000;
        live.due = false;
        live.countdown = -1;
        live.nextAt = 0;
        LOGGER.warn("The area {} could not go back by itself: {}", name, why);
    }

    private static void warn(final String name, final Areas.Area area, final List<ServerPlayer> inside, final int seconds) {
        if (inside.isEmpty()) return;
        final var text = MiniMessage.miniMessage().deserialize(area.message.isEmpty() ? MESSAGE : area.message, Placeholder.unparsed("area", name), Placeholder.unparsed("seconds", Integer.toString(seconds)));
        for (final ServerPlayer player : inside) player.getBukkitEntity().sendMessage(text);
    }

    /** The area is whole again, whoever asked for it. */
    static void restored(final Areas.Area area, final Areas.Look look) {
        final Live live = area.live;
        live.look = look;
        live.due = live.visited = false;
        live.countdown = -1;
        live.nextAt = 0;
        live.broken.clear();
        live.brokenTotal = 0;
        for (final ChunkPos pos : chunks(area, look)) live.broken.put(pos.pack(), 0);
        refresh();
    }
}
