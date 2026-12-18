package com.dreamserver.world;

import com.dreamserver.template.GlobalSettings;
import com.google.gson.Gson;
import com.google.gson.GsonBuilder;
import com.google.gson.reflect.TypeToken;
import it.unimi.dsi.fastutil.longs.Long2ObjectOpenHashMap;
import it.unimi.dsi.fastutil.longs.LongArrayList;
import java.io.IOException;
import java.lang.ref.WeakReference;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Deque;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;
import java.util.concurrent.CompletableFuture;
import java.util.function.BiConsumer;
import java.util.function.Consumer;
import net.minecraft.core.BlockPos;
import net.minecraft.core.SectionPos;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.nbt.ListTag;
import net.minecraft.nbt.NbtOps;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.util.ProblemReporter;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.EntityProcessor;
import net.minecraft.world.entity.EntitySpawnReason;
import net.minecraft.world.entity.EntityType;
import net.minecraft.world.entity.ExperienceOrb;
import net.minecraft.world.entity.item.ItemEntity;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.entity.projectile.Projectile;
import net.minecraft.world.level.ChunkPos;
import net.minecraft.world.level.block.entity.BlockEntity;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.chunk.LevelChunk;
import net.minecraft.world.level.chunk.LevelChunkSection;
import net.minecraft.world.level.levelgen.structure.BoundingBox;
import net.minecraft.world.level.storage.TagValueOutput;
import net.minecraft.world.phys.AABB;
import org.bukkit.event.entity.CreatureSpawnEvent;
import org.jspecify.annotations.Nullable;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * Areas of a world that go back to an {@link AreaModel} on demand: mines, arenas, spawns. A reset looks only at the chunks
 * that changed since the last one and changes only the blocks that differ. Server thread only.
 */
public final class Areas {

    private static final Logger LOGGER = LoggerFactory.getLogger("DreamServer");
    private static final Path FOLDER = Path.of("dream-models");
    private static final Gson GSON = new GsonBuilder().setPrettyPrinting().create();
    public static final int MAX_CHUNKS = 1024;
    /** Above this many changes players get the whole chunk again instead of block by block. */
    private static final int WHOLE_CHUNK = 1024;

    private record Seen(WeakReference<LevelChunk> chunk, int version) {
    }

    /** Where a model is in a world. */
    public static final class Area {
        public String model = "", world = "";
        public int x, y, z;
        final transient Long2ObjectOpenHashMap<Seen> clean = new Long2ObjectOpenHashMap<>(); // equal to the model when last seen

        public @Nullable ServerLevel level() {
            for (final ServerLevel level : MinecraftServer.getServer().getAllLevels()) if (level.getWorld().getKey().toString().equals(this.world)) return level;
            return null;
        }
    }

    public record Result(int blocks, int chunks, int skipped, int ticks, double ms) {
    }

    private static @Nullable Map<String, Area> areas;
    private static final Map<String, AreaModel> MODELS = new HashMap<>();
    private static final Deque<Job> QUEUE = new ArrayDeque<>();

    private Areas() {
    }

    // ------------------------------------------------------------------ list and files

    public static boolean validName(final String name) {
        return name.matches("[a-z0-9_-]{1,32}");
    }

    public static Map<String, Area> all() {
        if (areas == null) {
            areas = new TreeMap<>();
            final Path file = FOLDER.resolve("areas.json");
            try {
                if (Files.exists(file)) areas.putAll(GSON.fromJson(Files.readString(file), new TypeToken<TreeMap<String, Area>>() { }));
            } catch (final IOException | RuntimeException ex) {
                LOGGER.error("Could not read {}; it is kept as areas.json.broken", file, ex);
                try {
                    Files.copy(file, FOLDER.resolve("areas.json.broken"), StandardCopyOption.REPLACE_EXISTING);
                } catch (final IOException ignored) {
                }
            }
        }
        return areas;
    }

    private static void store() {
        try {
            Files.createDirectories(FOLDER);
            final Path temporary = FOLDER.resolve("areas.json.tmp");
            Files.writeString(temporary, GSON.toJson(all()));
            Files.move(temporary, FOLDER.resolve("areas.json"), StandardCopyOption.REPLACE_EXISTING);
        } catch (final IOException ex) {
            LOGGER.error("Could not write the list of areas", ex);
        }
    }

