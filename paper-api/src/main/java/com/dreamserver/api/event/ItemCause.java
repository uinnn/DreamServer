package com.dreamserver.api.event;

/** Where an item came from or went to. With several things in one tick, the last one counts. */
public enum ItemCause {
    PICKUP,
    DROP,
    /** Made in the inventory, at a crafting table, an anvil or another workplace, or used up for it. */
    CRAFT,
    TRADE,
    /** Taken from or put into a chest, furnace, hopper or the like. */
    CONTAINER,
    /** Placed, eaten, thrown, filled or emptied. */
    USE,
    /** A tool or armor broke. */
    BROKEN,
    DEATH,
    CREATIVE,
    /** A plugin, a command or something else. */
    OTHER
}
