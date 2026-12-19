package com.dreamserver.event;

import com.dreamserver.api.event.*;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.UUID;
import net.kyori.adventure.key.Key;
import net.minecraft.core.BlockPos;
import net.minecraft.core.component.DataComponents;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.damagesource.DamageSource;
import net.minecraft.world.entity.EquipmentSlot;
import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.entity.player.Inventory;
import net.minecraft.world.inventory.AbstractContainerMenu;
import net.minecraft.world.inventory.AbstractFurnaceMenu;
import net.minecraft.world.inventory.BrewingStandMenu;
import net.minecraft.world.inventory.ChestMenu;
import net.minecraft.world.inventory.DispenserMenu;
import net.minecraft.world.inventory.HopperMenu;
import net.minecraft.world.inventory.MerchantMenu;
import net.minecraft.world.inventory.ShulkerBoxMenu;
import net.minecraft.world.inventory.Slot;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.equipment.Equippable;
import org.bukkit.FluidCollisionMode;
import org.bukkit.block.Biome;
import org.bukkit.block.Block;
import org.bukkit.craftbukkit.CraftChunk;
import org.bukkit.craftbukkit.inventory.CraftItemStack;
import org.bukkit.entity.Entity;
import org.bukkit.entity.Player;
import org.bukkit.util.RayTraceResult;
import org.jspecify.annotations.Nullable;

/** What one player did and had a moment ago, to notice what is new. Each part only works while a plugin listens to its events. */
public final class PlayerWatch {

    private static final int ASSIST_TICKS = 15 * 20;

    private final ServerPlayer player;

    private PlayerWatch(final ServerPlayer player) {
        this.player = player;
    }

    public static PlayerWatch of(final ServerPlayer player) {
        if (player.dreamWatch == null) player.dreamWatch = new PlayerWatch(player);
        return player.dreamWatch;
    }

    private Player bukkit() {
        return this.player.getBukkitEntity();
    }

    private static void call(final org.bukkit.event.Event event) {
        org.bukkit.Bukkit.getPluginManager().callEvent(event);
    }

    void tick() {
        this.place();
        if ((MinecraftServer.currentTick & 1) == 0) this.look();
        if (MinecraftServer.currentTick % 20 == 0) this.connection();
        if (this.fighting && MinecraftServer.currentTick - this.lastHit > Events.combatTicks()) this.calm(PlayerCombatLeaveEvent.Reason.TIME);
        this.armor();
        this.items();
    }

    // ------------------------------------------------------------------ where

    private @Nullable ServerLevel level;
    private BlockPos block = BlockPos.ZERO;
    private int chunkX, chunkZ;
    private @Nullable Biome biome;

    private void place() {
        final boolean chunks = Events.on(PlayerChunkChangeEvent.getHandlerList()), biomes = Events.on(PlayerBiomeChangeEvent.getHandlerList());
        if (!chunks && !biomes) {
            this.level = null;
            return;
        }
        final ServerLevel now = this.player.level(), before = this.level;
        final BlockPos pos = this.player.blockPosition();
        if (now == before && pos.equals(this.block)) return;
        final int x = pos.getX() >> 4, z = pos.getZ() >> 4, oldX = this.chunkX, oldZ = this.chunkZ;
        final Biome oldBiome = this.biome;
        this.level = now;
        this.block = pos.immutable();
        this.chunkX = x;
        this.chunkZ = z;
        this.biome = biomes ? now.getWorld().getBiome(pos.getX(), pos.getY(), pos.getZ()) : null;
        if (before == null) return; // nothing to compare with yet
        if (chunks && (now != before || x != oldX || z != oldZ)) call(new PlayerChunkChangeEvent(this.bukkit(), new CraftChunk(before, oldX, oldZ), new CraftChunk(now, x, z)));
        if (oldBiome != null && this.biome != null && !oldBiome.equals(this.biome)) call(new PlayerBiomeChangeEvent(this.bukkit(), oldBiome, this.biome));
    }

    private @Nullable Block lookBlock;
    private @Nullable Entity lookEntity;

