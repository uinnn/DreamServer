package com.dreamserver.api.event;

import com.destroystokyo.paper.entity.ai.GoalKey;
import org.bukkit.entity.Entity;
import org.bukkit.entity.Mob;
import org.bukkit.event.HandlerList;
import org.bukkit.event.entity.EntityEvent;
import org.jspecify.annotations.NullMarked;

/**
 * A mob begins to do something else: to stroll, to attack, to look at a player. Villagers, piglins and other mobs with
 * a memory do not use goals for most of what they do. There can be many per tick.
 */
@NullMarked
public class MobGoalStartEvent extends EntityEvent {

    private static final HandlerList HANDLERS = new HandlerList();

    private final GoalKey<Mob> goal;

    public MobGoalStartEvent(final Entity entity, final GoalKey<Mob> goal) {
        super(entity);
        this.goal = goal;
    }

    /** {@return what it begins to do} */
    public GoalKey<Mob> getGoal() {
        return this.goal;
    }

    @Override
    public HandlerList getHandlers() {
        return HANDLERS;
    }

    public static HandlerList getHandlerList() {
        return HANDLERS;
    }
}