    private static Path file(final String model) {
        return FOLDER.resolve(model + ".nbt");
    }

    public static boolean modelExists(final String model) {
        return validName(model) && Files.exists(file(model));
    }

    public static List<String> models() {
        if (!Files.isDirectory(FOLDER)) return List.of();
        try (var files = Files.list(FOLDER)) {
            return files.map(p -> p.getFileName().toString()).filter(n -> n.endsWith(".nbt")).map(n -> n.substring(0, n.length() - 4)).sorted().toList();
        } catch (final IOException ex) {
            return List.of();
        }
    }

    public static long fileSize(final String model) {
        try {
            return Files.size(file(model));
        } catch (final IOException ex) {
            return 0;
        }
    }

    /** The model, read from its file on another thread the first time. */
    public static void model(final ServerLevel level, final String name, final BiConsumer<@Nullable AreaModel, @Nullable String> ready) {
        final AreaModel known = MODELS.get(name);
        if (known != null) {
            ready.accept(known, null);
            return;
        }
        work("read", level, () -> AreaModel.read(level.palettedContainerFactory(), file(name)), (model, error) -> {
            if (model != null) MODELS.put(name, model);
            ready.accept(model, error);
        });
    }

    private interface Work<T> {
        T run() throws Exception;
    }

    private static <T> void work(final String what, final ServerLevel level, final Work<T> work, final BiConsumer<@Nullable T, @Nullable String> done) {
        Thread.ofPlatform().name("DreamServer-model-" + what).daemon(true).start(() -> {
            T result = null;
            String error = null;
            try {
                result = work.run();
            } catch (final Exception | OutOfMemoryError ex) {
                LOGGER.error("Could not {} a model", what, ex);
                error = String.valueOf(ex.getMessage());
            }
            final T value = result;
            final String message = error;
            level.getServer().execute(() -> done.accept(value, message));
        });
    }

    public static boolean forget(final String area) {
        if (all().remove(area) == null) return false;
        store();
        return true;
    }

    /** Areas that still use the model, or an empty list after deleting it. */
    public static List<String> delete(final String model) throws IOException {
        final List<String> used = all().entrySet().stream().filter(e -> e.getValue().model.equals(model)).map(Map.Entry::getKey).toList();
        if (used.isEmpty()) {
            Files.deleteIfExists(file(model));
            MODELS.remove(model);
        }
        return used;
    }

    // ------------------------------------------------------------------ making a model

    /** Copies the box into a model called {@code name} and, with {@code follow}, makes it an area with the same name; gives the model, or why not. */
    public static void save(final String name, final ServerLevel level, final BlockPos from, final BlockPos to, final boolean entities, final boolean follow, final BiConsumer<@Nullable AreaModel, @Nullable String> done) {
        final BlockPos min = BlockPos.min(from, to), max = BlockPos.max(from, to);
        if (min.getY() < level.getMinY() || max.getY() > level.getMaxY()) {
            done.accept(null, "the height must be between " + level.getMinY() + " and " + level.getMaxY());
            return;
        }
        if ((long) ((max.getX() >> 4) - (min.getX() >> 4) + 1) * ((max.getZ() >> 4) - (min.getZ() >> 4) + 1) > MAX_CHUNKS) {
            done.accept(null, "the area is larger than " + MAX_CHUNKS + " chunks");
            return;
        }
        final List<ChunkPos> chunks = chunks(min, max);
        CompletableFuture.allOf(chunks.stream().map(pos -> level.getWorld().getChunkAtAsync(pos.x(), pos.z())).toArray(CompletableFuture[]::new)).whenCompleteAsync((ignored, failure) -> {
            if (failure != null) done.accept(null, "a chunk could not be loaded");
            else copy(name, level, min, max, chunks, entities, follow, done);
        }, level.getServer());
    }

