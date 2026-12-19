package com.dreamserver.network;

import com.dreamserver.template.GlobalSettings;
import io.papermc.paper.adventure.PaperAdventure;
import java.util.ArrayList;
import java.util.EnumSet;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.UUID;
import java.util.concurrent.atomic.LongAdder;
import net.minecraft.core.Holder;
import net.minecraft.network.Connection;
import net.minecraft.network.protocol.Packet;
import net.minecraft.network.protocol.configuration.ClientboundFinishConfigurationPacket;
import net.minecraft.network.protocol.game.ClientboundBundlePacket;
import net.minecraft.network.protocol.game.ClientboundLevelParticlesPacket;
import net.minecraft.network.protocol.game.ClientboundLoginPacket;
import net.minecraft.network.protocol.game.ClientboundPlayerInfoRemovePacket;
import net.minecraft.network.protocol.game.ClientboundPlayerInfoUpdatePacket;
import net.minecraft.network.protocol.game.ClientboundResetScorePacket;
import net.minecraft.network.protocol.game.ClientboundRespawnPacket;
import net.minecraft.network.protocol.game.ClientboundSetDisplayObjectivePacket;
import net.minecraft.network.protocol.game.ClientboundSetObjectivePacket;
import net.minecraft.network.protocol.game.ClientboundSetPlayerTeamPacket;
import net.minecraft.network.protocol.game.ClientboundSetScorePacket;
import net.minecraft.network.protocol.game.ClientboundSoundEntityPacket;
import net.minecraft.network.protocol.game.ClientboundSoundPacket;
import net.minecraft.network.protocol.game.ClientboundStartConfigurationPacket;
import net.minecraft.network.protocol.game.ClientboundTabListPacket;
import net.minecraft.server.MinecraftServer;
import net.minecraft.sounds.SoundEvent;
import net.minecraft.sounds.SoundSource;
import org.jspecify.annotations.Nullable;

/**
 * Leaves out packets one player does not need: particles and sounds over the limit of the tick (network.particles.*,
 * network.sounds.*) and scoreboard or tab updates that repeat what the client already shows (network.skip-unchanged).
 * One per connection, used only by its network thread, where packets already have their final order.
 */
public final class PacketFilter {

    private static final LongAdder PARTICLES = new LongAdder(), SOUNDS = new LongAdder(), UNCHANGED = new LongAdder();
    private static final EnumSet<SoundSource> ALWAYS_HEARD = EnumSet.of(SoundSource.MUSIC, SoundSource.RECORDS, SoundSource.VOICE, SoundSource.UI);
    private static final double SAME_PLACE = 2 * 2;

    /** What the client shows. The hash tells when somebody changed a text object after it was sent. */
    private record Shown(Object value, int hash) {
        boolean is(final Object other, final int otherHash) {
            return this.hash == otherHash && this.value.hashCode() == otherHash && this.value.equals(other);
        }
    }

    private record Heard(Holder<SoundEvent> sound, SoundSource source, int entity, double x, double y, double z, float volume) {
    }

    private final Map<String, Map<String, Shown>> scores = new HashMap<>(); // objective -> owner
    private final Map<Object, Shown> slots = new HashMap<>();
    private final Map<String, Shown> objectives = new HashMap<>(), teams = new HashMap<>();
    private final Map<UUID, Map<ClientboundPlayerInfoUpdatePacket.Action, Shown>> tab = new HashMap<>();
    private @Nullable Shown headerFooter;
    private @Nullable Locale locale;
    private boolean remembers;

    private int tick = -1, particles, sounds;
    private final List<Heard> heard = new ArrayList<>();

    private PacketFilter() {
    }