    private void look() {
        if (!Events.on(PlayerLookAtEvent.getHandlerList())) return;
        final RayTraceResult hit = this.player.isDeadOrDying() ? null : this.bukkit().getWorld().rayTrace(this.bukkit().getEyeLocation(), this.bukkit().getEyeLocation().getDirection(),
            Math.max(this.player.blockInteractionRange(), this.player.entityInteractionRange()), FluidCollisionMode.NEVER, false, 0, entity -> entity != this.bukkit() && !(entity instanceof final Player other && !this.bukkit().canSee(other)));
        final Entity entity = hit == null ? null : hit.getHitEntity();
        final Block at = hit == null || entity != null ? null : hit.getHitBlock();
        if (Objects.equals(at, this.lookBlock) && Objects.equals(entity, this.lookEntity)) return;
        this.lookBlock = at;
        this.lookEntity = entity;
        call(new PlayerLookAtEvent(this.bukkit(), at, entity));
    }

    private PlayerConnectionQualityEvent.Quality quality = PlayerConnectionQualityEvent.Quality.GOOD;

    private void connection() {
        if (!Events.on(PlayerConnectionQualityEvent.getHandlerList())) return;
        final int ping = this.player.connection.latency();
        // the limits to get worse are higher than those to get better again
        final int fair = this.quality == PlayerConnectionQualityEvent.Quality.GOOD ? 135 : 105, poor = this.quality == PlayerConnectionQualityEvent.Quality.POOR ? 225 : 275;
        final PlayerConnectionQualityEvent.Quality now = ping > poor ? PlayerConnectionQualityEvent.Quality.POOR : ping > fair ? PlayerConnectionQualityEvent.Quality.FAIR : PlayerConnectionQualityEvent.Quality.GOOD, before = this.quality;
        if (now == before) return;
        this.quality = now;
        call(new PlayerConnectionQualityEvent(this.bukkit(), before, now, ping));
    }

    // ------------------------------------------------------------------ fighting

    private static final class Damage {
        double amount;
        int last;
    }

    private boolean fighting;
    private int lastHit;
    private final Map<UUID, Damage> damage = new HashMap<>(); // by players, for kills

    void fights(final LivingEntity opponent, final boolean attacking) {
        if (!Events.on(PlayerCombatEnterEvent.getHandlerList()) && !Events.on(PlayerCombatLeaveEvent.getHandlerList())) return;
        this.lastHit = MinecraftServer.currentTick;
        if (this.fighting) return;
        this.fighting = true;
        if (Events.on(PlayerCombatEnterEvent.getHandlerList())) call(new PlayerCombatEnterEvent(this.bukkit(), (org.bukkit.entity.LivingEntity) opponent.getBukkitEntity(), attacking));
    }

    private void calm(final PlayerCombatLeaveEvent.Reason reason) {
        if (!this.fighting) return;
        this.fighting = false;
        if (Events.on(PlayerCombatLeaveEvent.getHandlerList())) call(new PlayerCombatLeaveEvent(this.bukkit(), reason));
    }

    void hit(final LivingEntity attacker, final float amount) {
        this.fights(attacker, false);
        if (!(attacker instanceof ServerPlayer) || !Events.on(PlayerKillPlayerEvent.getHandlerList())) return;
        final Damage by = this.damage.computeIfAbsent(attacker.getUUID(), k -> new Damage());
        if (MinecraftServer.currentTick - by.last > ASSIST_TICKS) by.amount = 0;
        by.amount += amount;
        by.last = MinecraftServer.currentTick;
    }

    void died(final DamageSource source) {
        this.mark(null, ItemCause.DEATH);
        if (Events.on(PlayerKillPlayerEvent.getHandlerList())) {
            final net.minecraft.world.entity.Entity direct = source.getEntity();
            final ServerPlayer killer = direct instanceof final ServerPlayer by ? by : this.player.getKillCredit() instanceof final ServerPlayer by ? by : null;
            if (killer != null && killer != this.player) {
                final Map<Player, Double> assists = new LinkedHashMap<>();
                double own = 0;
                for (final Map.Entry<UUID, Damage> entry : this.damage.entrySet()) {
                    if (MinecraftServer.currentTick - entry.getValue().last > ASSIST_TICKS) continue;
                    final Player by = org.bukkit.Bukkit.getPlayer(entry.getKey());
                    if (entry.getKey().equals(killer.getUUID())) own = entry.getValue().amount;
                    else if (by != null) assists.put(by, entry.getValue().amount);
                }
                final double distance = killer.level() == this.player.level() ? Math.sqrt(killer.distanceToSqr(this.player)) : 0;
                call(new PlayerKillPlayerEvent(killer.getBukkitEntity(), this.bukkit(), CraftItemStack.asBukkitCopy(killer.getMainHandItem()), distance, own, assists));
            }
        }
        this.damage.clear();
        this.calm(PlayerCombatLeaveEvent.Reason.DEATH);
    }