    /** Copies everything in one tick, so that it all belongs together; the rest is done on another thread. */
    private static void copy(final String name, final ServerLevel level, final BlockPos min, final BlockPos max, final List<ChunkPos> chunks, final boolean entities, final boolean follow, final BiConsumer<@Nullable AreaModel, @Nullable String> done) {
        final int sizeX = max.getX() - min.getX() + 1, sizeY = max.getY() - min.getY() + 1, sizeZ = max.getZ() - min.getZ() + 1, minY = level.getMinY();
        final Map<ChunkPos, LevelChunkSection[]> copies = new HashMap<>();
        final List<CompoundTag> blockEntities = new ArrayList<>(), saved = new ArrayList<>();
        for (final ChunkPos at : chunks) {
            final LevelChunk chunk = level.getChunk(at.x(), at.z());
            final LevelChunkSection[] sections = new LevelChunkSection[chunk.getSections().length];
            for (int s = min.getY() - minY >> 4; s <= max.getY() - minY >> 4; s++) sections[s] = chunk.getSections()[s].copy();
            copies.put(at, sections);
            for (final BlockPos pos : chunk.getBlockEntitiesPos()) {
                final CompoundTag tag = inside(pos, min, max) ? chunk.getBlockEntityNbtForSaving(pos, level.registryAccess()) : null;
                if (tag != null) blockEntities.add(AreaModel.movedBlockEntity(tag, -min.getX(), -min.getY(), -min.getZ()));
            }
            if (!entities) continue;
            final AABB box = box(min, max);
            for (final Entity entity : ChunkJobs.entities(level, at)) {
                if (entity instanceof Player || !box.contains(entity.position())) continue;
                try (ProblemReporter.ScopedCollector reporter = new ProblemReporter.ScopedCollector(() -> "model " + name, LOGGER)) {
                    final TagValueOutput output = TagValueOutput.createWithContext(reporter, level.registryAccess());
                    if (entity.save(output)) saved.add(AreaModel.movedEntity(output.buildResult(), -min.getX(), -min.getY(), -min.getZ()));
                }
            }
        }
        work("save", level, () -> {
            final AreaModel model = new AreaModel(sizeX, sizeY, sizeZ, blockEntities, entities ? saved : null);
            for (int z = min.getZ(); z <= max.getZ(); z++) {
                for (int x = min.getX(); x <= max.getX(); x++) {
                    final LevelChunkSection[] sections = copies.get(new ChunkPos(x >> 4, z >> 4));
                    for (int y = min.getY(); y <= max.getY(); y++) {
                        model.set(level.palettedContainerFactory(), x - min.getX(), y - min.getY(), z - min.getZ(), sections[y - minY >> 4].getBlockState(x & 15, y & 15, z & 15));
                    }
                }
            }
            model.origin = new AreaModel.Origin(min.getX(), min.getY(), min.getZ(), level.getWorld().getEnvironment().name(), minY);
            copies.forEach((at, sections) -> {
                for (int s = 0; s < sections.length; s++) {
                    if (sections[s] != null) model.biomes.put(SectionPos.asLong(at.x(), s + (minY >> 4), at.z()), level.palettedContainerFactory().biomeContainerCodec().encodeStart(NbtOps.INSTANCE, sections[s].getBiomes()).getOrThrow());
                }
            });
            model.write(level.palettedContainerFactory(), file(name));
            return model;
        }, (model, error) -> {
            if (model != null) {
                MODELS.put(name, model);
                all().values().stream().filter(area -> area.model.equals(name)).forEach(area -> area.clean.clear());
                if (follow) put(name, name, level, min);
            }
            done.accept(model, error);
        });
    }

    private static Area put(final String name, final String model, final ServerLevel level, final BlockPos min) {
        final Area area = new Area();
        area.model = model;
        area.world = level.getWorld().getKey().toString();
        area.x = min.getX();
        area.y = min.getY();
        area.z = min.getZ();
        all().put(name, area);
        store();
        return area;
    }

    private static List<ChunkPos> chunks(final BlockPos min, final BlockPos max) {
        final List<ChunkPos> out = new ArrayList<>();
        for (int z = min.getZ() >> 4; z <= max.getZ() >> 4; z++) for (int x = min.getX() >> 4; x <= max.getX() >> 4; x++) out.add(new ChunkPos(x, z));
        return out;
    }

