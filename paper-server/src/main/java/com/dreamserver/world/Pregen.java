package com.dreamserver.world;

import ca.spottedleaf.concurrentutil.util.Priority;
import ca.spottedleaf.moonrise.patches.chunk_system.scheduling.ChunkTaskScheduler;
import com.dreamserver.template.GlobalSettings;
import com.google.gson.JsonObject;
import it.unimi.dsi.fastutil.longs.LongAVLTreeSet;
import it.unimi.dsi.fastutil.longs.LongArrayList;
import java.io.IOException;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.level.chunk.ChunkAccess;
import net.minecraft.world.level.chunk.status.ChunkStatus;
import org.jspecify.annotations.Nullable;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * Generates terrain before anybody gets there. The chunk system does the work on its own threads; this only decides how
 * many chunks are on their way, from how busy the server thread is. One world at a time. Progress is saved every few
 * seconds and the job goes on after a restart. Server thread only.
 */
public final class Pregen {

    private static final Logger LOGGER = LoggerFactory.getLogger("DreamServer");
    public static final int MAX_RADIUS = 20_000; // chunks
    private static final int MIN_FLIGHT = 2, START_FLIGHT = 16;
    /** Chunks may wait to be saved and unloaded; more than this means the disk is behind. */
    private static final int MAX_WAITING = 6_000;

    private static final List<Pregen> JOBS = new ArrayList<>();
    private static boolean loaded;
    private static long lastTick;
    private static double loopMs = 50, lastLoopMs = 50; // from one tick to the next: average, last

    private final ServerLevel level;
    private final PregenArea area;
    private final LongArrayList regions; // in rings around the centre
    private final long total;
    private long cursor; // region index * 1024 + chunk inside it
    private long generated, existing, failed;
    private boolean paused;
    private final LongAVLTreeSet flying = new LongAVLTreeSet(); // cursors on their way
    private double limit = START_FLIGHT;
    private int baseline = -1;
    private long lastSave, lastLog = System.nanoTime();
    private final long[] recentTime = new long[31], recentDone = new long[31];
    private int recent;
    private @Nullable String slowedBy;
    private boolean filling;
    private int calm; // ticks to wait before making more chunks at the same time again

    private Pregen(final ServerLevel level, final PregenArea area) {
        this.level = level;
        this.area = area;
        this.total = area.chunks();
        this.regions = regions(area);
    }

    /** Region files that touch the area, nearest ring first: files are finished one after the other. */
    private static LongArrayList regions(final PregenArea area) {
        final LongArrayList out = new LongArrayList();
        final int cx = area.centerX() >> 5, cz = area.centerZ() >> 5, rings = (area.radius() >> 5) + 1;
        for (int ring = 0; ring <= rings; ring++) {
            for (int dz = -ring; dz <= ring; dz++) {
                for (int dx = -ring; dx <= ring; dx += dz == -ring || dz == ring ? 1 : Math.max(1, ring * 2)) {
                    final int x = cx + dx, z = cz + dz;
                    // nearest chunk of the region to the centre
                    final int nx = Math.clamp(area.centerX(), x << 5, (x << 5) + 31), nz = Math.clamp(area.centerZ(), z << 5, (z << 5) + 31);
                    if (area.contains(nx, nz)) out.add(((long) z << 32) | (x & 0xFFFFFFFFL));
                }
            }
        }
        return out;
    }

    // ------------------------------------------------------------------ commands

    public static @Nullable Pregen of(final ServerLevel level) {
        for (final Pregen job : JOBS) if (job.level == level) return job;
        return null;
    }

    public static List<Pregen> jobs() {
        return JOBS;
    }

    public static Pregen start(final ServerLevel level, final PregenArea area) {
        final Pregen job = new Pregen(level, area);
        JOBS.add(job);
        job.save();
        LOGGER.info("[pregen] {}: {} chunks to check ({} of radius {} chunks around chunk {}, {})", level.getWorld().getName(), job.total,
            area.circle() ? "circle" : "square", area.radius(), area.centerX(), area.centerZ());
        return job;
    }

    public void pause(final boolean value) {
        this.paused = value;
        if (!value) this.recent = 0;
        this.save();
    }

    /** Stops the job. What was generated stays, and stays protected from storage.prune-virgin. */
    public void cancel() {
        JOBS.remove(this);
        final Path folder = folder(this.level);
        final JsonObject file = PregenArea.read(folder);
        file.remove("job");
        if (this.done() > 0) PregenArea.keep(file, this.area);
        this.write(folder, file);
    }

    public ServerLevel level() { return this.level; }
    public long total() { return this.total; }
    public long generated() { return this.generated; }
    public long existing() { return this.existing; }
    public long failed() { return this.failed; }
    public boolean paused() { return this.paused; }

    public long done() {
        return this.generated + this.existing + this.failed;
    }

