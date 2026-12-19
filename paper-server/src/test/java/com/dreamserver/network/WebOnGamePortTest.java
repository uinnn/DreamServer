package com.dreamserver.network;

import io.netty.buffer.Unpooled;
import java.nio.charset.StandardCharsets;
import org.bukkit.support.environment.Normal;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.*;

@Normal
class WebOnGamePortTest {

    private static Boolean browser(final String bytes) {
        return WebOnGamePort.browser(Unpooled.copiedBuffer(bytes, StandardCharsets.ISO_8859_1));
    }

    @Test
    void tellsBrowsersFromPlayers() {
        assertEquals(Boolean.TRUE, browser("GET / HTTP/1.1"));
        assertEquals(Boolean.TRUE, browser("POST /api"));
        for (final String part : new String[] {"", "G", "GET", "P", "POST"}) assertNull(browser(part), part);
        // a handshake: length, packet 0, protocol... also when its length is the letter G or P
        for (final String start : new String[] {"\u0010\0\u008a\u0006", "G\0\u008a\u0006", "P\0\u008a\u0006", "\u00fe\u0001\u00fa", "GOT "}) assertEquals(Boolean.FALSE, browser(start));
    }
}
