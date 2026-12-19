package com.dreamserver.template;

/** Server-wide settings. Defaults are vanilla/Paper behaviour. */
public final class GlobalSettings {

    public static final GlobalSettings INSTANCE = new GlobalSettings();

    // --- AI ---
    @Setting(value = "ai.dab.enabled", description = "Dynamic activation of brain: far mobs run goal selection/brain less often")
    public boolean dabEnabled = false;
    @Setting(value = "ai.dab.start-distance", description = "Blocks from the nearest player before DAB starts throttling")
    public int dabStartDistance = 12;
    @Setting(value = "ai.dab.max-tick-interval", description = "Largest AI interval in ticks")
    public int dabMaxTickInterval = 20;
    @Setting(value = "ai.dab.activation-dist-mod", description = "interval = distanceSquared >> this value")
    public int dabActivationDistanceMod = 8;

    // --- Pre-generation (/dream pregen) ---
    @Setting(value = "pregen.max-mspt", description = "Pre-generation slows down while the average tick takes longer than this (ms)")
    public int pregenMaxMspt = 40;
    @Setting(value = "pregen.max-in-flight", description = "Pre-generation: most chunks being made at the same time (0 = from the number of processors)")
    public int pregenMaxInFlight = 0;
    @Setting(value = "pregen.auto-resume", description = "A pre-generation that was running goes on by itself after a restart")
    public boolean pregenAutoResume = true;
    @Setting(value = "pregen.pause-with-players", description = "Pre-generation only works while nobody is online")
    public boolean pregenPauseWithPlayers = false;

    // --- Events for plugins (com.dreamserver.api.event) ---
    @Setting(value = "combat.seconds", description = "How long without a hit until PlayerCombatLeaveEvent")
    public int combatSeconds = 10;

    // --- Areas that go back to a model (/dream model) ---
    @Setting(value = "areas.reset-ms-per-tick", description = "Time per tick for bringing areas back; less is smoother, more is faster")
    public int areasMsPerTick = 8;

    // --- Network ---
    @Setting(value = "network.uncompressed-for", description = "Connections that are not compressed: none, loopback (a proxy on this machine) or private (also the local network)")
    public String networkUncompressed = "none";
    @Setting(value = "network.entities.far-distance", description = "Mobs farther than this from every viewer, or seen by nobody, are sent less often (blocks, 0 = off; 32 is a good start)")
    public int networkFarDistance = 0;
    @Setting(value = "network.entities.far-factor", description = "How many times less often far mobs are sent")
    public int networkFarFactor = 2;
    @Setting(value = "network.chunks.look-first", description = "Load and send first the chunks the player is looking at, or moving to when fast (the closest ones always come first)")
    public boolean networkLookFirst = false;
    @Setting(value = "network.chunks.share", description = "Players who need the same unchanged chunk get the same packet, built and compressed once")
    public boolean networkShareChunks = false;
    @Setting(value = "network.chunks.share-seconds", description = "How long a built chunk packet is kept for the next player")
    public int networkShareSeconds = 30;
    @Setting(value = "network.chunks.share-mb", description = "Memory for compressed chunk packets (the built packets use up to the same again)")
    public int networkShareMb = 64;
    @Setting(value = "network.max-kb-per-second", description = "KB per second for each player (0 = no limit, at least 32). Only chunks wait, never movement, combat or chat")
    public int networkMaxKb = 0;
    @Setting(value = "network.particles.max-per-tick", description = "Particle packets one player gets per tick, the rest is not sent (0 = no limit)")
    public int networkParticlesPerTick = 0;
    @Setting(value = "network.sounds.max-per-tick", description = "Sounds one player gets per tick, the rest is not sent (0 = no limit). Music, jukeboxes, voice and interface always play")
    public int networkSoundsPerTick = 0;
    @Setting(value = "network.sounds.skip-same", description = "Do not send the same sound twice in one tick from the same place (2 blocks)")
    public boolean networkSkipSameSounds = false;
    @Setting(value = "network.skip-unchanged", description = "Do not send scoreboard, team and tab updates that repeat what the player already sees")
    public boolean networkSkipUnchanged = false;
    @Setting(value = "network.send-together", description = "Write what was sent to a player in one go as soon as the server thread is free, instead of one write per packet")
    public boolean networkSendTogether = false;
    @Setting(value = "network.compress-once", description = "Chat, scoreboard, tab list and other packets that go to many players are compressed only once")
    public boolean networkCompressOnce = false;
    @Setting(value = "network.join-packets", description = "Packets sent together share one buffer instead of one each; works best with network.send-together")
    public boolean networkJoinPackets = false;
    @Setting(value = "network.locator-bar.every-ticks", description = "Update the locator bar at most once in this many ticks, with the last position, instead of on every movement (0 = every movement; 1 looks the same)")
    public int networkLocatorTicks = 0;
    @Setting(value = "network.slow.wait-over-kb", description = "Chunks wait while a player still has this many KB to receive (0 = off; 1024 is a good start)")
    public int networkSlowWaitKb = 0;
    @Setting(value = "network.slow.drop-over-mb", description = "Disconnect a player with this many MB still to receive, they would fill the memory (0 = off; 32 is a good start)")
    public int networkSlowKickMb = 0;
    @Setting(value = "network.per-address.open", description = "Connections one address may have open (0 = no limit). Not used for this machine or behind a proxy")
    public int networkAddressOpen = 0;
    @Setting(value = "network.per-address.per-minute", description = "Connections one address may open per minute, counting pings of the server list (0 = no limit). Not used for this machine or behind a proxy")
    public int networkAddressPerMinute = 0;

