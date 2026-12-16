package com.dreamserver.template;

import java.util.Locale;
import net.minecraft.server.level.ServerLevel;
import org.bukkit.Difficulty;
import org.bukkit.World;
import org.bukkit.entity.SpawnCategory;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/** World settings applied through the Bukkit world on the first tick after load or reload. "-1"/"default" leaves a value alone. */
final class WorldRuntime {

    private static final Logger LOGGER = LoggerFactory.getLogger("DreamServer");

    private WorldRuntime() {
    }

    static void apply(final ServerLevel level, final World world) {
        final WorldSettings s = level.dreamSettings;
        try {
            if (s.viewDistance > 0) world.setViewDistance(Math.max(2, Math.min(32, s.viewDistance)));
            if (s.simulationDistance > 0) world.setSimulationDistance(Math.max(2, Math.min(32, s.simulationDistance)));
            if (!s.difficulty.equalsIgnoreCase("default")) {
                try {
                    world.setDifficulty(Difficulty.valueOf(s.difficulty.toUpperCase(Locale.ROOT)));
                } catch (final IllegalArgumentException ex) {
                    LOGGER.warn("[templates] [{}] world.difficulty: unknown difficulty '{}'", world.getName(), s.difficulty);
                }
            }
            if (s.pvp.equalsIgnoreCase("true") || s.pvp.equalsIgnoreCase("false")) world.setPVP(Boolean.parseBoolean(s.pvp));
            setFixedTime(level, world);
            limit(world, SpawnCategory.MONSTER, s.spawnLimitMonsters);
            limit(world, SpawnCategory.ANIMAL, s.spawnLimitAnimals);
            limit(world, SpawnCategory.WATER_ANIMAL, s.spawnLimitWaterAnimals);
            limit(world, SpawnCategory.WATER_AMBIENT, s.spawnLimitWaterAmbient);
            limit(world, SpawnCategory.AMBIENT, s.spawnLimitAmbient);
            if (s.ticksPerSpawnMonsters >= 0) world.setTicksPerSpawns(SpawnCategory.MONSTER, s.ticksPerSpawnMonsters);
            if (s.ticksPerSpawnAnimals >= 0) world.setTicksPerSpawns(SpawnCategory.ANIMAL, s.ticksPerSpawnAnimals);
        } catch (final RuntimeException ex) {
            LOGGER.warn("[templates] [{}] could not apply world settings", world.getName(), ex);
        }
    }

    private static void limit(final World world, final SpawnCategory category, final int value) {
        if (value >= 0) {
            world.setSpawnLimit(category, value);
        }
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