    /** True when this packet must not be sent. Every packet of the connection has to pass here, in order. */
    public static boolean skip(final Connection connection, final Packet<?> packet, final boolean required) {
        final GlobalSettings s = GlobalSettings.INSTANCE;
        if (!s.networkSkipUnchanged && s.networkParticlesPerTick <= 0 && s.networkSoundsPerTick <= 0 && !s.networkSkipSameSounds) {
            connection.dreamFilter = null; // what was remembered is no longer followed
            return false;
        }
        PacketFilter filter = connection.dreamFilter;
        if (filter == null) connection.dreamFilter = filter = new PacketFilter();
        final LongAdder reason = filter.check(connection, packet, s);
        if (reason == null || required || packet.hasFinishListener()) return false;
        reason.increment();
        return true;
    }

    private @Nullable LongAdder check(final Connection connection, final Packet<?> packet, final GlobalSettings s) {
        if (packet instanceof ClientboundLevelParticlesPacket) {
            if (s.networkParticlesPerTick <= 0) return null;
            this.newTick();
            return ++this.particles > s.networkParticlesPerTick ? PARTICLES : null;
        }
        if (packet instanceof final ClientboundSoundPacket p) {
            return this.sound(new Heard(p.getSound(), p.getSource(), 0, p.getX(), p.getY(), p.getZ(), p.getVolume()), s) ? SOUNDS : null;
        }
        if (packet instanceof final ClientboundSoundEntityPacket p) {
            return this.sound(new Heard(p.getSound(), p.getSource(), p.getId(), 0, 0, 0, p.getVolume()), s) ? SOUNDS : null;
        }
        if (!s.networkSkipUnchanged) {
            if (this.remembers) this.forget();
            return null;
        }
        if (packet instanceof final ClientboundBundlePacket bundle) { // always sent, but the client learns from it
            for (final Packet<?> inside : bundle.subPackets()) this.unchanged(connection, inside);
            return null;
        }
        return this.unchanged(connection, packet) ? UNCHANGED : null;
    }

    private void newTick() {
        final int now = MinecraftServer.currentTick;
        if (now == this.tick) return;
        this.tick = now;
        this.particles = this.sounds = 0;
        this.heard.clear();
    }

    private boolean sound(final Heard sound, final GlobalSettings s) {
        if (ALWAYS_HEARD.contains(sound.source)) return false;
        this.newTick();
        if (s.networkSkipSameSounds) {
            for (final Heard other : this.heard) {
                final double x = other.x - sound.x, y = other.y - sound.y, z = other.z - sound.z;
                if (other.entity == sound.entity && other.source == sound.source && other.volume >= sound.volume && x * x + y * y + z * z <= SAME_PLACE && other.sound.equals(sound.sound)) return true;
            }
        }
        if (s.networkSoundsPerTick > 0 && ++this.sounds > s.networkSoundsPerTick) return true;
        if (s.networkSkipSameSounds && this.heard.size() < 64) this.heard.add(sound);
        return false;
    }