    /** Chunks per second over the last half minute. */
    public double speed() {
        if (this.paused || this.recent < 2) return 0;
        final int last = (this.recent - 1) % this.recentTime.length;
        final int first = this.recent > this.recentTime.length ? this.recent % this.recentTime.length : 0;
        final double seconds = (this.recentTime[last] - this.recentTime[first]) / 1e9;
        return seconds <= 0 ? 0 : (this.recentDone[last] - this.recentDone[first]) / seconds;
    }

    public int inFlight() {
        return this.flying.size();
    }

    /** Why it is slower than it could be, or null. */
    public @Nullable String slowedBy() {
        return this.slowedBy;
    }

    public boolean waiting() {
        return !this.paused && JOBS.stream().filter(job -> !job.paused).findFirst().orElse(null) != this;
    }

    public static Path folder(final ServerLevel level) {
        return MinecraftServer.getServer().storageSource.getDimensionPath(level.dimension());
    }

    // ------------------------------------------------------------------ every tick, also while the empty server sleeps

    static void tick(final MinecraftServer server) {
        final long now = System.nanoTime();
        if (lastTick != 0) {
            lastLoopMs = (now - lastTick) / 1e6;
            loopMs += 0.1 * (lastLoopMs - loopMs);
        }
        lastTick = now;
        if (!loaded) {
            loaded = true;
            for (final ServerLevel level : server.getAllLevels()) resume(level);
        }
        if (JOBS.isEmpty()) return;
        for (final Pregen job : List.copyOf(JOBS)) {
            if (job.paused) continue;
            job.run(server, now);
            return; // one world at a time
        }
    }

    private void run(final MinecraftServer server, final long now) {
        this.adjust(server);
        this.fill();
        if (now - this.recentTime[Math.max(0, this.recent - 1) % this.recentTime.length] >= 1_000_000_000L || this.recent == 0) {
            this.recentTime[this.recent % this.recentTime.length] = now;
            this.recentDone[this.recent % this.recentTime.length] = this.done();
            this.recent++;
        }
        if (now - this.lastSave > 10_000_000_000L) this.save();
        if (now - this.lastLog > 30_000_000_000L) {
            this.lastLog = now;
            LOGGER.info("[pregen] {}: {}% ({} of {}), {} chunks/s, {} left", this.level.getWorld().getName(), String.format(java.util.Locale.ROOT, "%.1f", 100.0 * this.done() / this.total),
                this.done(), this.total, Math.round(this.speed()), time(this.secondsLeft()));
        }
        if (this.cursor >= (long) this.regions.size() * 1024 && this.flying.isEmpty()) this.finish();
    }

    /** Fewer chunks when the server thread is busy or late, more when it has time to spare. */
    private void adjust(final MinecraftServer server) {
        final GlobalSettings s = GlobalSettings.INSTANCE;
        final int holders = this.level.moonrise$getChunkTaskScheduler().chunkHolderManager.size();
        if (this.baseline < 0) this.baseline = holders;
        final double mspt = server.isTickPaused() ? 0 : server.getAverageTickTimeNanos() / 1e6;
        this.slowedBy = null;
        if (s.pregenPauseWithPlayers && server.getPlayerCount() > 0) {
            this.slowedBy = "players online";
            this.limit = 0;
            return;
        }
        final int max = s.pregenMaxInFlight > 0 ? s.pregenMaxInFlight : Math.max(48, Runtime.getRuntime().availableProcessors() * 24);
        if (holders - this.baseline > MAX_WAITING) {
            this.slowedBy = "disk: chunks waiting to be saved";
            this.limit = 0;
        } else if (server.getPlayerCount() == 0) {
            this.limit = max; // nobody to notice a slow tick
        } else if (lastLoopMs > 75) { // one late tick is what players feel: make room, then grow again slowly
            this.calm = 100;
            this.limit = Math.max(MIN_FLIGHT, this.limit * 0.6);
            this.slowedBy = "lag spikes, players are online";
        } else if (mspt > s.pregenMaxMspt || loopMs > 55) {
            this.slowedBy = "tick time";
            this.limit = Math.max(MIN_FLIGHT, this.limit * 0.9);
        } else if (this.calm > 0) {
            this.calm--;
            this.slowedBy = "lag spikes, players are online";
        } else {
            this.limit = Math.min(Math.max(16, max / 4), Math.max(MIN_FLIGHT, this.limit) + 0.1); // two more every second
        }
    }

    private void fill() {
        if (this.filling || this.paused || !JOBS.contains(this)) return;
        this.filling = true; // a chunk that is already loaded answers at once, inside this loop
        try {
            final long end = (long) this.regions.size() * 1024;
            while (this.flying.size() < (int) this.limit && this.cursor < end) {
                final long at = this.cursor++;
                final long region = this.regions.getLong((int) (at >> 10));
                final int row = (int) (at >> 5) & 31, step = (int) at & 31;
                final int x = ((int) region << 5) + ((row & 1) == 0 ? step : 31 - step), z = ((int) (region >> 32) << 5) + row;
                if (!this.area.contains(x, z)) continue;
                this.flying.add(at);
                this.load(at, x, z);
            }
        } finally {
            this.filling = false;
        }
    }

