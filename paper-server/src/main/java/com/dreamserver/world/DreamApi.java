package com.dreamserver.world;

import com.dreamserver.api.Dream;
import com.dreamserver.api.DreamArea;
import com.dreamserver.api.DreamInstance;
import java.util.Collection;
import java.util.List;
import java.util.concurrent.CompletableFuture;
import net.minecraft.core.BlockPos;
import net.minecraft.server.level.ServerLevel;
import org.bukkit.Bukkit;
import org.bukkit.Location;
import org.bukkit.World;
import org.bukkit.craftbukkit.CraftWorld;
import org.bukkit.entity.Player;
import org.bukkit.util.BoundingBox;
import org.jspecify.annotations.Nullable;

/** {@link Dream} on top of {@link Areas} and {@link Instances}. */
public final class DreamApi implements Dream {

    public static void install() {
        if (!Dream.available()) Dream.Holder.set(new DreamApi());
    }

    private static <T> CompletableFuture<T> failed(final @Nullable String why) {
        return CompletableFuture.failedFuture(new IllegalStateException(String.valueOf(why)));
    }

    private static void main() {
        if (!Bukkit.isPrimaryThread()) throw new IllegalStateException("only from the main thread");
    }

    private static String free(final String name, final boolean used) {
        if (!Areas.validName(name)) throw new IllegalArgumentException("names use a-z, 0-9, _ and -: " + name);
        if (used) throw new IllegalArgumentException(name + " already exists");
        return name;
    }

    private static ServerLevel level(final World world) {
        return ((CraftWorld) world).getHandle();
    }

    @Override
    public List<String> models() {
        return Areas.models();
    }

    @Override
    public CompletableFuture<Void> saveModel(final String name, final World world, final BoundingBox box, final boolean entities) {
        main();
        free(name, Areas.modelExists(name));
        return save(name, level(world), BlockPos.containing(box.getMinX(), box.getMinY(), box.getMinZ()), BlockPos.containing(Math.ceil(box.getMaxX()) - 1, Math.ceil(box.getMaxY()) - 1, Math.ceil(box.getMaxZ()) - 1), entities);
    }

    private static CompletableFuture<Void> save(final String name, final ServerLevel level, final BlockPos from, final BlockPos to, final boolean entities) {
        final CompletableFuture<Void> out = new CompletableFuture<>();
        Areas.save(name, level, from, to, entities, false, (model, error) -> {
            if (model != null) out.complete(null);
            else out.completeExceptionally(new IllegalStateException(error));
        });
        return out;
    }

    private static CompletableFuture<Integer> reset(final Areas.Area area, final String name) {
        main();
        final CompletableFuture<Integer> out = new CompletableFuture<>();
        Areas.reset(area, name, false, false, Areas.Cause.PLUGIN, result -> out.complete(result.blocks()), why -> out.completeExceptionally(new IllegalStateException(why)));
        return out;
    }

    private record AreaView(String name, Areas.Area area) implements DreamArea {
        @Override
        public String model() {
            return this.area.spec();
        }

        @Override
        public @Nullable World world() {
            final ServerLevel level = this.area.level();
            return level == null ? null : level.getWorld();
        }

        @Override
        public @Nullable Location corner() {
            final World world = this.world();
            return world == null ? null : new Location(world, this.area.x, this.area.y, this.area.z);
        }

        @Override
        public double broken() {
            if (this.area.percent <= 0 && !this.area.counted) {
                this.area.counted = true;
                AreaClock.refresh();
            }
            return AreaClock.broken(this.area);
        }

        @Override
        public CompletableFuture<Integer> reset() {
            return DreamApi.reset(this.area, this.name);
        }

        @Override
        public void set(final String option, final String value) {
            main();
            AreaOptions.set(this.area, option, value, null);
        }

        @Override
        public void forget() {
            main();
            Areas.forget(this.name);
        }
    }

    @Override
    public Collection<DreamArea> areas() {
        return Areas.all().entrySet().stream().<DreamArea>map(e -> new AreaView(e.getKey(), e.getValue())).toList();
    }

    @Override
    public @Nullable DreamArea area(final String name) {
        final Areas.Area area = Areas.all().get(name);
        return area == null ? null : new AreaView(name, area);
    }