    private boolean unchanged(final Connection connection, final Packet<?> packet) {
        return switch (packet) {
            case final ClientboundSetScorePacket p -> {
                this.follow(connection);
                yield this.same(this.scores.computeIfAbsent(p.objectiveName(), k -> new HashMap<>()), p.owner(), p);
            }
            case final ClientboundResetScorePacket p -> {
                if (p.objectiveName() == null) this.scores.values().forEach(owners -> owners.remove(p.owner()));
                else if (this.scores.get(p.objectiveName()) instanceof final Map<String, Shown> owners) owners.remove(p.owner());
                yield false;
            }
            case final ClientboundSetObjectivePacket p -> {
                this.follow(connection);
                final List<Object> value = List.of(p.getDisplayName(), p.getRenderType(), p.getNumberFormat());
                if (p.getMethod() == ClientboundSetObjectivePacket.METHOD_CHANGE) yield this.same(this.objectives, p.getObjectiveName(), value);
                // added or removed: the client starts it from zero
                this.scores.remove(p.getObjectiveName());
                this.objectives.remove(p.getObjectiveName());
                this.slots.values().removeIf(shown -> shown.value.equals(p.getObjectiveName()));
                if (p.getMethod() == ClientboundSetObjectivePacket.METHOD_ADD) this.same(this.objectives, p.getObjectiveName(), value);
                yield false;
            }
            case final ClientboundSetDisplayObjectivePacket p -> {
                this.follow(connection);
                yield this.same(this.slots, p.getSlot(), Objects.requireNonNullElse(p.getObjectiveName(), ""));
            }
            case final ClientboundSetPlayerTeamPacket p -> {
                this.follow(connection);
                if (p.getTeamAction() != null) this.teams.remove(p.getName()); // added or removed
                if (p.getParameters().isEmpty()) yield false;
                final boolean same = this.same(this.teams, p.getName(), p.getParameters().get());
                yield same && p.getTeamAction() == null;
            }
            case final ClientboundTabListPacket p -> {
                this.follow(connection);
                final int hash = p.hashCode();
                if (this.headerFooter != null && this.headerFooter.is(p, hash)) yield true;
                this.headerFooter = new Shown(p, hash);
                yield false;
            }
            case final ClientboundPlayerInfoUpdatePacket p -> {
                this.follow(connection);
                yield this.tabEntries(p);
            }
            case final ClientboundPlayerInfoRemovePacket p -> {
                p.profileIds().forEach(this.tab::remove);
                yield false;
            }
            case final ClientboundLoginPacket p -> this.forget();
            case final ClientboundRespawnPacket p -> this.forget();
            case final ClientboundStartConfigurationPacket p -> this.forget();
            case final ClientboundFinishConfigurationPacket p -> this.forget();
            default -> false;
        };
    }

    private boolean tabEntries(final ClientboundPlayerInfoUpdatePacket packet) {
        boolean same = true;
        final boolean adding = packet.actions().contains(ClientboundPlayerInfoUpdatePacket.Action.ADD_PLAYER);
        for (final ClientboundPlayerInfoUpdatePacket.Entry entry : packet.entries()) {
            if (adding) this.tab.remove(entry.profileId());
            final Map<ClientboundPlayerInfoUpdatePacket.Action, Shown> shown = this.tab.computeIfAbsent(entry.profileId(), k -> new HashMap<>());
            for (final ClientboundPlayerInfoUpdatePacket.Action action : packet.actions()) {
                final Object value = switch (action) {
                    case UPDATE_GAME_MODE -> entry.gameMode();
                    case UPDATE_LISTED -> entry.listed();
                    case UPDATE_LATENCY -> entry.latency();
                    case UPDATE_DISPLAY_NAME -> Objects.requireNonNullElse(entry.displayName(), "");
                    case UPDATE_LIST_ORDER -> entry.listOrder();
                    case UPDATE_HAT -> entry.showHat();
                    case ADD_PLAYER, INITIALIZE_CHAT -> null; // always sent
                };
                if (value == null) same = false;
                else same &= this.same(shown, action, value);
            }
        }
        return same && !adding;
    }

    /** Remembers the value; true when it was already there. */
    private <K> boolean same(final Map<K, Shown> shown, final K key, final Object value) {
        final int hash = value.hashCode();
        final Shown old = shown.get(key);
        if (old != null && old.is(value, hash)) return true;
        shown.put(key, new Shown(value, hash));
        return false;
    }

    /** Texts are translated for the language of the player: after a change, everything may look different. */
    private void follow(final Connection connection) {
        final Locale now = connection.channel.attr(PaperAdventure.LOCALE_ATTRIBUTE).get();
        if (!Objects.equals(now, this.locale)) {
            this.forget();
            this.locale = now;
        }
        this.remembers = true;
    }

    private boolean forget() {
        this.scores.clear();
        this.slots.clear();
        this.objectives.clear();
        this.teams.clear();
        this.tab.clear();
        this.headerFooter = null;
        this.remembers = false;
        return false;
    }

    /** {particles, sounds, unchanged} left out since the start. */
    public static long[] stats() {
        return new long[] {PARTICLES.sum(), SOUNDS.sum(), UNCHANGED.sum()};
    }
}
