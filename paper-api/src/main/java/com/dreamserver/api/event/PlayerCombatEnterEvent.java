package com.dreamserver.api.event;

import org.bukkit.entity.LivingEntity;
import org.bukkit.entity.Player;
import org.bukkit.event.HandlerList;
import org.bukkit.event.player.PlayerEvent;
import org.jspecify.annotations.NullMarked;

/**
 * A player who was not fighting hits or is hit by a living entity. Check {@link #getOpponent()} for a {@code Player}
 * when only fights between players matter.
 */
@NullMarked
public class PlayerCombatEnterEvent extends PlayerEvent {

    private static final HandlerList HANDLERS = new HandlerList();

    private final LivingEntity opponent;
    private final boolean attacking;

    public PlayerCombatEnterEvent(final Player player, final LivingEntity opponent, final boolean attacking) {
        super(player);
        this.opponent = opponent;
        this.attacking = attacking;
    }

    /** {@return the other side} */
    public LivingEntity getOpponent() {
        return this.opponent;
    }

    /** {@return whether this player hit first} */
    public boolean isAttacking() {
        return this.attacking;
    }

    @Override
    public HandlerList getHandlers() {
        return HANDLERS;
    }

    public static HandlerList getHandlerList() {
        return HANDLERS;
    }
}