    private void load(final long at, final int x, final int z) {
        final ChunkTaskScheduler scheduler = this.level.moonrise$getChunkTaskScheduler();
        // first only read it: a finished chunk does not need its neighbours, light or entities
        scheduler.scheduleChunkLoad(x, z, ChunkStatus.EMPTY, true, Priority.LOW, chunk -> {
            if (chunk != null && chunk.getPersistedStatus().isOrAfter(ChunkStatus.FULL)) {
                this.existing++;
                this.landed(at);
            } else {
                scheduler.scheduleChunkLoad(x, z, ChunkStatus.FULL, true, Priority.LOW, (final ChunkAccess full) -> {
                    if (full == null) this.failed++;
                    else this.generated++;
                    this.landed(at);
                });
            }
        });
    }

    private void landed(final long at) {
        this.flying.remove(at);
        this.fill();
    }

    private void finish() {
        JOBS.remove(this);
        final Path folder = folder(this.level);
        final JsonObject file = PregenArea.read(folder);
        file.remove("job");
        PregenArea.keep(file, this.area);
        this.write(folder, file);
        LOGGER.info("[pregen] {}: finished. {} chunks generated, {} already existed{}", this.level.getWorld().getName(), this.generated, this.existing, this.failed == 0 ? "" : ", " + this.failed + " failed");
        for (final org.bukkit.entity.Player player : org.bukkit.Bukkit.getOnlinePlayers()) {
            if (player.hasPermission("dreamserver.command.dream")) com.dreamserver.ui.Card.line(player, com.dreamserver.ui.Card.GOOD, "item/filled_map", "Pre-generation of " + this.level.getWorld().getName() + " finished: " + this.generated + " new chunks.");
        }
    }

    public long secondsLeft() {
        final double speed = this.speed();
        return speed <= 0 ? -1 : (long) ((this.total - this.done()) / speed);
    }

    public static String time(final long seconds) {
        if (seconds < 0) return "unknown time";
        if (seconds < 60) return seconds + "s";
        if (seconds < 3600) return seconds / 60 + "m " + seconds % 60 + "s";
        return seconds / 3600 + "h " + seconds % 3600 / 60 + "m";
    }

    // ------------------------------------------------------------------ file

    private void save() {
        this.lastSave = System.nanoTime();
        final Path folder = folder(this.level);
        final JsonObject file = PregenArea.read(folder), job = this.area.toJson();
        // chunks still on their way are done again after a restart; the counters follow
        job.addProperty("cursor", this.flying.isEmpty() ? this.cursor : this.flying.firstLong());
        job.addProperty("generated", this.generated);
        job.addProperty("existing", this.existing);
        job.addProperty("failed", this.failed);
        job.addProperty("paused", this.paused);
        file.add("job", job);
        this.write(folder, file);
    }

    private void write(final Path folder, final JsonObject file) {
        try {
            PregenArea.write(folder, file);
        } catch (final IOException ex) {
            LOGGER.warn("[pregen] could not save the progress of {}", this.level.getWorld().getName(), ex);
        }
    }

    private static void resume(final ServerLevel level) {
        final JsonObject file = PregenArea.read(folder(level));
        if (!file.has("job")) return;
        try {
            final JsonObject json = file.getAsJsonObject("job");
            final Pregen job = new Pregen(level, PregenArea.fromJson(json));
            job.cursor = Math.clamp(json.get("cursor").getAsLong(), 0, (long) job.regions.size() * 1024);
            final long before = job.chunksBefore(job.cursor);
            job.failed = json.get("failed").getAsLong();
            job.generated = Math.min(json.get("generated").getAsLong(), Math.max(0, before - job.failed));
            job.existing = Math.max(0, before - job.failed - job.generated);
            job.paused = json.get("paused").getAsBoolean() || !GlobalSettings.INSTANCE.pregenAutoResume;
            JOBS.add(job);
            LOGGER.info("[pregen] {}: {} at {} of {} chunks", level.getWorld().getName(), job.paused ? "paused" : "resuming", job.done(), job.total);
        } catch (final RuntimeException ex) {
            LOGGER.warn("[pregen] {}: the saved job is damaged and was ignored", level.getWorld().getName(), ex);
        }
    }

    /** How many chunks of the area come before a cursor. */
    private long chunksBefore(final long end) {
        long count = 0;
        for (long at = 0; at < end; at++) {
            final long region = this.regions.getLong((int) (at >> 10));
            final int row = (int) (at >> 5) & 31, step = (int) at & 31;
            if (this.area.contains(((int) region << 5) + ((row & 1) == 0 ? step : 31 - step), ((int) (region >> 32) << 5) + row)) count++;
        }
        return count;
    }

    static void shutdown() {
        for (final Pregen job : JOBS) job.save();
        JOBS.clear();
    }
}
