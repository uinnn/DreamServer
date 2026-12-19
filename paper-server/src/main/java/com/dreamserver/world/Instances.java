package com.dreamserver.world;

import java.io.IOException;
import java.lang.ref.WeakReference;
import java.nio.file.FileVisitResult;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.SimpleFileVisitor;
import java.nio.file.attribute.BasicFileAttributes;
import java.util.HashMap;
import java.util.Map;
import java.util.TreeMap;
import java.util.UUID;
import java.util.function.BiConsumer;
import net.minecraft.core.registries.Registries;
import net.minecraft.resources.Identifier;
import net.minecraft.resources.ResourceKey;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.level.Level;
import org.bukkit.Bukkit;
import org.bukkit.Location;
import org.bukkit.NamespacedKey;
import org.bukkit.World;
import org.bukkit.WorldCreator;
import org.bukkit.WorldType;
import org.bukkit.craftbukkit.CraftWorld;
import org.bukkit.entity.Player;
import org.jspecify.annotations.Nullable;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * Worlds made from an {@link AreaModel} that live only in memory: they read the shared model and keep what is theirs in a
 * {@link MemoryStorage}. They are gone when removed or when the server stops. Server thread only.
 */
public final class Instances {

    private static final Logger LOGGER = LoggerFactory.getLogger("DreamServer");
    private static final String NAMESPACE = "dream_instance";

    public record Instance(String name, String model, World world, ResourceKey<Level> key, Areas.Area area, MemoryStorage.ModelChunks chunks, double createdMs) {
        public ServerLevel level() {
            return ((CraftWorld) this.world).getHandle();
        }

        public AreaModel shape() {
            return this.chunks.model;
        }

        /** {chunks kept, bytes} that are not shared. */
        public long[] size() {
            return MemoryStorage.size(this.key);
        }
    }

    private static final Map<String, Instance> ALL = new TreeMap<>();
    /** Shared while at least one world uses them. */
    private static final Map<String, WeakReference<MemoryStorage.ModelChunks>> SHARED = new HashMap<>();
    private static final Map<UUID, Location> BACK = new HashMap<>();
    private static boolean cleaned;

    private Instances() {
    }

    public static Map<String, Instance> all() {
        return ALL;
    }

    private static MemoryStorage.ModelChunks shared(final String name, final AreaModel model, final ServerLevel level) {
        final WeakReference<MemoryStorage.ModelChunks> known = SHARED.get(name);
        MemoryStorage.ModelChunks chunks = known == null ? null : known.get();
        if (chunks == null || chunks.model != model) { // another one after the model was saved again
            chunks = new MemoryStorage.ModelChunks(model, level.palettedContainerFactory());
            SHARED.put(name, new WeakReference<>(chunks));
        }
        return chunks;
    }

    /** Gives the new world, or why not. */
    public static void create(final String name, final String modelName, final BiConsumer<@Nullable Instance, @Nullable String> done) {
        final ServerLevel overworld = MinecraftServer.getServer().overworld();
        if (ALL.containsKey(name)) {
            done.accept(null, "there is already a world called " + name);
            return;
        }
        Areas.model(overworld, modelName, (model, error) -> {
            if (model == null) done.accept(null, error);
            else if (model.origin == null) done.accept(null, "the model was saved by an older version; use /dream model update " + modelName);
            else if (ALL.containsKey(name)) done.accept(null, "there is already a world called " + name);
            else {
                final Instance instance;
                try {
                    instance = create(name, modelName, model, overworld);
                } catch (final RuntimeException ex) {
                    LOGGER.error("Could not create the world {} from the model {}", name, modelName, ex);
                    done.accept(null, String.valueOf(ex.getMessage()));
                    return;
                }
                done.accept(instance, instance == null ? "the world was refused" : null);
            }
        });
    }

    private static @Nullable Instance create(final String name, final String modelName, final AreaModel model, final ServerLevel overworld) {
        final long start = System.nanoTime();
        final ResourceKey<Level> key = ResourceKey.create(Registries.DIMENSION, Identifier.fromNamespaceAndPath(NAMESPACE, name));
        deleteFolder(key); // left by a crash
        final MemoryStorage.ModelChunks chunks = shared(modelName, model, overworld);
        MemoryStorage.open(key, chunks);
        World world = null;
        try {
            world = WorldCreator.ofKey(new NamespacedKey(NAMESPACE, name)).environment(World.Environment.valueOf(model.origin.environment())).type(WorldType.FLAT)
                .generateStructures(false).generatorSettings("{\"layers\":[],\"biome\":\"minecraft:the_void\"}").createWorld();
        } finally {
            if (world == null) MemoryStorage.close(key);
        }
        if (world == null) return null;
        final AreaModel.Origin o = model.origin;
        int y = model.sizeY - 1;
        final int x = model.sizeX / 2, z = model.sizeZ / 2;
        while (y > 0 && model.get(x, y, z).isAir()) y--;
        world.setSpawnLocation(new Location(world, o.x() + x + 0.5, o.y() + y + 1, o.z() + z + 0.5));
        final Areas.Area area = new Areas.Area();
        area.model = ModelChange.split(modelName)[0];
        area.change = ModelChange.split(modelName)[1];
        area.world = world.getKey().toString();
        area.x = o.x();
        area.y = o.y();
        area.z = o.z();
        final Instance instance = new Instance(name, modelName, world, key, area, chunks, (System.nanoTime() - start) / 1e6);
        ALL.put(name, instance);
        new com.dreamserver.api.event.InstanceCreateEvent(world, name, modelName).callEvent();
        return instance;
    }

