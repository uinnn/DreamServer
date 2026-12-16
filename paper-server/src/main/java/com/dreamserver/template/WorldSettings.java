package com.dreamserver.template;

import java.util.ArrayList;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.resources.Identifier;
import net.minecraft.world.entity.EntityType;
import net.minecraft.world.entity.MobCategory;
import net.minecraft.world.level.block.*;
import net.minecraft.world.level.block.entity.BlockEntityType;

/**
 * Per-world settings resolved from the active template. Every toggle defaults to vanilla/Paper
 * behaviour, so the {@code vanilla} template changes nothing. Hot paths read the public fields
 * and the derived lookup tables directly.
 */
public final class WorldSettings {

    // ------------------------------------------------------------------ random ticks
    @Setting(value = "block-ticks.random-ticks", description = "Master switch for all random block ticks")
    public boolean randomTicks = true;
    @Setting(value = "block-ticks.crop-growth", description = "Wheat, carrots, potatoes, beetroot, stems, nether wart, cocoa, berries, pitcher, torchflower")
    public boolean cropGrowth = true;
    @Setting(value = "block-ticks.sapling-growth", description = "Saplings and propagules grow into trees")
    public boolean saplingGrowth = true;
    @Setting(value = "block-ticks.plant-growth", description = "Sugar cane, cactus, bamboo, kelp, vines, chorus, mushrooms, dripleaf")
    public boolean plantGrowth = true;
    @Setting(value = "block-ticks.grass-spread", description = "Grass, mycelium and nylium spread or die")
    public boolean grassSpread = true;
    @Setting(value = "block-ticks.leaf-decay", description = "Leaves without logs decay")
    public boolean leafDecay = true;
    @Setting(value = "block-ticks.ice-and-snow-melt", description = "Ice and snow layers melt near light")
    public boolean iceAndSnowMelt = true;
    @Setting(value = "block-ticks.copper-oxidation", description = "Copper blocks oxidise")
    public boolean copperOxidation = true;
    @Setting(value = "block-ticks.farmland-moisture", description = "Farmland dries out or gets wet")
    public boolean farmlandMoisture = true;
    @Setting(value = "block-ticks.amethyst-growth", description = "Budding amethyst grows buds")
    public boolean amethystGrowth = true;
    @Setting(value = "block-ticks.dripstone", description = "Pointed dripstone grows and drips")
    public boolean dripstone = true;
    @Setting(value = "block-ticks.eggs", description = "Turtle and sniffer eggs hatch")
    public boolean eggs = true;
    @Setting(value = "block-ticks.fluid-random-ticks", description = "Fluid random ticks (lava igniting nearby blocks)")
    public boolean fluidRandomTicks = true;
    @Setting(value = "block-ticks.disabled-blocks", description = "Extra block ids that never receive random ticks")
    public List<String> randomTickDisabledBlocks = new ArrayList<>();

    // ------------------------------------------------------------------ physics
    @Setting(value = "block-physics.water-flow", description = "Water spreads")
    public boolean waterFlow = true;
    @Setting(value = "block-physics.lava-flow", description = "Lava spreads")
    public boolean lavaFlow = true;
    @Setting(value = "block-physics.fire-spread", description = "Fire ages, spreads and burns blocks")
    public boolean fireSpread = true;
    @Setting(value = "block-physics.gravity", description = "Sand, gravel, anvils, concrete powder etc. fall")
    public boolean gravity = true;
    @Setting(value = "block-physics.precipitation-effects", description = "Rain/snow forms snow layers, ice and fills cauldrons")
    public boolean precipitationEffects = true;
    @Setting(value = "block-physics.lightning", description = "Thunderstorms strike lightning")
    public boolean lightning = true;
    @Setting(value = "block-physics.explosion-block-damage", description = "Explosions (TNT, creepers, beds, crystals...) break blocks")
    public boolean explosionBlockDamage = true;
    @Setting(value = "block-physics.farmland-trampling", description = "Jumping on farmland turns it into dirt")
    public boolean farmlandTrampling = true;
    @Setting(value = "block-physics.coral-death", description = "Coral dies out of water")
    public boolean coralDeath = true;

