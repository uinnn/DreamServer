package com.dreamserver.network;

import com.dreamserver.template.GlobalSettings;
import java.util.Optional;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.server.waypoints.ServerWaypointManager;
import net.minecraft.world.level.gamerules.GameRules;
import net.minecraft.world.waypoints.WaypointTransmitter;
import org.bukkit.support.environment.AllFeatures;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.*;

@AllFeatures
class LocatorBarTest {

    private static final int PLAYERS = 5;

    private final ServerPlayer[] players = new ServerPlayer[PLAYERS];
    private ServerWaypointManager manager;
    private int updates, connected;

    @BeforeEach
    void players() {
        final GameRules rules = mock(GameRules.class);
        when(rules.get(GameRules.LOCATOR_BAR)).thenReturn(true);
        final ServerLevel level = mock(ServerLevel.class);
        when(level.getGameRules()).thenReturn(rules);
        this.manager = new ServerWaypointManager(level);
        for (int i = 0; i < PLAYERS; i++) {
            final ServerPlayer player = this.players[i] = mock(ServerPlayer.class);
            when(player.isTransmittingWaypoint()).thenReturn(true);
            when(player.makeWaypointConnectionWith(any())).thenAnswer(call -> Optional.of(new WaypointTransmitter.Connection() {
                @Override
                public void connect() {
                    LocatorBarTest.this.connected++;
                }

                @Override
                public void disconnect() {
                    LocatorBarTest.this.connected--;
                }

                @Override
                public void update() {
                    LocatorBarTest.this.updates++;
                }

                @Override
                public boolean isBroken() {
                    return false;
                }
            }));
            this.manager.addPlayer(player);
        }
    }

    @AfterEach
    void reset() {
        GlobalSettings.INSTANCE.networkLocatorTicks = 0;
    }

    private void everybodyMoves() {
        for (final ServerPlayer player : this.players) {
            this.manager.updateWaypoint(player);
            this.manager.updatePlayer(player);
        }
    }

    @Test
    void everyMovementByDefault() {
        assertEquals(PLAYERS * (PLAYERS - 1), this.connected);
        this.everybodyMoves();
        assertEquals(2 * PLAYERS * (PLAYERS - 1), this.updates);
        this.manager.dreamTick(1);
        assertEquals(2 * PLAYERS * (PLAYERS - 1), this.updates);
    }

    @Test
    void everyPairOncePerTick() {
        GlobalSettings.INSTANCE.networkLocatorTicks = 1;
        for (int i = 0; i < 3; i++) this.everybodyMoves();
        assertEquals(0, this.updates);
        this.manager.dreamTick(1);
        assertEquals(PLAYERS * (PLAYERS - 1), this.updates);
        this.manager.dreamTick(2);
        assertEquals(PLAYERS * (PLAYERS - 1), this.updates, "nobody moved");
        this.manager.updateWaypoint(this.players[0]);
        this.manager.dreamTick(3);
        assertEquals(PLAYERS * (PLAYERS - 1) + PLAYERS - 1, this.updates, "only who sees the first player");
    }

    @Test
    void whoLeavesIsForgotten() {
        GlobalSettings.INSTANCE.networkLocatorTicks = 2;
        this.everybodyMoves();
        this.manager.removePlayer(this.players[0]);
        this.manager.dreamTick(1);
        assertEquals(0, this.updates, "not this tick");
        this.manager.dreamTick(2);
        assertEquals((PLAYERS - 1) * (PLAYERS - 2), this.updates);
        assertEquals((PLAYERS - 1) * (PLAYERS - 2), this.connected);
    }
}