    // --- Storage (region files) ---
    @Setting(value = "storage.fast-deflate", description = "Region 'deflate' uses reused zlib contexts and libdeflate (Linux/macOS); same file format", restart = true)
    public boolean fastDeflate = true;
    @Setting(value = "storage.deflate-level", description = "Deflate level for region files, 1 (fast) to 9 (small); vanilla is 6")
    public int deflateLevel = 6;
    @Setting(value = "storage.zstd-level", description = "zstd level when server.properties region-file-compression=zstd, 1-22")
    public int zstdLevel = 3;
    @Setting(value = "storage.zstd-dictionary", description = "auto (newest trained dictionary), none, or a dictionary id")
    public String zstdDictionary = "auto";
    @Setting(value = "storage.zstd-auto-train", description = "Train a dictionary at startup when zstd is selected and none exists")
    public boolean zstdAutoTrain = true;
    @Setting(value = "storage.container", description = "anvil (vanilla .mca, 4 KiB sectors) or dream (.dreg, no sectors, ~40% smaller); converted at startup", restart = true)
    public String regionContainer = "anvil";
    @Setting(value = "profiler.spark", description = "The Spark profiler that comes with Paper, with its own recording in the background and /spark. false leaves only the Dream Profiler", restart = true)
    public boolean spark = true;
    @Setting(value = "profiler.background.enabled", description = "Dream Profiler: record by itself from the start of the server, lightly and all the time; /dream profiler open shows it")
    public boolean profilerBackground = true;
    @Setting(value = "profiler.background.minutes", description = "Background recording: length of each report; then the next one begins")
    public int profilerBackgroundMinutes = 30;
    @Setting(value = "profiler.background.keep-reports", description = "Background recording: reports kept (separate from profiler.keep-reports)")
    public int profilerBackgroundKeep = 12;
    @Setting(value = "profiler.background.sample-interval-ms", description = "Background recording: CPU sample period in ms")
    public int profilerBackgroundIntervalMs = 20;
    @Setting(value = "profiler.background.exact", description = "Background recording: also time entities, chunks, plugins and packets exactly, like a recording by hand (costs about 2% more)")
    public boolean profilerBackgroundExact = false;
    @Setting(value = "profiler.sample-interval-ms", description = "Dream Profiler: CPU sample period in ms (lower = more detail, more overhead)")
    public int profilerIntervalMs = 10;
    @Setting(value = "profiler.instrument", description = "Dream Profiler: exact timings inside the server while recording (tick stages, entities, block entities, chunks, plugins, chunk IO)")
    public boolean profilerInstrument = true;
    @Setting(value = "profiler.stage-depth", description = "Dream Profiler: how many levels of tick stages are timed (deeper = more detail, more overhead)")
    public int profilerStageDepth = 7;
    @Setting(value = "profiler.instrument-every", description = "Dream Profiler: exact timings on one tick in N (1 = every tick: exact, costs more; 4 = a quarter of the cost, same averages)")
    public int profilerInstrumentEvery = 4;
    @Setting(value = "profiler.max-minutes", description = "Dream Profiler: a session stops by itself after this many minutes")
    public int profilerMaxMinutes = 30;
    @Setting(value = "profiler.keep-reports", description = "Dream Profiler: reports kept in profiler/ (oldest are deleted)")
    public int profilerKeepReports = 30;
    @Setting(value = "profiler.black-box.enabled", description = "Dream Profiler black box: always remembers the last seconds (light recording) and writes a report by itself when the server lags")
    public boolean profilerBoxEnabled = false;
    @Setting(value = "profiler.black-box.spike-ms", description = "Black box: a tick this slow (ms) writes a report (0 = off)")
    public int profilerBoxSpikeMs = 200;
    @Setting(value = "profiler.black-box.freeze-seconds", description = "Black box: a server stuck in one tick for this long writes a report without waiting for the tick to end (0 = off)")
    public int profilerBoxFreezeSeconds = 10;
    @Setting(value = "profiler.black-box.low-tps", description = "Black box: TPS below this for low-tps-seconds in a row writes a report (0 = off)")
    public double profilerBoxLowTps = 15;
    @Setting(value = "profiler.black-box.low-tps-seconds", description = "Black box: how many seconds in a row TPS must stay low")
    public int profilerBoxLowTpsSeconds = 10;
    @Setting(value = "profiler.black-box.seconds-before", description = "Black box: seconds kept from before the lag", restart = true)
    public int profilerBoxSecondsBefore = 60;
    @Setting(value = "profiler.black-box.seconds-after", description = "Black box: seconds recorded after the lag starts", restart = true)
    public int profilerBoxSecondsAfter = 10;
    @Setting(value = "profiler.black-box.deep", description = "Black box: if the lag goes on after the trigger, measure entities, block entities, chunks and plugins exactly until the report closes")
    public boolean profilerBoxDeep = true;
    @Setting(value = "profiler.black-box.sample-interval-ms", description = "Black box: CPU sample period in ms", restart = true)
    public int profilerBoxIntervalMs = 20;
    @Setting(value = "profiler.black-box.cooldown-minutes", description = "Black box: minimum minutes between two reports")
    public int profilerBoxCooldownMinutes = 10;
    @Setting(value = "profiler.black-box.keep-reports", description = "Black box: automatic reports kept (separate from profiler.keep-reports)")
    public int profilerBoxKeepReports = 20;
    @Setting(value = "profiler.black-box.notify", description = "Black box: tell online operators in chat, with the report link")
    public boolean profilerBoxNotify = true;
    @Setting(value = "profiler.web.enabled", description = "Dream Profiler: serve the report viewer from this server (needs a restart)", restart = true)
    public boolean profilerWebEnabled = false;
    @Setting(value = "profiler.web.controls", description = "Dream Profiler: let the viewer start and stop recordings (anyone with the link can do it)")
    public boolean profilerWebControls = false;
    @Setting(value = "profiler.web.edit", description = "Dream Profiler: let the viewer change performance settings in dream.yml, with undo (anyone with the link can do it)")
    public boolean profilerWebEdit = false;
    @Setting(value = "profiler.history.enabled", description = "Dream Profiler history: one summary per minute and a list of what changed (restarts, plugins, settings, lag) in profiler/history")
    public boolean profilerHistoryEnabled = false;
    @Setting(value = "profiler.history.days", description = "Dream Profiler history: days kept (older ones are deleted when the server starts)")
    public int profilerHistoryDays = 30;
    @Setting(value = "profiler.web.bind", description = "Dream Profiler: address of the viewer; 127.0.0.1 = only this machine, 0.0.0.0 = everyone (links need the access token)", restart = true)
    public String profilerWebBind = "127.0.0.1";
    @Setting(value = "profiler.web.game-port", description = "Dream Profiler: open the viewer on the port of the game, for hosts without another port; bind and port are not used then. Not with proxy-protocol", restart = true)
    public boolean profilerWebGamePort = false;
    @Setting(value = "profiler.web.port", description = "Dream Profiler: port of the viewer", restart = true)
    public int profilerWebPort = 8770;
    @Setting(value = "profiler.web.public-url", description = "Dream Profiler: address shown in links, e.g. http://my.host:8770 (default: http://<bind>:<port>)")
    public String profilerWebPublicUrl = "default";
    @Setting(value = "storage.chunk-format", description = "nbt (vanilla) or lucid (binary sections: ~5x faster save, ~9x faster load, -10% disk; needs container: dream)", restart = true)
    public String chunkFormat = "nbt";
    @Setting(value = "storage.save.drop-light", description = "Do not save block/sky light; chunks are relit when they load (smaller files, more CPU on load)")
    public boolean dropLight = false;
    @Setting(value = "storage.save.lean-entities", description = "Do not save entity fields that equal what loading assumes when they are missing (default attributes, zero motion, false flags)")
    public boolean leanEntities = false;
    @Setting(value = "storage.save.drop-heightmaps", description = "Do not save heightmaps; they are recomputed when chunks load")
    public boolean dropHeightmaps = false;
    @Setting(value = "storage.prune-virgin.enabled", description = "At startup, delete never-visited chunks (all 8 neighbours too) so they regenerate from the seed; saves disk, costs worldgen CPU", restart = true)
    public boolean pruneVirginEnabled = false;
    @Setting(value = "storage.prune-virgin.max-inhabited-ticks", description = "A chunk is virgin when players spent at most this many ticks near it (0 = never)")
    public long pruneVirginMaxInhabitedTicks = 0;
    @Setting(value = "storage.prune-virgin.keep-spawn-radius", description = "Chunks within this radius of the world spawn are never pruned")
    public int pruneVirginKeepSpawnRadius = 16;
    @Setting(value = "storage.prune-virgin.max-seconds", description = "Time budget per startup")
    public int pruneVirginMaxSeconds = 120;
    @Setting(value = "storage.cold-tier.enabled", description = "At startup, recompress idle .dreg regions with a high zstd level (smaller files, same load speed)", restart = true)
    public boolean coldTierEnabled = false;
    @Setting(value = "storage.cold-tier.idle-hours", description = "A region is cold when its file was not written for this long")
    public int coldTierIdleHours = 72;
    @Setting(value = "storage.cold-tier.zstd-level", description = "zstd level for cold regions (19 = small; 22 = smallest, much slower)")
    public int coldTierLevel = 19;
    @Setting(value = "storage.cold-tier.max-seconds", description = "Time budget per startup; the rest is done on the next start")
    public int coldTierMaxSeconds = 60;
    @Setting(value = "storage.convert-on-startup", description = "none, deflate or zstd: rewrite every region file to this compression before worlds load", restart = true)
    public String convertOnStartup = "none";
    @Setting(value = "storage.zstd-train-samples", description = "Max chunks sampled when training a dictionary")
    public int zstdTrainSamples = 20000;

        // --- Players ---
    @Setting(value = "players.advancements", description = "Advancement criteria are evaluated and awarded")
    public boolean advancements = true;
    @Setting(value = "players.statistics", description = "Player statistics (/stats, scoreboard criteria) are counted")
    public boolean statistics = true;
    @Setting(value = "players.recipe-unlocks", description = "Recipes are unlocked in the recipe book")
    public boolean recipeUnlocks = true;
    @Setting(value = "players.hunger", description = "Food exhaustion drains hunger")
    public boolean hunger = true;
    @Setting(value = "players.fall-damage", description = "Players take fall damage")
    public boolean playerFallDamage = true;
    @Setting(value = "players.item-durability", description = "Tools, weapons and armour lose durability")
    public boolean itemDurability = true;
    @Setting(value = "players.item-pickup", description = "Players pick up dropped items")
    public boolean itemPickup = true;
    @Setting(value = "players.damage", description = "Players take damage (void and /kill still apply)")
    public boolean playerDamage = true;
    @Setting(value = "players.xp-orbs", description = "Experience orbs are dropped (when false, experience is not dropped)")
    public boolean xpOrbs = true;
}
