package com.dreamserver.entity;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Set;
import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.entity.ai.behavior.Behavior;
import net.minecraft.world.entity.ai.behavior.BehaviorControl;
import net.minecraft.world.entity.schedule.Activity;

/**
 * Flat copy of a brain's priority -> activity -> behaviours maps, in the exact order the maps iterate.
 * A brain reads them twice per tick but only changes them when an activity is added.
 * Each group is one (priority, activity) pair: vanilla checks whether the activity is active once per group,
 * right before running it, so the grouping has to be kept.
 */
public final class BehaviorLayout<E extends LivingEntity> {

    public final Activity[] activities;
    public final BehaviorControl<? super E>[][] behaviors;

    @SuppressWarnings("unchecked")
    public BehaviorLayout(final Map<Integer, Map<Activity, Set<BehaviorControl<? super E>>>> byPriority) {
        final List<Activity> activities = new ArrayList<>();
        final List<BehaviorControl<? super E>[]> behaviors = new ArrayList<>();
        for (final Map<Activity, Set<BehaviorControl<? super E>>> byActivity : byPriority.values()) {
            for (final Map.Entry<Activity, Set<BehaviorControl<? super E>>> group : byActivity.entrySet()) {
                activities.add(group.getKey());
                behaviors.add(group.getValue().toArray(new BehaviorControl[0]));
            }
        }
        this.activities = activities.toArray(new Activity[0]);
        this.behaviors = behaviors.toArray(new BehaviorControl[0][]);
    }

    public void collectRunning(final List<BehaviorControl<? super E>> into) {
        for (final BehaviorControl<? super E>[] group : this.behaviors) {
            for (final BehaviorControl<? super E> behavior : group) {
                if (behavior.getStatus() == Behavior.Status.RUNNING) {
                    into.add(behavior);
                }
            }
        }
    }
}
