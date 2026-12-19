package com.dreamserver.template;

import java.io.File;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.util.LinkedHashMap;
import java.util.Map;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/** Templates shipped with DreamServer. Written to templates/ only when missing, so edits are kept. */
final class BuiltinTemplates {

    private static final Logger LOGGER = LoggerFactory.getLogger("DreamServer");
    private static final Map<String, String> TEMPLATES = new LinkedHashMap<>();

    static {
        TEMPLATES.put("vanilla", """
            name: Vanilla
            description: Reference template. Changes nothing; every other template builds on top of it.
            settings: {}
            """);
        TEMPLATES.put("survival", """
            name: Survival
            description: Vanilla gameplay with performance features that keep behaviour intact near players.
            extends: vanilla
            settings:
              ai:
                dab:
                  enabled: true
            """);
        TEMPLATES.put("performance", """
            name: Performance
            description: Survival tuned for large servers. Gameplay stays survival; redstone uses Alternate Current.
            extends: survival
            settings:
              paper-world:
                misc:
                  redstone-implementation: alternate-current
                  update-pathfinding-on-block-update: false
                collisions:
                  max-entity-collisions: 2
                entities:
                  armor-stands:
                    do-collision-entity-lookups: false
                  behavior:
                    merge-radius:
                      item: 2.5
                      experience: 4.0
                tick-rates:
                  mob-spawner: 2
                  grass-spread: 4
                  container-update: 1
              entities:
                portal-travel: true
                limits:
                  items-per-chunk: 400
                  xp-orbs-per-chunk: 100
                  mobs-per-chunk: 120
            """);
        TEMPLATES.put("skyblock", """
            name: Skyblock
            description: Islands. Fluids stay on (cobblestone generators), no structures, no weather effects.
            extends: survival
            settings:
              world:
                weather-cycle: false
                disabled-structures: []
              block-physics:
                precipitation-effects: false
                lightning: false
              block-ticks:
                ice-and-snow-melt: false
                dripstone: false
            worlds:
              world_nether:
                entities:
                  spawning:
                    monsters: true
            """);
        TEMPLATES.put("prison", """
            name: Prison
            description: Mines and plots. No growth, no fluids, no natural spawning, no advancements.
            extends: vanilla
            settings:
              ai:
                dab:
                  enabled: true
              block-ticks:
                random-ticks: false
              block-physics:
                water-flow: false
                lava-flow: false
                fire-spread: false
                gravity: false
                precipitation-effects: false
                lightning: false
                coral-death: false
              entities:
                spawning:
                  monsters: false
                  animals: false
                  ambient: false
                  water: false
                breeding: false
                enderman-block-pickup: false
              world:
                weather-cycle: false
                nether-portals: false
                end-portals: false
              players:
                advancements: false
                statistics: false
                recipe-unlocks: false
              paper-world:
                misc:
                  update-pathfinding-on-block-update: false
                collisions:
                  max-entity-collisions: 2
                entities:
                  armor-stands:
                    tick: false
                    do-collision-entity-lookups: false
                  spawning:
                    item-despawn-rate: 1200
            """);
        TEMPLATES.put("rankup", """
            name: Rankup
            description: Prison with player progression; keeps hunger off and tools unbreakable.
            extends: prison
            settings:
              players:
                hunger: false
                item-durability: false
            """);
        TEMPLATES.put("creative", """
            name: Creative
            description: Building server. Nothing grows, burns, falls or spawns by itself.
            extends: vanilla
            settings:
              block-ticks:
                random-ticks: false
              block-physics:
                fire-spread: false
                gravity: false
                lightning: false
                precipitation-effects: false
              entities:
                spawning:
                  monsters: false
                  animals: false
                  ambient: false
                  water: false
              world:
                weather-cycle: false
              players:
                advancements: false
                hunger: false
                fall-damage: false
            """);
        TEMPLATES.put("minigame", """
            name: Minigame
            description: Frozen arenas. Mobs are placed by plugins and have no AI unless the game enables it.
            extends: creative
            settings:
              block-physics:
                water-flow: false
                lava-flow: false
              block-entities:
                hoppers: false
                furnaces: false
                brewing-stands: false
                spawners: false
              entities:
                breeding: false
                chicken-eggs: false
                sheep-eat-grass: false
                enderman-block-pickup: false
              world:
                nether-portals: false
                end-portals: false
              players:
                statistics: false
                recipe-unlocks: false
                item-durability: false
                xp-orbs: false
            """);
        TEMPLATES.put("lobby", """
            name: Lobby
            description: The absolute minimum. Nothing ticks, moves, spawns or changes by itself.
            extends: minigame
            settings:
              block-entities:
                ticking: false
              entities:
                ai:
                  monsters: false
                  animals: false
                  ambient: false
                  water: false
                  villagers: false
                  golems: false
                push: false
              players:
                fall-damage: false
                damage: false
                item-pickup: false
              world:
                block-drops: false
                fixed-time: 6000
                difficulty: peaceful
              paper-world:
                entities:
                  armor-stands:
                    tick: false
                    do-collision-entity-lookups: false
            """);
    }

    private BuiltinTemplates() {
    }

    static void writeMissing(final File directory) {
        if (!directory.isDirectory() && !directory.mkdirs()) {
            LOGGER.warn("Could not create {}", directory);
            return;
        }
        for (final Map.Entry<String, String> entry : TEMPLATES.entrySet()) {
            final File file = new File(directory, entry.getKey() + ".yml");
            if (file.exists()) {
                continue;
            }
            try {
                Files.writeString(file.toPath(), "# Built-in DreamServer template. Edit freely: it is never overwritten once it exists.\n"
                    + "# Copy it to a new file to make your own template (extends: <name> inherits from another one).\n" + entry.getValue(), StandardCharsets.UTF_8);
            } catch (final IOException ex) {
                LOGGER.warn("Could not write {}", file, ex);
            }
        }
    }
}
