package com.dreamserver.api.event;

import org.bukkit.command.CommandSender;
import org.bukkit.event.Event;
import org.bukkit.event.HandlerList;
import org.jspecify.annotations.NullMarked;

/**
 * A command is done. Also for the console, command blocks and commands of plugins. The text is complete, so it can
 * contain passwords of login plugins.
 */
@NullMarked
public class CommandExecutedEvent extends Event {

    private static final HandlerList HANDLERS = new HandlerList();

    private final CommandSender sender;
    private final String command;
    private final boolean success;
    private final double millis;

    public CommandExecutedEvent(final CommandSender sender, final String command, final boolean success, final double millis) {
        this.sender = sender;
        this.command = command;
        this.success = success;
        this.millis = millis;
    }

    /** {@return who ran it} */
    public CommandSender getSender() {
        return this.sender;
    }

    /** {@return the command, without the slash} */
    public String getCommand() {
        return this.command;
    }

    /** {@return whether it worked, as far as the command says so} */
    public boolean isSuccess() {
        return this.success;
    }

    /** {@return how long it took, in milliseconds} */
    public double getMillis() {
        return this.millis;
    }

    @Override
    public HandlerList getHandlers() {
        return HANDLERS;
    }

    public static HandlerList getHandlerList() {
        return HANDLERS;
    }
}