    private static AABB box(final BlockPos min, final BlockPos max) {
        return new AABB(min.getX(), min.getY(), min.getZ(), max.getX() + 1, max.getY() + 1, max.getZ() + 1);
    }

    private static boolean inside(final BlockPos pos, final BlockPos min, final BlockPos max) {
        return pos.getX() >= min.getX() && pos.getX() <= max.getX() && pos.getY() >= min.getY() && pos.getY() <= max.getY() && pos.getZ() >= min.getZ() && pos.getZ() <= max.getZ();
    }

    // ------------------------------------------------------------------ putting it back

    /** A new area with a copy of the model; what was there before comes back with /dream chunk undo. */
    public static void place(final String model, final String name, final ServerLevel level, final BlockPos min, final Consumer<Result> done, final Consumer<String> failed) {
        model(level, model, (found, error) -> {
            if (found == null) failed.accept(String.valueOf(error));
            else if (min.getY() < level.getMinY() || min.getY() + found.sizeY - 1 > level.getMaxY()) failed.accept("the model is " + found.sizeY + " blocks high and does not fit at this height");
            else QUEUE.add(new Job(level, put(name, model, level, min), found, false, new ArrayList<>(), done));
        });
    }

    /** {@code now}: everything in one tick. {@code full}: also looks at chunks that seem unchanged. */
    public static void reset(final String name, final boolean now, final boolean full, final Consumer<Result> done, final Consumer<String> failed) {
        final Area area = all().get(name);
        if (area == null) failed.accept("there is no area called " + name);
        else reset(area, name, now, full, done, failed);
    }

    public static void reset(final Area area, final String name, final boolean now, final boolean full, final Consumer<Result> done, final Consumer<String> failed) {
        final ServerLevel level = area.level();
        if (level == null) {
            failed.accept("the world " + area.world + " is not loaded");
            return;
        }
        if (QUEUE.stream().anyMatch(job -> job.area == area)) {
            failed.accept(name + " is already being reset");
            return;
        }
        if (full) area.clean.clear();
        model(level, area.model, (model, error) -> {
            if (model == null) failed.accept(String.valueOf(error));
            else QUEUE.add(new Job(level, area, model, now, null, done));
        });
    }

    static void tick() {
        if (QUEUE.isEmpty()) return;
        final long deadline = System.nanoTime() + Math.max(1, GlobalSettings.INSTANCE.areasMsPerTick) * 1_000_000L;
        for (final var jobs = QUEUE.iterator(); jobs.hasNext(); ) {
            final Job job = jobs.next();
            if (job.area.level() != job.level) { // the world is gone
                jobs.remove();
                continue;
            }
            boolean finished = true;
            try {
                finished = job.run(deadline);
            } catch (final RuntimeException ex) { // this area only
                LOGGER.error("Could not reset an area with the model {}", job.area.model, ex);
            }
            if (finished) {
                jobs.remove();
                if (job.next >= job.chunks.size()) job.done.accept(new Result(job.blocks, job.touched, job.skipped, job.ticks, job.nanos / 1e6));
            }
            if (System.nanoTime() > deadline) return;
        }
    }

    private static final class Job {
        private final ServerLevel level;
        private final Area area;
        private final AreaModel model;
        private final boolean now;
        private final @Nullable List<ChunkRegenerator.Image> undo;
        private final Consumer<Result> done;
        private final BlockPos min, max;
        private final AABB box;
        private final List<ChunkPos> chunks;
        private final Map<ChunkPos, List<CompoundTag>> blockEntities = new HashMap<>(), entities = new HashMap<>(); // of the model, at their place in the world
        private int next, requested;
        private int blocks, touched, skipped, ticks;
        private long nanos;
        // the chunk being worked on
        private int layer, slices;
        private final LongArrayList changed = new LongArrayList();