    // ------------------------------------------------------------------ block entities
    @Setting(value = "block-entities.ticking", description = "Master switch for block entity ticking")
    public boolean blockEntityTicking = true;
    @Setting(value = "block-entities.hoppers", description = "Hoppers tick (move items)")
    public boolean hoppers = true;
    @Setting(value = "block-entities.furnaces", description = "Furnaces, blast furnaces and smokers tick")
    public boolean furnaces = true;
    @Setting(value = "block-entities.brewing-stands", description = "Brewing stands tick")
    public boolean brewingStands = true;
    @Setting(value = "block-entities.beacons", description = "Beacons tick (effects)")
    public boolean beacons = true;
    @Setting(value = "block-entities.spawners", description = "Mob spawners tick")
    public boolean spawners = true;
    @Setting(value = "block-entities.campfires", description = "Campfires tick (cooking)")
    public boolean campfires = true;
    @Setting(value = "block-entities.disabled-ticking", description = "Extra block entity type ids that never tick")
    public List<String> disabledBlockEntityTicking = new ArrayList<>();
    @Setting(value = "block-entities.decorative-types", description = "Block entity type ids that are always decorative (no tick, no container)")
    public List<String> decorativeTypes = new ArrayList<>();

    // ------------------------------------------------------------------ entity AI
    @Setting(value = "entities.ai.monsters", description = "Hostile mobs run AI")
    public boolean aiMonsters = true;
    @Setting(value = "entities.ai.animals", description = "Passive land animals run AI")
    public boolean aiAnimals = true;
    @Setting(value = "entities.ai.ambient", description = "Ambient mobs (bats) run AI")
    public boolean aiAmbient = true;
    @Setting(value = "entities.ai.water", description = "Water mobs run AI")
    public boolean aiWater = true;
    @Setting(value = "entities.ai.villagers", description = "Villagers and wandering traders run AI")
    public boolean aiVillagers = true;
    @Setting(value = "entities.ai.golems", description = "Iron and snow golems run AI")
    public boolean aiGolems = true;
    @Setting(value = "entities.ai.disabled-types", description = "Extra entity type ids without AI")
    public List<String> aiDisabledTypes = new ArrayList<>();

    // ------------------------------------------------------------------ spawning
    @Setting(value = "entities.spawning.monsters", description = "Natural spawning of monsters")
    public boolean spawnMonsters = true;
    @Setting(value = "entities.spawning.animals", description = "Natural spawning of animals")
    public boolean spawnAnimals = true;
    @Setting(value = "entities.spawning.ambient", description = "Natural spawning of ambient mobs")
    public boolean spawnAmbient = true;
    @Setting(value = "entities.spawning.water", description = "Natural spawning of water mobs and axolotls")
    public boolean spawnWater = true;
    @Setting(value = "entities.spawning.disabled-types", description = "Entity type ids that never spawn naturally")
    public List<String> spawnDisabledTypes = new ArrayList<>();

    // ------------------------------------------------------------------ anti-lag limits
    @Setting(value = "entities.limits.items-per-chunk", description = "Max dropped items in one chunk; extra drops are discarded (-1 = no limit)")
    public int itemsPerChunk = -1;
    @Setting(value = "entities.limits.xp-orbs-per-chunk", description = "Max experience orbs in one chunk (-1 = no limit)")
    public int xpOrbsPerChunk = -1;
    @Setting(value = "entities.limits.mobs-per-chunk", description = "Max mobs in one chunk for natural spawns, breeding, spawners, eggs (-1 = no limit)")
    public int mobsPerChunk = -1;

    // ------------------------------------------------------------------ entity behaviour
    @Setting(value = "entities.breeding", description = "Animals can fall in love and breed")
    public boolean breeding = true;
    @Setting(value = "entities.chicken-eggs", description = "Chickens lay eggs")
    public boolean chickenEggs = true;
    @Setting(value = "entities.sheep-eat-grass", description = "Sheep eat grass")
    public boolean sheepEatGrass = true;
    @Setting(value = "entities.enderman-block-pickup", description = "Endermen pick up and place blocks")
    public boolean endermanBlockPickup = true;
    @Setting(value = "entities.push", description = "Living entities push each other")
    public boolean push = true;
    @Setting(value = "entities.portal-travel", description = "Non-player entities (mobs, items, minecarts) can travel through portals")
    public boolean entityPortalTravel = true;
    @Setting(value = "entities.mob-fall-damage", description = "Mobs take fall damage")
    public boolean mobFallDamage = true;