    public void quits() {
        this.calm(PlayerCombatLeaveEvent.Reason.QUIT);
    }

    // ------------------------------------------------------------------ armor

    private static final EquipmentSlot[] ARMOR = {EquipmentSlot.HEAD, EquipmentSlot.CHEST, EquipmentSlot.LEGS, EquipmentSlot.FEET};
    private @Nullable Key set;
    private boolean setKnown;

    private void armor() {
        if (!Events.on(ArmorSetChangeEvent.getHandlerList())) {
            this.setKnown = false;
            return;
        }
        Key now = null;
        for (final EquipmentSlot slot : ARMOR) {
            final Equippable equippable = this.player.getItemBySlot(slot).get(DataComponents.EQUIPPABLE);
            final Key piece = equippable == null || equippable.assetId().isEmpty() ? null : io.papermc.paper.adventure.PaperAdventure.asAdventure(equippable.assetId().get().identifier());
            if (piece == null || now != null && !now.equals(piece)) {
                now = null;
                break;
            }
            now = piece;
        }
        final Key before = this.set;
        this.set = now;
        if (this.setKnown && !Objects.equals(before, now)) call(new ArmorSetChangeEvent(this.bukkit(), before, now));
        this.setKnown = true;
    }

    // ------------------------------------------------------------------ items

    /** An item without its amount and wear. */
    private record Kind(ItemStack item) {
        static Kind of(final ItemStack stack) {
            final ItemStack one = stack.copyWithCount(1);
            if (one.isDamageableItem()) one.setDamageValue(0);
            return new Kind(one);
        }

        @Override
        public boolean equals(final Object other) {
            return other instanceof final Kind kind && ItemStack.isSameItemSameComponents(this.item, kind.item);
        }

        @Override
        public int hashCode() {
            return ItemStack.hashItemAndComponents(this.item);
        }
    }

    private @Nullable List<ItemStack> seen; // copies of all slots
    private @Nullable Map<Kind, Integer> totals;
    private boolean full;
    private @Nullable ItemCause gained, lost; // since the last look

    /** Something is about to give or take items; null leaves one side as it is. */
    public void mark(final @Nullable ItemCause gain, final @Nullable ItemCause loss) {
        if (gain != null) this.gained = gain;
        if (loss != null) this.lost = loss;
    }

    private static boolean container(final AbstractContainerMenu menu) {
        return menu instanceof ChestMenu || menu instanceof ShulkerBoxMenu || menu instanceof HopperMenu || menu instanceof DispenserMenu || menu instanceof AbstractFurnaceMenu || menu instanceof BrewingStandMenu;
    }

    /** Everything that belongs to the player: the inventory, the cursor, and what lies in a crafting grid or an anvil. */
    private List<ItemStack> slots() {
        final Inventory inventory = this.player.getInventory();
        final List<ItemStack> out = new ArrayList<>(inventory.getContainerSize() + 8);
        for (int i = 0; i < inventory.getContainerSize(); i++) out.add(inventory.getItem(i));
        final AbstractContainerMenu menu = this.player.containerMenu;
        out.add(menu.getCarried());
        if (!container(menu)) for (final Slot slot : menu.slots) if (slot.container != inventory && slot.mayPlace(slot.getItem())) out.add(slot.getItem());
        return out;
    }

    private static Map<Kind, Integer> totals(final List<ItemStack> stacks) {
        final Map<Kind, Integer> out = new HashMap<>();
        for (final ItemStack stack : stacks) if (!stack.isEmpty()) out.merge(Kind.of(stack), stack.getCount(), Integer::sum);
        return out;
    }

