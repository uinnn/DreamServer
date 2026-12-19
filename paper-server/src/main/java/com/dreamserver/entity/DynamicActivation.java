package com.dreamserver.entity;

import com.dreamserver.config.DreamConfig;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.entity.Entity;

/**
 * Dynamic activation of brain (DAB): computes how often a mob runs its expensive AI
 * (goal selection, brain sensors and behaviour starts) from the distance to the nearest player.
 */
public final class DynamicActivation {

    /** How often (in ticks) the nearest-player distance is recomputed per entity. */
    private static final int RECOMPUTE_EVERY = 20;

    private DynamicActivation() {
    }

    /**
     * @return the AI interval in ticks for this entity; 1 means every tick (vanilla behaviour).
     */
    public static int interval(final Entity entity) {
        if (!DreamConfig.dabEnabled) {
            return 1;
        }
        if (entity.dreamDabNextRecompute <= entity.tickCount) {
            entity.dreamDabNextRecompute = entity.tickCount + RECOMPUTE_EVERY;
            entity.dreamDabInterval = compute(entity);
        }
        return entity.dreamDabInterval;
    }

    /** @return true when the expensive AI step should run on this tick. */
    public static boolean shouldRun(final Entity entity) {
        final int interval = interval(entity);
        return interval <= 1 || (entity.tickCount + entity.getId()) % interval == 0;
    }

    private static int compute(final Entity entity) {
        double nearest = Double.MAX_VALUE;
        for (final ServerPlayer player : ((net.minecraft.server.level.ServerLevel) entity.level()).players()) {
            if (player.isSpectator()) {
                continue;
            }
            final double distance = player.distanceToSqr(entity);
            if (distance < nearest) {
                nearest = distance;
            }
        }
        if (nearest <= DreamConfig.dabStartDistanceSquared) {
            return 1;
        }
        final long shifted = nearest >= Long.MAX_VALUE ? Long.MAX_VALUE : ((long) nearest) >> DreamConfig.dabActivationDistanceMod;
        return (int) Math.max(1L, Math.min(shifted, DreamConfig.dabMaxTickInterval));
    }
}