    // ------------------------------------------------------------------ world
    @Setting(value = "world.block-drops", description = "Broken blocks drop items")
    public boolean blockDrops = true;
    @Setting(value = "world.weather-cycle", description = "Weather changes over time")
    public boolean weatherCycle = true;
    @Setting(value = "world.nether-portals", description = "Nether portals can be lit and used")
    public boolean netherPortals = true;
    @Setting(value = "world.end-portals", description = "End portals and gateways teleport")
    public boolean endPortals = true;
    @Setting(value = "world.spawners.phantoms", description = "Phantoms spawn over sleepless players")
    public boolean phantomSpawner = true;
    @Setting(value = "world.spawners.patrols", description = "Pillager patrols spawn")
    public boolean patrolSpawner = true;
    @Setting(value = "world.spawners.wandering-traders", description = "Wandering traders spawn")
    public boolean wanderingTraderSpawner = true;
    @Setting(value = "world.spawners.cats", description = "Cats spawn in villages and swamp huts")
    public boolean catSpawner = true;
    @Setting(value = "world.spawners.village-sieges", description = "Zombie sieges attack villages at night")
    public boolean villageSieges = true;
    @Setting(value = "world.raids", description = "Raids run (bad omen triggers them)")
    public boolean raids = true;
    @Setting(value = "world.view-distance", description = "Per-world view distance in chunks (-1 = server default)")
    public int viewDistance = -1;
    @Setting(value = "world.simulation-distance", description = "Per-world simulation distance in chunks (-1 = server default)")
    public int simulationDistance = -1;
    @Setting(value = "world.difficulty", description = "peaceful, easy, normal, hard or default (unchanged)")
    public String difficulty = "default";
    @Setting(value = "world.pvp", description = "true, false or default (server.properties)")
    public String pvp = "default";
    @Setting(value = "world.fixed-time", description = "Locks the time of day to this tick (0-24000), -1 = normal day cycle")
    public int fixedTime = -1;
    @Setting(value = "world.spawn-limits.monsters", description = "Max monsters per player mob cap (-1 = default)")
    public int spawnLimitMonsters = -1;
    @Setting(value = "world.spawn-limits.animals", description = "Max animals per player mob cap (-1 = default)")
    public int spawnLimitAnimals = -1;
    @Setting(value = "world.spawn-limits.water-animals", description = "Max water animals (-1 = default)")
    public int spawnLimitWaterAnimals = -1;
    @Setting(value = "world.spawn-limits.water-ambient", description = "Max water ambient mobs (fish) (-1 = default)")
    public int spawnLimitWaterAmbient = -1;
    @Setting(value = "world.spawn-limits.ambient", description = "Max ambient mobs (bats) (-1 = default)")
    public int spawnLimitAmbient = -1;
    @Setting(value = "world.ticks-per-spawn.monsters", description = "Ticks between monster spawn attempts (-1 = default)")
    public int ticksPerSpawnMonsters = -1;
    @Setting(value = "world.ticks-per-spawn.animals", description = "Ticks between animal spawn attempts (-1 = default)")
    public int ticksPerSpawnAnimals = -1;
    @Setting(value = "world.disabled-structures", description = "Structure ids that are never generated in new chunks", restart = true)
    public List<String> disabledStructures = new ArrayList<>();

    // ------------------------------------------------------------------ gamerules (applied on load and reload)
    /** gamerules.<name>: value, applied to the world. */
    public final Map<String, Object> gamerules = new LinkedHashMap<>();

    /** Set once the Bukkit-level world settings were applied (first tick after load or reload). */
    public boolean runtimeApplied;
    /** The world has no clock (nether/end): world.fixed-time is ignored there. */
    public boolean fixedTimeUnsupported;

    // ------------------------------------------------------------------ derived lookups
    /** Indexed by block id: true when random ticks are disabled for that block. */
    public boolean[] randomTickDisabled = new boolean[0];
    /** Indexed by block id: true when scheduled ticks are disabled (fire, gravity, coral). */
    public boolean[] scheduledTickDisabled = new boolean[0];
    public final Set<BlockEntityType<?>> tickDisabledTypes = new HashSet<>();
    public final Set<BlockEntityType<?>> decorativeBlockEntityTypes = new HashSet<>();
    public final Set<EntityType<?>> aiDisabledEntityTypes = new HashSet<>();
    public final Set<EntityType<?>> spawnDisabledEntityTypes = new HashSet<>();
    public final Set<Identifier> disabledStructureIds = new HashSet<>();