        Job(final ServerLevel level, final Area area, final AreaModel model, final boolean now, final @Nullable List<ChunkRegenerator.Image> undo, final Consumer<Result> done) {
            this.level = level;
            this.area = area;
            this.model = model;
            this.now = now;
            this.undo = undo;
            this.done = done;
            this.min = new BlockPos(area.x, area.y, area.z);
            this.max = this.min.offset(model.sizeX - 1, model.sizeY - 1, model.sizeZ - 1);
            this.box = box(this.min, this.max);
            this.chunks = chunks(this.min, this.max);
            for (final CompoundTag tag : model.blockEntities) {
                final CompoundTag moved = AreaModel.movedBlockEntity(tag, area.x, area.y, area.z);
                final BlockPos pos = AreaModel.position(moved);
                this.blockEntities.computeIfAbsent(new ChunkPos(pos.getX() >> 4, pos.getZ() >> 4), k -> new ArrayList<>()).add(moved);
            }
            if (model.entities == null) return;
            for (final CompoundTag tag : model.entities) {
                final CompoundTag moved = AreaModel.movedEntity(tag, area.x, area.y, area.z);
                final ListTag pos = moved.getListOrEmpty("Pos");
                this.entities.computeIfAbsent(new ChunkPos((int) Math.floor(pos.getDoubleOr(0, 0)) >> 4, (int) Math.floor(pos.getDoubleOr(2, 0)) >> 4), k -> new ArrayList<>()).add(moved);
            }
        }

        /** True when finished. */
        boolean run(final long budget) {
            final long start = System.nanoTime(), deadline = this.now ? Long.MAX_VALUE : budget;
            this.ticks++;
            while (this.next < this.chunks.size()) {
                final ChunkPos pos = this.chunks.get(this.next);
                LevelChunk chunk = this.level.getChunkSource().getChunkNow(pos.x(), pos.z());
                if (chunk == null && this.now) chunk = this.level.getChunk(pos.x(), pos.z());
                if (chunk == null) {
                    // a few ahead, so that the next ones are ready; again after a while in case they were unloaded
                    if (this.requested <= this.next || this.ticks % 100 == 0) {
                        for (int i = this.next; i < Math.min(this.chunks.size(), this.next + 8); i++) this.level.getWorld().getChunkAtAsync(this.chunks.get(i).x(), this.chunks.get(i).z());
                        this.requested = this.next + 8;
                    }
                    break;
                }
                if (!this.chunk(chunk, deadline)) break;
                this.next++;
                if (System.nanoTime() > deadline) break;
            }
            this.nanos += System.nanoTime() - start;
            if (this.next < this.chunks.size()) return false;
            for (final ServerPlayer player : this.level.players()) if (this.box.intersects(player.getBoundingBox())) ChunkJobs.free(this.level, player);
            if (this.undo != null) ChunkJobs.remember(this.level, this.undo);
            return true;
        }

        private boolean chunk(final LevelChunk chunk, final long deadline) {
            final long key = chunk.getPos().pack();
            if (this.slices == 0) {
                final Seen seen = this.area.clean.get(key);
                if (seen != null && seen.chunk.get() == chunk && seen.version == chunk.dreamVersion) {
                    this.entities(chunk);
                    this.skipped++;
                    return true;
                }
                if (this.undo != null) this.undo.add(ChunkRegenerator.copy(this.level, chunk));
            }
            this.slices++;
            if (!this.blocks(chunk, deadline)) return false;
            this.blockEntities(chunk);
            this.stopScheduled(chunk);
            if (this.changed.size() > WHOLE_CHUNK) {
                this.level.getWorld().refreshChunk(chunk.getPos().x(), chunk.getPos().z());
            } else {
                for (int i = 0; i < this.changed.size(); i++) this.level.getChunkSource().blockChanged(BlockPos.of(this.changed.getLong(i)));
            }
            this.entities(chunk);
            if (this.changed.isEmpty()) this.skipped++;
            else this.touched++;
            this.blocks += this.changed.size();
            // over several ticks somebody may have changed blocks already passed: looked at again next time
            if (this.slices == 1) this.area.clean.put(key, new Seen(new WeakReference<>(chunk), chunk.dreamVersion));
            else this.area.clean.remove(key);
            this.slices = this.layer = 0;
            this.changed.clear();
            return true;
        }

