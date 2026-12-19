package com.dreamserver.api.event;

import io.papermc.paper.world.MoonPhase;
import org.bukkit.World;
import org.bukkit.event.HandlerList;
import org.bukkit.event.world.WorldEvent;
import org.jspecify.annotations.NullMarked;

/** A new part of the day begins in a world, also after sleeping or {@code /time set}. */
@NullMarked
public class DayPhaseEvent extends WorldEvent {

    public enum Phase {
        SUNRISE,
        DAY,
        SUNSET,
        NIGHT;

        /** {@return the part of the day for a time from 0 to 23999} */
        public static Phase of(final long time) {
            if (time >= 23000 || time < 1000) return SUNRISE;
            return time < 12000 ? DAY : time < 13500 ? SUNSET : NIGHT;
        }
    }

    private static final HandlerList HANDLERS = new HandlerList();

    private final Phase from;
    private final Phase to;
    private final MoonPhase moonPhase;

    public DayPhaseEvent(final World world, final Phase from, final Phase to, final MoonPhase moonPhase) {
        super(world);
        this.from = from;
        this.to = to;
        this.moonPhase = moonPhase;
    }

    /** {@return the part before} */
    public Phase getFrom() {
        return this.from;
    }

    /** {@return the part now} */
    public Phase getTo() {
        return this.to;
    }

    /** {@return the moon of this night} */
    public MoonPhase getMoonPhase() {
        return this.moonPhase;
    }

    @Override
    public HandlerList getHandlers() {
        return HANDLERS;
    }

    public static HandlerList getHandlerList() {
        return HANDLERS;
    }
}