    private void items() {
        final boolean gain = Events.on(PlayerItemGainEvent.getHandlerList()), lose = Events.on(PlayerItemLoseEvent.getHandlerList()), fills = Events.on(PlayerInventoryFullEvent.getHandlerList());
        final ItemCause from = this.gained == null ? ItemCause.OTHER : this.gained, to = this.lost == null ? ItemCause.OTHER : this.lost;
        this.gained = this.lost = null;
        if (!gain && !lose && !fills) {
            this.seen = null;
            return;
        }
        final List<ItemStack> now = this.slots();
        if (this.seen != null && this.seen.size() == now.size()) {
            boolean same = true;
            for (int i = 0; same && i < now.size(); i++) same = ItemStack.matches(this.seen.get(i), now.get(i));
            if (same) return;
        }
        final boolean first = this.seen == null, wasFull = this.full;
        final Map<Kind, Integer> before = this.totals, after = totals(now);
        this.seen = now.stream().map(ItemStack::copy).toList();
        this.totals = after;
        this.full = this.player.getInventory().getFreeSlot() < 0;
        if (first || before == null) return;
        if (fills && this.full && !wasFull) call(new PlayerInventoryFullEvent(this.bukkit()));
        if (gain) after.forEach((kind, count) -> {
            final int more = count - before.getOrDefault(kind, 0);
            if (more > 0) call(new PlayerItemGainEvent(this.bukkit(), stack(kind, more), from));
        });
        if (lose) before.forEach((kind, count) -> {
            final int less = count - after.getOrDefault(kind, 0);
            if (less > 0) call(new PlayerItemLoseEvent(this.bukkit(), stack(kind, less), to));
        });
    }

    private static org.bukkit.inventory.ItemStack stack(final Kind kind, final int count) {
        final org.bukkit.inventory.ItemStack out = CraftItemStack.asBukkitCopy(kind.item);
        out.setAmount(count);
        return out;
    }

    // ------------------------------------------------------------------ containers

    private final Map<Kind, Integer> moved = new LinkedHashMap<>(); // since the container was opened; more than 0 went in
    private @Nullable Map<Kind, Integer> beforeClick;

    private Map<Kind, Integer> contents(final AbstractContainerMenu menu) {
        final List<ItemStack> out = new ArrayList<>();
        for (final Slot slot : menu.slots) if (slot.container != this.player.getInventory()) out.add(slot.getItem());
        return totals(out);
    }

    public void clicks() {
        final AbstractContainerMenu menu = this.player.containerMenu;
        final boolean real = container(menu);
        final ItemCause cause = menu instanceof MerchantMenu ? ItemCause.TRADE : real ? ItemCause.CONTAINER : ItemCause.CRAFT;
        this.mark(cause, cause);
        this.beforeClick = real && Events.on(ContainerChangeEvent.getHandlerList()) ? this.contents(menu) : null;
    }

    public void clicked() {
        final Map<Kind, Integer> before = this.beforeClick;
        this.beforeClick = null;
        if (before == null || !container(this.player.containerMenu)) return;
        final Map<Kind, Integer> after = this.contents(this.player.containerMenu);
        after.forEach((kind, count) -> this.moved.merge(kind, count - before.getOrDefault(kind, 0), Integer::sum));
        before.forEach((kind, count) -> {
            if (!after.containsKey(kind)) this.moved.merge(kind, -count, Integer::sum);
        });
        this.moved.values().removeIf(count -> count == 0);
    }

    /** Just before the menu is gone. */
    public void closes() {
        if (this.moved.isEmpty()) return;
        final List<org.bukkit.inventory.ItemStack> added = new ArrayList<>(), taken = new ArrayList<>();
        this.moved.forEach((kind, count) -> (count > 0 ? added : taken).add(stack(kind, Math.abs(count))));
        this.moved.clear();
        if (Events.on(ContainerChangeEvent.getHandlerList())) call(new ContainerChangeEvent(this.bukkit(), this.player.containerMenu.getBukkitView().getTopInventory(), List.copyOf(added), List.copyOf(taken)));
    }
}