    /** Rebuilds the lookup tables after the fields were set. */
    void rebuild(final List<String> warnings) {
        final boolean[] disabled = new boolean[BuiltInRegistries.BLOCK.size()];
        for (final Block block : BuiltInRegistries.BLOCK) {
            disabled[BuiltInRegistries.BLOCK.getId(block)] = !this.randomTicks || !this.allowsRandomTick(block);
        }
        for (final String id : this.randomTickDisabledBlocks) {
            final Identifier key = Identifier.tryParse(id);
            if (key == null || !BuiltInRegistries.BLOCK.containsKey(key)) {
                warnings.add("block-ticks.disabled-blocks: unknown block " + id);
                continue;
            }
            disabled[BuiltInRegistries.BLOCK.getId(BuiltInRegistries.BLOCK.getValue(key))] = true;
        }
        this.randomTickDisabled = disabled;
        final boolean[] scheduled = new boolean[BuiltInRegistries.BLOCK.size()];
        for (final Block block : BuiltInRegistries.BLOCK) {
            scheduled[BuiltInRegistries.BLOCK.getId(block)] =
                (!this.fireSpread && block instanceof FireBlock)
                || (!this.gravity && block instanceof FallingBlock)
                || (!this.coralDeath && (block instanceof BaseCoralPlantTypeBlock || block instanceof CoralBlock));
        }
        this.scheduledTickDisabled = scheduled;

        this.tickDisabledTypes.clear();
        if (!this.hoppers) this.tickDisabledTypes.add(net.minecraft.world.level.block.entity.BlockEntityTypes.HOPPER);
        if (!this.furnaces) {
            this.tickDisabledTypes.add(net.minecraft.world.level.block.entity.BlockEntityTypes.FURNACE);
            this.tickDisabledTypes.add(net.minecraft.world.level.block.entity.BlockEntityTypes.BLAST_FURNACE);
            this.tickDisabledTypes.add(net.minecraft.world.level.block.entity.BlockEntityTypes.SMOKER);
        }
        if (!this.brewingStands) this.tickDisabledTypes.add(net.minecraft.world.level.block.entity.BlockEntityTypes.BREWING_STAND);
        if (!this.beacons) this.tickDisabledTypes.add(net.minecraft.world.level.block.entity.BlockEntityTypes.BEACON);
        if (!this.spawners) this.tickDisabledTypes.add(net.minecraft.world.level.block.entity.BlockEntityTypes.MOB_SPAWNER);
        if (!this.campfires) this.tickDisabledTypes.add(net.minecraft.world.level.block.entity.BlockEntityTypes.CAMPFIRE);
        resolveBlockEntityTypes(this.disabledBlockEntityTicking, this.tickDisabledTypes, "block-entities.disabled-ticking", warnings);
        this.decorativeBlockEntityTypes.clear();
        resolveBlockEntityTypes(this.decorativeTypes, this.decorativeBlockEntityTypes, "block-entities.decorative-types", warnings);

        this.aiDisabledEntityTypes.clear();
        resolveEntityTypes(this.aiDisabledTypes, this.aiDisabledEntityTypes, "entities.ai.disabled-types", warnings);
        this.spawnDisabledEntityTypes.clear();
        resolveEntityTypes(this.spawnDisabledTypes, this.spawnDisabledEntityTypes, "entities.spawning.disabled-types", warnings);

        this.disabledStructureIds.clear();
        for (final String id : this.disabledStructures) {
            final Identifier key = Identifier.tryParse(id);
            if (key == null) {
                warnings.add("world.disabled-structures: invalid id " + id);
            } else {
                this.disabledStructureIds.add(key);
            }
        }
    }

    private boolean allowsRandomTick(final Block block) {
        if (block instanceof CropBlock || block instanceof StemBlock || block instanceof NetherWartBlock || block instanceof CocoaBlock
            || block instanceof SweetBerryBushBlock || block instanceof PitcherCropBlock) {
            return this.cropGrowth;
        }
        if (block instanceof SaplingBlock || block instanceof MangrovePropaguleBlock) {
            return this.saplingGrowth;
        }
        if (block instanceof SugarCaneBlock || block instanceof CactusBlock || block instanceof BambooStalkBlock || block instanceof BambooSaplingBlock
            || block instanceof GrowingPlantHeadBlock || block instanceof VineBlock || block instanceof ChorusFlowerBlock || block instanceof MushroomBlock
            || block instanceof BigDripleafStemBlock || block instanceof CaveVinesBlock) {
            return this.plantGrowth;
        }
        if (block instanceof SpreadingSnowyBlock || block instanceof NyliumBlock) {
            return this.grassSpread;
        }
        if (block instanceof LeavesBlock) {
            return this.leafDecay;
        }
        if (block instanceof IceBlock || block instanceof SnowLayerBlock || block instanceof FrostedIceBlock) {
            return this.iceAndSnowMelt;
        }
        if (block instanceof WeatheringCopper) {
            return this.copperOxidation;
        }
        if (block instanceof FarmlandBlock) {
            return this.farmlandMoisture;
        }
        if (block instanceof BuddingAmethystBlock) {
            return this.amethystGrowth;
        }
        if (block instanceof PointedDripstoneBlock) {
            return this.dripstone;
        }
        if (block instanceof TurtleEggBlock || block instanceof SnifferEggBlock) {
            return this.eggs;
        }
        return true;
    }

