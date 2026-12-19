package com.dreamserver.api.event;

import org.bukkit.damage.DamageSource;
import org.bukkit.entity.Entity;
import org.bukkit.event.HandlerList;
import org.bukkit.event.entity.EntityEvent;
import org.jspecify.annotations.NullMarked;

/**
 * A living entity was hurt, with the final numbers. {@code EntityDamageEvent} comes before and can still be changed.
 */
@NullMarked
public class EntityDamagedEvent extends EntityEvent {

    private static final HandlerList HANDLERS = new HandlerList();

    private final DamageSource source;
    private final double damage;
    private final double absorbed;
    private final double health;

    public EntityDamagedEvent(final Entity entity, final DamageSource source, final double damage, final double absorbed, final double health) {
        super(entity);
        this.source = source;
        this.damage = damage;
        this.absorbed = absorbed;
        this.health = health;
    }

    /** {@return what hurt it} */
    public DamageSource getSource() {
        return this.source;
    }

    /** {@return the health it lost} */
    public double getDamage() {
        return this.damage;
    }

    /** {@return what yellow hearts took} */
    public double getAbsorbed() {
        return this.absorbed;
    }

    /** {@return the health left; 0 when it dies} */
    public double getHealth() {
        return this.health;
    }

    @Override
    public HandlerList getHandlers() {
        return HANDLERS;
    }

    public static HandlerList getHandlerList() {
        return HANDLERS;
    }
}