        /** A layer at a time. */
        private boolean blocks(final LevelChunk chunk, final long deadline) {
            final int baseX = chunk.getPos().getMinBlockX(), baseZ = chunk.getPos().getMinBlockZ(), minX = this.min.getX(), minY = this.min.getY(), minZ = this.min.getZ();
            final int x1 = Math.max(baseX, minX), x2 = Math.min(baseX + 15, this.max.getX()), z1 = Math.max(baseZ, minZ), z2 = Math.min(baseZ + 15, this.max.getZ());
            final BlockPos.MutableBlockPos pos = new BlockPos.MutableBlockPos();
            while (minY + this.layer <= this.max.getY()) {
                final int y = minY + this.layer;
                final LevelChunkSection section = chunk.getSections()[y - this.level.getMinY() >> 4];
                final int end = Math.min(this.max.getY(), y | 15);
                if (section.hasOnlyAir() && this.model.onlyAir(x1 - minX, this.layer, z1 - minZ, x2 - minX, end - minY, z2 - minZ)) {
                    this.layer = end - minY + 1;
                    continue;
                }
                for (int z = z1; z <= z2; z++) {
                    for (int x = x1; x <= x2; x++) {
                        final BlockState wanted = this.model.get(x - minX, this.layer, z - minZ);
                        final BlockState now = section.getBlockState(x & 15, y & 15, z & 15);
                        if (now == wanted || now.isAir() && wanted.isAir()) continue; // the game does not tell air from cave air in an empty section
                        this.level.setBlock(pos.set(x, y, z), wanted, ChunkRegenerator.FLAGS);
                        this.changed.add(pos.asLong());
                    }
                }
                this.layer++;
                if (System.nanoTime() > deadline && minY + this.layer <= this.max.getY()) return false;
            }
            return true;
        }

        /** Water, lava, fire and redstone that were on their way would go on changing what was just put back. */
        private void stopScheduled(final LevelChunk chunk) {
            final int x = chunk.getPos().getMinBlockX(), z = chunk.getPos().getMinBlockZ();
            final BoundingBox part = new BoundingBox(Math.max(x, this.min.getX()), this.min.getY(), Math.max(z, this.min.getZ()), Math.min(x + 15, this.max.getX()), this.max.getY(), Math.min(z + 15, this.max.getZ()));
            this.level.getBlockTicks().clearArea(part);
            this.level.getFluidTicks().clearArea(part);
        }

        private void blockEntities(final LevelChunk chunk) {
            for (final CompoundTag tag : this.blockEntities.getOrDefault(chunk.getPos(), List.of())) {
                final BlockPos pos = AreaModel.position(tag);
                if (tag.equals(chunk.getBlockEntityNbtForSaving(pos, this.level.registryAccess()))) continue;
                final BlockEntity blockEntity = BlockEntity.loadStatic(pos, chunk.getBlockState(pos), tag, this.level.registryAccess());
                if (blockEntity == null) continue;
                this.level.setBlockEntity(blockEntity);
                chunk.markUnsaved();
                if (!this.changed.contains(pos.asLong())) this.changed.add(pos.asLong());
            }
        }

        /** What was dropped or shot always goes; everything else only when the model has entities. */
        private void entities(final LevelChunk chunk) {
            for (final Entity entity : ChunkJobs.entities(this.level, chunk.getPos())) {
                if (entity instanceof Player || !this.box.contains(entity.position())) continue;
                if (this.model.entities != null || entity instanceof ItemEntity || entity instanceof ExperienceOrb || entity instanceof Projectile) entity.discard();
            }
            for (final CompoundTag tag : this.entities.getOrDefault(chunk.getPos(), List.of())) {
                final Entity entity = EntityType.loadEntityRecursive(tag, this.level, new net.minecraft.world.entity.EntitySpawnRequest(EntitySpawnReason.LOAD, false), EntityProcessor.NOP);
                if (entity != null) this.level.addFreshEntityWithPassengers(entity, CreatureSpawnEvent.SpawnReason.CUSTOM);
            }
        }
    }
}
