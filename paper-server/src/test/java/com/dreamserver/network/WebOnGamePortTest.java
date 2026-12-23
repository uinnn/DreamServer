package com.dreamserver.network;

import com.dreamserver.profiler.ProfilerWeb;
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

    private static String path(final String bytes) {
        return WebOnGamePort.path(Unpooled.copiedBuffer(bytes, StandardCharsets.ISO_8859_1));
    }

    @Test
    void readsThePath() {
        assertEquals("/", path("GET / HTTP/1.1\r\n"));
        assertEquals("/api/reports", path("GET /api/reports?t=1 HTTP/1.1\r\n"));
        assertNull(path("GET /vernearth-pack/cur"));
        assertEquals("", path("GET /" + "a".repeat(9000)));
    }

    @Test
    void takesOnlyThePagesOfTheViewer() {
        for (final String own : new String[] {"/", "/index.html", "/app.js", "/style.css", "/api/reports", "/api/control/start"}) assertTrue(ProfilerWeb.serves(own), own);
        for (final String other : new String[] {"", "/vernearth-pack/current", "/0335142f4e1427801b3bb78a4ca1259b2874b0f6.zip", "/vndialogs", "/vndialogs/app.js", "/other.js", "/../dream.yml"}) assertFalse(ProfilerWeb.serves(other), other);
    }
}
