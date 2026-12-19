package com.dreamserver.event;

import com.dreamserver.api.event.*;
import com.dreamserver.template.GlobalSettings;
import java.lang.management.GarbageCollectorMXBean;
import java.lang.management.ManagementFactory;
import java.util.IdentityHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import net.minecraft.core.BlockPos;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.tags.DamageTypeTags;
import net.minecraft.world.InteractionHand;
import net.minecraft.world.damagesource.DamageSource;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.EntityReference;
import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.entity.Mob;
import net.minecraft.world.entity.OwnableEntity;
import net.minecraft.world.entity.TamableAnimal;
import net.minecraft.world.entity.ai.goal.Goal;
import net.minecraft.world.entity.ai.village.ReputationEventType;
import net.minecraft.world.entity.item.ItemEntity;
import net.minecraft.world.entity.npc.villager.Villager;
import net.minecraft.world.entity.projectile.Projectile;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.level.block.state.BlockState;
import org.bukkit.Bukkit;
import org.bukkit.Location;
import org.bukkit.craftbukkit.CraftEquipmentSlot;
import org.bukkit.craftbukkit.block.CraftBlock;
import org.bukkit.craftbukkit.damage.CraftDamageSource;
import org.bukkit.craftbukkit.inventory.CraftItemStack;
import org.bukkit.event.Event;
import org.bukkit.event.HandlerList;
import org.jspecify.annotations.Nullable;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * Where the game calls the events of {@code com.dreamserver.api.event}. Every method first asks whether a plugin listens, so
 * that an event nobody wants costs next to nothing. Server thread only.
 */
public final class Events {

    private static final Logger LOGGER = LoggerFactory.getLogger("DreamServer");

    private Events() {
    }

    static boolean on(final HandlerList handlers) {
        return handlers.getRegisteredListeners().length > 0;
    }

    private static void call(final Event event) {
        Bukkit.getPluginManager().callEvent(event);
    }

    // ------------------------------------------------------------------ players

    /** False: the player has to stay. */
    public static boolean movesBlock(final ServerPlayer player, final double fromX, final double fromY, final double fromZ, final double x, final double y, final double z) {
        if (!on(PlayerMoveBlockEvent.getHandlerList())) return true;
        if (Math.floor(fromX) == Math.floor(x) && Math.floor(fromY) == Math.floor(y) && Math.floor(fromZ) == Math.floor(z)) return true;
        final org.bukkit.World world = player.level().getWorld();
        return new PlayerMoveBlockEvent(player.getBukkitEntity(), new Location(world, fromX, fromY, fromZ, player.getYRot(), player.getXRot()), new Location(world, x, y, z, player.getYRot(), player.getXRot())).callEvent();
    }

    public static void joined(final ServerPlayer player) {
        if (on(PlayerFirstJoinEvent.getHandlerList()) && !player.getBukkitEntity().hasPlayedBefore()) call(new PlayerFirstJoinEvent(player.getBukkitEntity()));
    }

    /** False: do not begin. */
    public static boolean startsUsing(final ServerPlayer player, final ItemStack item, final InteractionHand hand) {
        if (!on(PlayerStartUsingItemEvent.getHandlerList()) || new PlayerStartUsingItemEvent(player.getBukkitEntity(), CraftItemStack.asBukkitCopy(item), CraftEquipmentSlot.getHand(hand)).callEvent()) return true;
        player.resyncUsingItem(player);
        return false;
    }

    // ------------------------------------------------------------------ fighting

    private static EntityHealthChangeEvent.Reason healthReason = EntityHealthChangeEvent.Reason.OTHER;

    public static void setHealth(final LivingEntity entity, final float health, final boolean damage) {
        healthReason = damage ? EntityHealthChangeEvent.Reason.DAMAGE : EntityHealthChangeEvent.Reason.HEAL;
        try {
            entity.setHealth(health);
        } finally {
            healthReason = EntityHealthChangeEvent.Reason.OTHER;
        }
    }

    public static boolean healthWatched() {
        return on(EntityHealthChangeEvent.getHandlerList());
    }

    public static void healthChanged(final LivingEntity entity, final float before) {
        final float now = entity.getHealth();
        if (now == before) return;
        final EntityHealthChangeEvent.Reason reason = healthReason;
        healthReason = EntityHealthChangeEvent.Reason.OTHER; // what a plugin does in the event is something else
        call(new EntityHealthChangeEvent(entity.getBukkitEntity(), before, now, reason));
    }

    public static void damaged(final LivingEntity entity, final DamageSource source, final float damage, final float absorbed) {
        if (source.getEntity() instanceof final LivingEntity attacker && attacker != entity) {
            if (attacker instanceof final ServerPlayer player) PlayerWatch.of(player).fights(entity, true);
            if (entity instanceof final ServerPlayer player) PlayerWatch.of(player).hit(attacker, damage + absorbed);
        }
        if (on(EntityDamagedEvent.getHandlerList())) call(new EntityDamagedEvent(entity.getBukkitEntity(), new CraftDamageSource(source), damage, absorbed, Math.max(0, entity.getHealth())));
    }

