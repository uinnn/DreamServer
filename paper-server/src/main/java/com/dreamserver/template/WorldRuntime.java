package com.dreamserver.template;

import java.util.HashMap;
import java.util.Locale;
import java.util.Map;
import java.util.function.Consumer;
import java.util.function.Supplier;
import net.minecraft.server.level.ServerLevel;
import org.bukkit.Difficulty;
import org.bukkit.World;
import org.bukkit.entity.SpawnCategory;
import org.jspecify.annotations.Nullable;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/** World settings applied through the Bukkit world on the first tick after load or reload. "-1"/"default" leaves a value alone, or puts the original back if a template had changed it. */
final class WorldRuntime {

    private static final Logger LOGGER = LoggerFactory.getLogger("DreamServer");

    private WorldRuntime() {
    }

    static void apply(final ServerLevel level, final World world) {
        final WorldSettings s = level.dreamSettings;
        try {
            put(world, "view-distance", s.viewDistance > 0 ? Math.max(2, Math.min(32, s.viewDistance)) : null, world::getViewDistance, world::setViewDistance);
            put(world, "simulation-distance", s.simulationDistance > 0 ? Math.max(2, Math.min(32, s.simulationDistance)) : null, world::getSimulationDistance, world::setSimulationDistance);
            Difficulty difficulty = null;
            if (!s.difficulty.equalsIgnoreCase("default")) {
                try {
                    difficulty = Difficulty.valueOf(s.difficulty.toUpperCase(Locale.ROOT));
                } catch (final IllegalArgumentException ex) {
                    LOGGER.warn("[templates] [{}] world.difficulty: unknown difficulty '{}'", world.getName(), s.difficulty);
                }
            }
            put(world, "difficulty", difficulty, world::getDifficulty, world::setDifficulty);
            put(world, "pvp", s.pvp.equalsIgnoreCase("true") || s.pvp.equalsIgnoreCase("false") ? Boolean.parseBoolean(s.pvp) : null, world::getPVP, world::setPVP);
            setFixedTime(level, world);
            limit(world, SpawnCategory.MONSTER, s.spawnLimitMonsters);
            limit(world, SpawnCategory.ANIMAL, s.spawnLimitAnimals);
            limit(world, SpawnCategory.WATER_ANIMAL, s.spawnLimitWaterAnimals);
            limit(world, SpawnCategory.WATER_AMBIENT, s.spawnLimitWaterAmbient);
            limit(world, SpawnCategory.AMBIENT, s.spawnLimitAmbient);
            ticks(world, SpawnCategory.MONSTER, s.ticksPerSpawnMonsters);
            ticks(world, SpawnCategory.ANIMAL, s.ticksPerSpawnAnimals);
        } catch (final RuntimeException ex) {
            LOGGER.warn("[templates] [{}] could not apply world settings", world.getName(), ex);
        }
    }

    /** What a world had before a template changed it, and what the template set: {original, set}. */
    private static final Map<String, Object[]> ORIGINALS = new HashMap<>();

    /** Sets a value, or puts the original back when the template no longer asks for one ({@code wanted} null). */
    private static <T> void put(final World world, final String name, final @Nullable T wanted, final Supplier<T> get, final Consumer<T> set) {
        final String key = world.getUID() + "/" + name;
        final Object[] known = ORIGINALS.get(key);
        if (wanted != null) {
            ORIGINALS.put(key, new Object[] {known == null ? get.get() : known[0], wanted});
            set.accept(wanted);
        } else if (known != null) {
            ORIGINALS.remove(key);
            // somebody may have changed it by command since then: that choice stays
            @SuppressWarnings("unchecked") final T original = (T) known[0];
            if (get.get().equals(known[1])) set.accept(original);
        }
    }

    private static void limit(final World world, final SpawnCategory category, final int value) {
        put(world, "spawn-limit-" + category, value >= 0 ? value : null, () -> world.getSpawnLimit(category), v -> world.setSpawnLimit(category, v));
    }

    private static void ticks(final World world, final SpawnCategory category, final int value) {
        put(world, "ticks-per-spawn-" + category, value >= 0 ? value : null, () -> (int) world.getTicksPerSpawns(category), v -> world.setTicksPerSpawns(category, v));
    }

    private static void setFixedTime(final ServerLevel level, final World world) {
        final WorldSettings s = level.dreamSettings;
        if (s.fixedTime < 0 || s.fixedTimeUnsupported) {
            return;
        }
        try {
            world.setTime(s.fixedTime % 24000L);
        } catch (final IllegalArgumentException ex) {
            s.fixedTimeUnsupported = true; // e.g. nether/end have no world clock
        }
    }

    /** Called every tick; cheap unless the time is locked. */
    static void tick(final ServerLevel level) {
        if (level.dreamSettings.fixedTime >= 0 && level.getGameTime() % 20L == 0L) {
            setFixedTime(level, level.getWorld());
        }
    }
}