    @Override
    public CompletableFuture<DreamArea> placeArea(final String name, final String model, final Location corner) {
        main();
        free(name, Areas.all().containsKey(name));
        final CompletableFuture<DreamArea> out = new CompletableFuture<>();
        final String[] spec = ModelChange.split(model);
        Areas.place(spec[0], spec[1], name, level(corner.getWorld()), new BlockPos(corner.getBlockX(), corner.getBlockY(), corner.getBlockZ()),
            result -> out.complete(new AreaView(name, Areas.all().get(name))), why -> out.completeExceptionally(new IllegalStateException(why)));
        return out;
    }

    @Override
    public com.dreamserver.api.data.DreamBlock blockData(final org.bukkit.block.Block block) {
        return BlockStore.view(level(block.getWorld()), new BlockPos(block.getX(), block.getY(), block.getZ()));
    }

    @Override
    public List<com.dreamserver.api.data.DreamBlock> blocksWithData(final org.bukkit.Chunk chunk, final io.papermc.paper.persistence.PersistentDataKey<?> key) {
        main();
        final ServerLevel level = level(chunk.getWorld());
        return BlockStore.find(level, level.getChunk(chunk.getX(), chunk.getZ()), key);
    }

    @Override
    public List<com.dreamserver.api.data.DreamBlock> blocksWithData(final World world, final io.papermc.paper.persistence.PersistentDataKey<?> key) {
        main();
        final ServerLevel level = level(world);
        final List<com.dreamserver.api.data.DreamBlock> out = new java.util.ArrayList<>();
        for (final org.bukkit.Chunk loaded : world.getLoadedChunks()) {
            final var chunk = level.getChunkSource().getChunkNow(loaded.getX(), loaded.getZ());
            if (chunk != null && chunk.dreamData != null) out.addAll(BlockStore.find(level, chunk, key));
        }
        return out;
    }

    @Override
    public List<com.dreamserver.api.data.DreamBlock> blocksWithData(final Location center, final double distance, final io.papermc.paper.persistence.PersistentDataKey<?> key) {
        main();
        return BlockStore.find(level(center.getWorld()), center, distance, key);
    }

    private record InstanceView(Instances.Instance instance) implements DreamInstance {
        @Override
        public String name() {
            return this.instance.name();
        }

        @Override
        public String model() {
            return this.instance.model();
        }

        @Override
        public World world() {
            return this.instance.world();
        }

        @Override
        public boolean exists() {
            return Instances.all().get(this.name()) == this.instance;
        }

        @Override
        public void visit(final Player player) {
            main();
            Instances.visit(player, this.instance);
        }

        @Override
        public CompletableFuture<Integer> reset() {
            return DreamApi.reset(this.instance.area(), this.name());
        }

        @Override
        public CompletableFuture<Void> save(final String newModel) {
            main();
            free(newModel, Areas.modelExists(newModel));
            if (!this.exists()) return failed("the world is gone");
            final BlockPos from = new BlockPos(this.instance.area().x, this.instance.area().y, this.instance.area().z);
            final AreaModel shape = this.instance.shape();
            return DreamApi.save(newModel, this.instance.level(), from, from.offset(shape.sizeX - 1, shape.sizeY - 1, shape.sizeZ - 1), shape.hasEntities());
        }

        @Override
        public void expire(final int seconds) {
            main();
            Instances.expire(this.name(), seconds);
        }

        @Override
        public boolean remove() {
            main();
            return !this.exists() || Instances.remove(this.name()) == null;
        }
    }

    @Override
    public Collection<DreamInstance> instances() {
        return Instances.all().values().stream().<DreamInstance>map(InstanceView::new).toList();
    }

    @Override
    public @Nullable DreamInstance instance(final String name) {
        final Instances.Instance instance = Instances.all().get(name);
        return instance == null ? null : new InstanceView(instance);
    }

    @Override
    public CompletableFuture<DreamInstance> createInstance(final String name, final String model) {
        main();
        free(name, Instances.all().containsKey(name));
        final CompletableFuture<DreamInstance> out = new CompletableFuture<>();
        Instances.create(name, model, (instance, error) -> {
            if (instance != null) out.complete(new InstanceView(instance));
            else out.completeExceptionally(new IllegalStateException(error));
        });
        return out;
    }
}
