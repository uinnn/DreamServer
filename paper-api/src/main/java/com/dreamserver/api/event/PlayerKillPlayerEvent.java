package com.dreamserver.api.event;

import java.util.Map;
import org.bukkit.entity.Player;
import org.bukkit.event.HandlerList;
import org.bukkit.event.player.PlayerEvent;
import org.bukkit.inventory.ItemStack;
import org.jspecify.annotations.NullMarked;

/**
 * A player killed another one. {@link #getPlayer()} is the killer. Called after {@code PlayerDeathEvent}, and not when
 * that was cancelled.
 */
@NullMarked
public class PlayerKillPlayerEvent extends PlayerEvent {

    private static final HandlerList HANDLERS = new HandlerList();

    private final Player victim;
    private final ItemStack weapon;
    private final double distance;
    private final double damage;
    private final Map<Player, Double> assists;

    public PlayerKillPlayerEvent(final Player player, final Player victim, final ItemStack weapon, final double distance, final double damage, final Map<Player, Double> assists) {
        super(player);
        this.victim = victim;
        this.weapon = weapon;
        this.distance = distance;
        this.damage = damage;
        this.assists = assists;
    }

    /** {@return who died} */
    public Player getVictim() {
        return this.victim;
    }

    /** {@return what the killer holds} */
    public ItemStack getWeapon() {
        return this.weapon.clone();
    }

    /** {@return how far apart they were, in blocks} */
    public double getDistance() {
        return this.distance;
    }

    /** {@return what the killer did to the victim in this fight} */
    public double getDamage() {
        return this.damage;
    }

    /** {@return other players who hit the victim in the last 15 seconds, with their damage} */
    public Map<Player, Double> getAssists() {
        return this.assists;
    }

    @Override
    public HandlerList getHandlers() {
        return HANDLERS;
    }

    public static HandlerList getHandlerList() {
        return HANDLERS;
    }
}