    /** Players inside go back to where they came from. Null when it is gone, or why not. */
    public static @Nullable String remove(final String name) {
        final Instance instance = ALL.get(name);
        if (instance == null) return "there is no world called " + name + " made from a model";
        for (final Player player : instance.world.getPlayers()) leave(player);
        if (!instance.world.getPlayers().isEmpty()) return "there are still players inside";
        new com.dreamserver.api.event.InstanceRemoveEvent(instance.world, name, instance.model).callEvent();
        if (Bukkit.getWorld(instance.world.getUID()) != null && !Bukkit.unloadWorld(instance.world, false)) return "a plugin did not let the world go";
        ALL.remove(name);
        MemoryStorage.close(instance.key);
        deleteFolder(instance.key);
        return null;
    }

    public static void visit(final Player player, final Instance instance) {
        if (!player.getWorld().equals(instance.world)) BACK.putIfAbsent(player.getUniqueId(), player.getLocation());
        player.teleport(instance.world.getSpawnLocation());
    }

    /** Back to where the player was before; false when the player is not in one of these worlds. */
    public static boolean leave(final Player player) {
        final Location back = BACK.remove(player.getUniqueId());
        if (ALL.values().stream().noneMatch(instance -> instance.world.equals(player.getWorld()))) return false;
        final boolean usable = back != null && back.isWorldLoaded() && ALL.values().stream().noneMatch(instance -> instance.world.equals(back.getWorld()));
        return player.teleport(usable ? back : Bukkit.getServer().getRespawnWorld().getSpawnLocation());
    }

    /** First tick: the few settings files of worlds that were open when the server stopped. Then worlds nobody is in. */
    static void tick() {
        if (!cleaned) {
            cleaned = true;
            deleteFolder(null);
        }
        if (MinecraftServer.currentTick % 20 != 0 || EXPIRE.isEmpty()) return;
        for (final Map.Entry<String, int[]> entry : new HashMap<>(EXPIRE).entrySet()) { // {seconds allowed, seconds empty}
            final Instance instance = ALL.get(entry.getKey());
            if (instance == null) EXPIRE.remove(entry.getKey());
            else if (!instance.world.getPlayers().isEmpty()) entry.getValue()[1] = 0;
            else if (++entry.getValue()[1] >= entry.getValue()[0]) {
                final String why = remove(entry.getKey());
                if (why != null) entry.getValue()[1] = 0; // asked again later
                else LOGGER.info("The world {} was empty for {} seconds and is gone", entry.getKey(), entry.getValue()[0]);
            }
        }
    }

    private static final Map<String, int[]> EXPIRE = new HashMap<>();

    /** Removes the world by itself after being empty for so long; 0 to keep it. */
    public static void expire(final String name, final int seconds) {
        if (seconds <= 0) EXPIRE.remove(name);
        else EXPIRE.put(name, new int[] {seconds, 0});
    }

    public static int expires(final String name) {
        return EXPIRE.containsKey(name) ? EXPIRE.get(name)[0] : 0;
    }

    // ------------------------------------------------------------------ the folder the game insists on

    /** The folder of one world, or of all of them. */
    private static void deleteFolder(final @Nullable ResourceKey<Level> key) {
        final ResourceKey<Level> any = key != null ? key : ResourceKey.create(Registries.DIMENSION, Identifier.fromNamespaceAndPath(NAMESPACE, "any"));
        final Path world = MinecraftServer.getServer().storageSource.getDimensionPath(any), folder = key != null ? world : world.getParent();
        if (!world.getParent().getFileName().toString().equals(NAMESPACE) || !Files.isDirectory(folder)) return;
        try {
            Files.walkFileTree(folder, new SimpleFileVisitor<>() {
                @Override
                public FileVisitResult visitFile(final Path file, final BasicFileAttributes attributes) throws IOException {
                    Files.delete(file);
                    return FileVisitResult.CONTINUE;
                }

                @Override
                public FileVisitResult postVisitDirectory(final Path directory, final @Nullable IOException ex) throws IOException {
                    Files.delete(directory);
                    return FileVisitResult.CONTINUE;
                }
            });
        } catch (final IOException ex) {
            LOGGER.warn("Could not delete {}; it is tried again at the next start", folder, ex);
        }
    }
}