    private static void resolveBlockEntityTypes(final List<String> ids, final Set<BlockEntityType<?>> into, final String key, final List<String> warnings) {
        for (final String id : ids) {
            final Identifier parsed = Identifier.tryParse(id);
            if (parsed == null || !BuiltInRegistries.BLOCK_ENTITY_TYPE.containsKey(parsed)) {
                warnings.add(key + ": unknown block entity type " + id);
                continue;
            }
            into.add(BuiltInRegistries.BLOCK_ENTITY_TYPE.getValue(parsed));
        }
    }

    private static void resolveEntityTypes(final List<String> ids, final Set<EntityType<?>> into, final String key, final List<String> warnings) {
        for (final String id : ids) {
            final Identifier parsed = Identifier.tryParse(id);
            if (parsed == null || !BuiltInRegistries.ENTITY_TYPE.containsKey(parsed)) {
                warnings.add(key + ": unknown entity type " + id);
                continue;
            }
            into.add(BuiltInRegistries.ENTITY_TYPE.getValue(parsed));
        }
    }

    // ------------------------------------------------------------------ hot path helpers
    public boolean isRandomTickDisabled(final Block block) {
        final int id = BuiltInRegistries.BLOCK.getId(block);
        return id >= 0 && id < this.randomTickDisabled.length && this.randomTickDisabled[id];
    }

    public boolean allowsCustomSpawner(final net.minecraft.world.level.CustomSpawner spawner) {
        if (spawner instanceof net.minecraft.world.level.levelgen.PhantomSpawner) return this.phantomSpawner;
        if (spawner instanceof net.minecraft.world.level.levelgen.PatrolSpawner) return this.patrolSpawner;
        if (spawner instanceof net.minecraft.world.entity.npc.wanderingtrader.WanderingTraderSpawner) return this.wanderingTraderSpawner;
        if (spawner instanceof net.minecraft.world.entity.npc.CatSpawner) return this.catSpawner;
        if (spawner instanceof net.minecraft.world.entity.ai.village.VillageSiege) return this.villageSieges;
        return true;
    }

    public boolean isScheduledTickDisabled(final Block block) {
        final int id = BuiltInRegistries.BLOCK.getId(block);
        return id >= 0 && id < this.scheduledTickDisabled.length && this.scheduledTickDisabled[id];
    }

    public boolean allowsFluidFlow(final net.minecraft.world.level.material.Fluid fluid) {
        if (fluid instanceof net.minecraft.world.level.material.WaterFluid) return this.waterFlow;
        if (fluid instanceof net.minecraft.world.level.material.LavaFluid) return this.lavaFlow;
        return true;
    }

    /** Whether block entities of this type get a ticker. */
    public boolean ticks(final BlockEntityType<?> type) {
        return this.blockEntityTicking && (this.tickDisabledTypes.isEmpty() || !this.tickDisabledTypes.contains(type));
    }

    public boolean hasAi(final net.minecraft.world.entity.Mob mob) {
        final EntityType<?> type = mob.getType();
        if (!this.aiDisabledEntityTypes.isEmpty() && this.aiDisabledEntityTypes.contains(type)) {
            return false;
        }
        if (mob instanceof net.minecraft.world.entity.npc.villager.AbstractVillager) {
            return this.aiVillagers;
        }
        if (mob instanceof net.minecraft.world.entity.animal.golem.AbstractGolem) {
            return this.aiGolems;
        }
        return switch (type.getCategory()) {
            case MONSTER -> this.aiMonsters;
            case CREATURE -> this.aiAnimals;
            case AMBIENT -> this.aiAmbient;
            case WATER_CREATURE, WATER_AMBIENT, UNDERGROUND_WATER_CREATURE, AXOLOTLS -> this.aiWater;
            default -> true;
        };
    }

    public boolean allowsNaturalSpawn(final MobCategory category) {
        return switch (category) {
            case MONSTER -> this.spawnMonsters;
            case CREATURE -> this.spawnAnimals;
            case AMBIENT -> this.spawnAmbient;
            case WATER_CREATURE, WATER_AMBIENT, UNDERGROUND_WATER_CREATURE, AXOLOTLS -> this.spawnWater;
            default -> true;
        };
    }
}
