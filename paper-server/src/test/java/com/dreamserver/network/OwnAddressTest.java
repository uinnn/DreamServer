package com.dreamserver.network;

import org.bukkit.support.environment.Normal;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.*;

@Normal
class OwnAddressTest {

    @Test
    void onlyAddressesOthersCanReach() {
        for (final String yes : new String[] {"8.8.8.8", "172.15.0.1", "172.32.0.1", "100.63.0.1", "192.169.1.1", "203.5.113.255"}) assertTrue(OwnAddress.isPublic(yes), yes);
        for (final String no : new String[] {null, "", "0.0.0.0", "127.0.0.1", "10.1.2.3", "172.18.0.1", "192.168.0.2", "100.64.0.1", "169.254.1.1", "224.0.0.1",
            "256.1.1.1", "1.2.3", "1.2.3.4.5", "1.2.3.4.", "play.example.com", "<html>"}) assertFalse(OwnAddress.isPublic(no), String.valueOf(no));
    }
}