    public static void blocked(final LivingEntity entity, final DamageSource source, final float amount) {
        if (amount <= 0 || !on(ShieldBlockEvent.getHandlerList())) return;
        final ItemStack shield = entity.getUseItem();
        call(new ShieldBlockEvent(entity.getBukkitEntity(), new CraftDamageSource(source), amount, CraftItemStack.asBukkitCopy(shield)));
    }

    /** After the events that can still cancel it. */
    public static void died(final LivingEntity entity, final DamageSource source) {
        if (entity instanceof final ServerPlayer player) PlayerWatch.of(player).died(source);
        else if (entity instanceof final OwnableEntity pet && pet.getOwnerReference() != null && on(PetDeathEvent.getHandlerList())) call(new PetDeathEvent(entity.getBukkitEntity(), pet.getOwnerReference().getUUID(), new CraftDamageSource(source)));
    }

    // ------------------------------------------------------------------ other entities

    /** False: stay. */
    public static boolean petTeleports(final TamableAnimal pet, final Location to) {
        final EntityReference<LivingEntity> owner = pet.getOwnerReference();
        return owner == null || !on(PetTeleportEvent.getHandlerList()) || new PetTeleportEvent(pet.getBukkitEntity(), pet.getBukkitEntity().getLocation(), to.clone(), owner.getUUID()).callEvent();
    }

    public static int reputation(final Villager villager, final UUID player) {
        return on(VillagerReputationChangeEvent.getHandlerList()) ? villager.getGossips().getReputation(player, type -> true) : 0;
    }

    public static void reputationChanged(final Villager villager, final UUID player, final ReputationEventType type, final int before) {
        if (!on(VillagerReputationChangeEvent.getHandlerList())) return;
        final int now = villager.getGossips().getReputation(player, t -> true);
        if (now == before) return;
        final VillagerReputationChangeEvent.Reason reason = type == ReputationEventType.ZOMBIE_VILLAGER_CURED ? VillagerReputationChangeEvent.Reason.CURED : type == ReputationEventType.TRADE ? VillagerReputationChangeEvent.Reason.TRADE
            : type == ReputationEventType.VILLAGER_HURT ? VillagerReputationChangeEvent.Reason.HURT : type == ReputationEventType.VILLAGER_KILLED ? VillagerReputationChangeEvent.Reason.KILLED : VillagerReputationChangeEvent.Reason.OTHER;
        call(new VillagerReputationChangeEvent(villager.getBukkitEntity(), player, before, now, reason));
    }

    @SuppressWarnings({"unchecked", "rawtypes"})
    public static void goalStarted(final @Nullable Mob mob, final Goal goal) {
        if (mob != null && on(MobGoalStartEvent.getHandlerList())) call(new MobGoalStartEvent(mob.getBukkitEntity(), (com.destroystokyo.paper.entity.ai.GoalKey) com.destroystokyo.paper.entity.ai.MobGoalHelper.getKey(goal.getClass())));
    }

    public static void removed(final Entity entity, final org.bukkit.event.entity.EntityRemoveEvent.@Nullable Cause cause) {
        if (entity instanceof final Projectile projectile) {
            if (!projectile.dreamHit && on(ProjectileExpiredEvent.getHandlerList())) call(new ProjectileExpiredEvent(entity.getBukkitEntity()));
        } else if (entity instanceof ItemEntity && cause == org.bukkit.event.entity.EntityRemoveEvent.Cause.OUT_OF_WORLD && on(ItemDestroyedEvent.getHandlerList())) {
            call(new ItemDestroyedEvent(entity.getBukkitEntity(), ItemDestroyedEvent.Cause.VOID));
        }
    }

    public static void itemDestroyed(final ItemEntity item, final DamageSource source) {
        if (on(ItemDestroyedEvent.getHandlerList())) call(new ItemDestroyedEvent(item.getBukkitEntity(), source.is(DamageTypeTags.IS_FIRE) ? ItemDestroyedEvent.Cause.FIRE : source.is(DamageTypeTags.IS_EXPLOSION) ? ItemDestroyedEvent.Cause.EXPLOSION : ItemDestroyedEvent.Cause.OTHER));
    }

