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
