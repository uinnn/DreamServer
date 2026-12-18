package com.dreamserver.entity;

import com.google.common.collect.ImmutableList;
import com.mojang.datafixers.util.Pair;
import java.lang.reflect.Method;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Random;
import java.util.Set;
import java.util.TreeMap;
import java.util.function.Consumer;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.entity.ai.Brain;
import net.minecraft.world.entity.ai.behavior.Behavior;
import net.minecraft.world.entity.ai.behavior.BehaviorControl;
import net.minecraft.world.entity.ai.memory.MemoryModuleType;
import net.minecraft.world.entity.schedule.Activity;
import org.bukkit.support.environment.AllFeatures;
import org.junit.jupiter.api.Test;
import org.mockito.Mockito;

import static org.junit.jupiter.api.Assertions.*;

/** Runs the same scripted behaviours through Brain and through a copy of the vanilla loops and compares every call. */
@AllFeatures
class BrainBehaviorLayoutTest {

    private static final Activity[] ACTIVITIES = {Activity.CORE, Activity.IDLE, Activity.WORK, Activity.PLAY, Activity.REST, Activity.PANIC, Activity.FIGHT};

    /** Deterministic: what it does depends only on its id and how often it was called. */
    private static final class Scripted implements BehaviorControl<LivingEntity> {
        final int id;
        final List<String> log;
        final List<Scripted> all;
        final Consumer<Activity> switchActivity;
        Behavior.Status status = Behavior.Status.STOPPED;
        int calls;

        Scripted(final int id, final List<String> log, final List<Scripted> all, final Consumer<Activity> switchActivity) {
            this.id = id;
            this.log = log;
            this.all = all;
            this.switchActivity = switchActivity;
        }

        @Override public Behavior.Status getStatus() { return this.status; }
        @Override public Set<MemoryModuleType<?>> getRequiredMemories() { return Set.of(); }
        @Override public String debugString() { return "scripted " + this.id; }

        @Override public boolean tryStart(final ServerLevel level, final LivingEntity body, final long timestamp) {
            this.act("start");
            return true;
        }
        @Override public void tickOrStop(final ServerLevel level, final LivingEntity body, final long timestamp) { this.act("tick"); }
        @Override public void doStop(final ServerLevel level, final LivingEntity body, final long timestamp) {
            this.log.add("stop " + this.id);
            this.status = Behavior.Status.STOPPED;
        }

        private void act(final String what) {
            this.log.add(what + " " + this.id);
            final Random random = new Random(this.id * 31L + this.calls++);
            this.status = random.nextBoolean() ? Behavior.Status.RUNNING : Behavior.Status.STOPPED;
            if (random.nextInt(5) == 0) { // a behaviour may change the activity in the middle of the loop...
                this.switchActivity.accept(ACTIVITIES[random.nextInt(ACTIVITIES.length)]);
            }
            if (random.nextInt(5) == 0) { // ...or start and stop another one
                final Scripted other = this.all.get(random.nextInt(this.all.size()));
                other.status = random.nextBoolean() ? Behavior.Status.RUNNING : Behavior.Status.STOPPED;
            }
        }
    }

    /** The vanilla data structures and loops. */
    private static final class Vanilla {
        final Map<Integer, Map<Activity, Set<Scripted>>> byPriority = new TreeMap<>();
        final Set<Activity> active = new HashSet<>(Set.of(Activity.CORE, Activity.IDLE));

        void switchTo(final Activity activity) {
            if (!this.active.contains(activity)) {
                this.active.clear();
                this.active.add(Activity.CORE);
                this.active.add(activity);
            }
        }

        List<Scripted> running() {
            final List<Scripted> running = new ArrayList<>();
            for (final Map<Activity, Set<Scripted>> byActivity : this.byPriority.values()) {
                for (final Set<Scripted> behaviors : byActivity.values()) {
                    for (final Scripted behavior : behaviors) {
                        if (behavior.status == Behavior.Status.RUNNING) running.add(behavior);
                    }
                }
            }
            return running;
        }

        void tick() {
            for (final Map<Activity, Set<Scripted>> byActivity : this.byPriority.values()) {
                for (final Map.Entry<Activity, Set<Scripted>> group : byActivity.entrySet()) {
                    if (this.active.contains(group.getKey())) {
                        for (final Scripted behavior : group.getValue()) {
                            if (behavior.status == Behavior.Status.STOPPED) behavior.tryStart(null, null, 0);
                        }
                    }
                }
            }
            for (final Scripted behavior : this.running()) behavior.tickOrStop(null, null, 0);
        }
    }

    @Test
    void behavesLikeTheVanillaLoops() throws Exception {
        final Method start = Brain.class.getDeclaredMethod("startEachNonRunningBehavior", ServerLevel.class, LivingEntity.class);
        final Method tick = Brain.class.getDeclaredMethod("tickEachRunningBehavior", ServerLevel.class, LivingEntity.class);
        start.setAccessible(true);
        tick.setAccessible(true);
        final ServerLevel level = Mockito.mock(ServerLevel.class);
        int events = 0;
        for (int seed = 0; seed < 200; seed++) {
            final Random random = new Random(seed);
            final Brain<LivingEntity> brain = new Brain<>();
            final Vanilla vanilla = new Vanilla();
            final List<String> brainLog = new ArrayList<>(), vanillaLog = new ArrayList<>();
            final List<Scripted> brainAll = new ArrayList<>(), vanillaAll = new ArrayList<>();
            for (int round = 0; round < 60; round++) {
                if (round % 20 == 0) { // activities can also be added after the brain has already ticked
                    for (final Activity activity : ACTIVITIES) {
                        final ImmutableList.Builder<Pair<Integer, BehaviorControl<LivingEntity>>> pairs = ImmutableList.builder();
                        for (int i = random.nextInt(4); i > 0; i--) {
                            final int id = brainAll.size(), priority = random.nextInt(5);
                            final Scripted mine = new Scripted(id, brainLog, brainAll, brain::setActiveActivityIfPossible);
                            final Scripted theirs = new Scripted(id, vanillaLog, vanillaAll, vanilla::switchTo);
                            brainAll.add(mine);
                            vanillaAll.add(theirs);
                            pairs.add(Pair.of(priority, mine));
                            vanilla.byPriority.computeIfAbsent(priority, key -> new HashMap<>())
                                .computeIfAbsent(activity, key -> new LinkedHashSet<>()).add(theirs);
                        }
                        brain.addActivity(activity, pairs.build(), Set.of(), Set.of());
                    }
                    if (round == 0) {
                        brain.setActiveActivityIfPossible(Activity.IDLE);
                    }
                }
                if (round == 0) assertEquals(vanilla.active, brain.getActiveActivities());
                start.invoke(brain, level, null);
                tick.invoke(brain, level, null);
                vanilla.tick();
                assertEquals(vanillaLog, brainLog, "seed " + seed + " round " + round);
                assertEquals(vanilla.running().stream().map(b -> b.id).toList(),
                    brain.getRunningBehaviors().stream().map(b -> ((Scripted) (Object) b).id).toList());
            }
            events += brainLog.size();
            brain.removeAllBehaviors();
            assertTrue(brain.getRunningBehaviors().isEmpty());
        }
        assertTrue(events > 50_000, "the script barely ran: " + events);
    }
}