    public static void blockBroken(final ServerPlayer player, final BlockPos pos, final BlockState old, final @Nullable ItemStack tool, final List<ItemEntity> drops) {
        if (!on(BlockBrokenEvent.getHandlerList())) return;
        final List<org.bukkit.entity.Item> items = drops.stream().filter(item -> item.valid && !item.isRemoved()).map(item -> (org.bukkit.entity.Item) item.getBukkitEntity()).toList();
        call(new BlockBrokenEvent(CraftBlock.at(player.level(), pos), player.getBukkitEntity(), old.asBlockData(), CraftItemStack.asBukkitCopy(tool == null ? player.getMainHandItem() : tool), items));
    }

    // ------------------------------------------------------------------ commands

    public static boolean commandsWatched() {
        return on(CommandExecutedEvent.getHandlerList());
    }

    public static void commandDone(final net.minecraft.commands.CommandSourceStack source, final String command, final boolean success, final long start) {
        call(new CommandExecutedEvent(source.getBukkitSender(), command, success, (System.nanoTime() - start) / 1e6));
    }

    // ------------------------------------------------------------------ every tick

    private static final Map<ServerLevel, boolean[]> OCCUPIED = new IdentityHashMap<>();
    private static final Map<ServerLevel, DayPhaseEvent.Phase> PHASES = new IdentityHashMap<>();

    public static void tick(final MinecraftServer server) {
        try {
            BlockCause.tick();
            final List<ServerPlayer> players = server.getPlayerList().getPlayers();
            for (int i = players.size() - 1; i >= 0; i--) if (i < players.size()) PlayerWatch.of(players.get(i)).tick();
            for (final ServerLevel level : server.getAllLevels()) world(level);
            if (OCCUPIED.size() > server.levelKeys().size()) OCCUPIED.keySet().removeIf(level -> server.getLevel(level.dimension()) != level);
            if (PHASES.size() > server.levelKeys().size()) PHASES.keySet().removeIf(level -> server.getLevel(level.dimension()) != level);
        } catch (final RuntimeException ex) {
            LOGGER.error("Could not look for events", ex);
        }
    }

    private static void world(final ServerLevel level) {
        final boolean[] known = OCCUPIED.computeIfAbsent(level, k -> new boolean[1]);
        if (known[0] == level.players().isEmpty()) {
            known[0] = !known[0];
            if (known[0] && on(WorldOccupiedEvent.getHandlerList())) call(new WorldOccupiedEvent(level.getWorld(), level.players().getFirst().getBukkitEntity()));
            if (!known[0] && on(WorldEmptyEvent.getHandlerList())) call(new WorldEmptyEvent(level.getWorld()));
        }
        if (MinecraftServer.currentTick % 10 != 0) return;
        final DayPhaseEvent.Phase now = DayPhaseEvent.Phase.of(Math.floorMod(level.getWorld().getTime(), 24000L)), before = PHASES.put(level, now);
        if (before != null && before != now && on(DayPhaseEvent.getHandlerList())) call(new DayPhaseEvent(level.getWorld(), before, now, level.getWorld().getMoonPhase()));
    }

    // ------------------------------------------------------------------ lag

    private static final double[] LAST = new double[20];
    private static int at, ticks, calm;
    private static double sum, worst;
    private static long lagSince, gcBefore;

    private static long gcMillis() {
        long out = 0;
        for (final GarbageCollectorMXBean bean : ManagementFactory.getGarbageCollectorMXBeans()) if (!bean.getName().contains("Cycles") && !bean.getName().contains("Concurrent")) out += Math.max(0, bean.getCollectionTime());
        return out;
    }

    public static void tickEnd(final long start, final long end) {
        if (!on(ServerLagStartEvent.getHandlerList()) && !on(ServerLagEndEvent.getHandlerList())) return;
        final double ms = (end - start) / 1e6;
        sum += ms - LAST[at];
        LAST[at] = ms;
        at = (at + 1) % LAST.length;
        if (++ticks < 200) return; // the first seconds after the start are always slow
        final double average = sum / LAST.length;
        if (ticks % 20 == 0 && lagSince == 0) gcBefore = gcMillis();
        if (lagSince == 0) {
            if (average <= 50) return;
            lagSince = end;
            calm = 0;
            worst = 0;
            for (final double tick : LAST) worst = Math.max(worst, tick);
            final double tooMuch = sum - 20 * Math.min(50, average / 2);
            call(new ServerLagStartEvent(average, gcMillis() - gcBefore > tooMuch / 2 ? ServerLagStartEvent.Cause.MEMORY : worst > sum / 2 ? ServerLagStartEvent.Cause.SPIKE : ServerLagStartEvent.Cause.LOAD));
            return;
        }
        worst = Math.max(worst, ms);
        calm = average < 45 ? calm + 1 : 0;
        if (calm < 40) return;
        call(new ServerLagEndEvent((end - lagSince) / 1e9 - 2, worst));
        lagSince = 0;
    }

    static int combatTicks() {
        return Math.max(1, GlobalSettings.INSTANCE.combatSeconds) * 20;
    }
}
