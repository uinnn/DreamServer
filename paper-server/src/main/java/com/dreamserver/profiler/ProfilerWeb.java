package com.dreamserver.profiler;

import com.dreamserver.template.GlobalSettings;
import com.google.gson.JsonArray;
import com.google.gson.JsonObject;
import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.InetSocketAddress;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.security.SecureRandom;
import java.util.HexFormat;
import java.util.Locale;
import java.util.concurrent.Executors;
import java.util.regex.Pattern;
import org.jspecify.annotations.Nullable;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * Serves profiler-web (bundled in the server jar) and the reports. Every /api call needs the access token, which
 * is created on first start and kept in profiler/.token; links printed by /dream profiler carry it.
 */
public final class ProfilerWeb {

    private static final Logger LOGGER = LoggerFactory.getLogger("DreamProfiler");
    private static final Pattern REPORT_ID = Pattern.compile("[0-9]{8}-[0-9]{6}(-auto)?");
    private static final Pattern STATIC = Pattern.compile("[a-zA-Z0-9_\\-]+(/[a-zA-Z0-9_\\-]+)*\\.(html|js|css|svg|png|woff2|json)");
    private static @Nullable HttpServer server;
    private static String token = "";

    private ProfilerWeb() {
    }

    public static void start() {
        final GlobalSettings s = GlobalSettings.INSTANCE;
        if (!s.profilerWebEnabled || server != null) return;
        try {
            token = loadToken();
            final HttpServer http = HttpServer.create(new InetSocketAddress(s.profilerWebBind, s.profilerWebPort), 32);
            http.setExecutor(Executors.newFixedThreadPool(2, r -> Thread.ofPlatform().name("DreamProfiler-web").daemon(true).unstarted(r)));
            http.createContext("/", ProfilerWeb::handle);
            http.start();
            server = http;
            LOGGER.info("Profiler viewer on {}", url());
        } catch (final IOException | RuntimeException ex) {
            LOGGER.error("Could not start the profiler viewer on {}:{}", s.profilerWebBind, s.profilerWebPort, ex);
        }
    }

    public static void stop() {
        final HttpServer http = server;
        if (http != null) {
            http.stop(0);
            server = null;
        }
    }

    public static boolean enabled() {
        return server != null;
    }

    public static String url() {
        final GlobalSettings s = GlobalSettings.INSTANCE;
        final String base = s.profilerWebPublicUrl.equals("default") || s.profilerWebPublicUrl.isBlank()
            ? "http://" + (s.profilerWebBind.equals("0.0.0.0") ? "localhost" : s.profilerWebBind) + ":" + s.profilerWebPort
            : s.profilerWebPublicUrl.replaceAll("/+$", "");
        return base + "/";
    }

    /** Link that opens a report (or the report list when id is null) with the token. */
    public static String link(final @Nullable String id) {
        return url() + "#" + (id == null ? "" : "/r/" + id) + "?t=" + token;
    }

    private static String loadToken() throws IOException {
        final Path file = DreamProfiler.FOLDER.resolve(".token");
        if (Files.isRegularFile(file)) {
            final String existing = Files.readString(file).trim();
            if (existing.length() >= 32) return existing;
        }
        final byte[] bytes = new byte[24];
        new SecureRandom().nextBytes(bytes);
        final String created = HexFormat.of().formatHex(bytes);
        Files.createDirectories(DreamProfiler.FOLDER);
        Files.writeString(file, created);
        return created;
    }

    private static boolean authorized(final HttpExchange exchange) {
        String given = exchange.getRequestHeaders().getFirst("X-Dream-Token");
        if (given == null) {
            final String query = exchange.getRequestURI().getRawQuery();
            if (query != null) for (final String part : query.split("&")) if (part.startsWith("t=")) given = part.substring(2);
        }
        return given != null && MessageDigest.isEqual(given.getBytes(StandardCharsets.UTF_8), token.getBytes(StandardCharsets.UTF_8));
    }

    private static void handle(final HttpExchange exchange) throws IOException {
        try (exchange) {
            if (!exchange.getRequestMethod().equals("GET")) {
                send(exchange, 405, "text/plain", "method not allowed".getBytes(StandardCharsets.UTF_8), false);
                return;
            }
            final URI uri = exchange.getRequestURI();
            final String path = uri.getPath();
            exchange.getResponseHeaders().set("X-Content-Type-Options", "nosniff");
            exchange.getResponseHeaders().set("Referrer-Policy", "no-referrer");
            if (path.startsWith("/api/")) {
                if (!authorized(exchange)) {
                    send(exchange, 401, "application/json", "{\"error\":\"invalid token\"}".getBytes(StandardCharsets.UTF_8), false);
                    return;
                }
                api(exchange, path.substring(5));
                return;
            }
            final String name = path.equals("/") ? "index.html" : path.substring(1);
            if (!STATIC.matcher(name).matches()) {
                send(exchange, 404, "text/plain", "not found".getBytes(StandardCharsets.UTF_8), false);
                return;
            }
            try (InputStream in = ProfilerWeb.class.getClassLoader().getResourceAsStream("profiler-web/" + name)) {
                if (in == null) {
                    send(exchange, 404, "text/plain", "not found".getBytes(StandardCharsets.UTF_8), false);
                    return;
                }
                exchange.getResponseHeaders().set("Cache-Control", "no-cache");
                send(exchange, 200, contentType(name), in.readAllBytes(), false);
            }
        } catch (final RuntimeException ex) {
            LOGGER.warn("Profiler viewer request failed", ex);
        }
    }

    private static void api(final HttpExchange exchange, final String route) throws IOException {
        if (route.equals("reports")) {
            final JsonArray list = new JsonArray();
            for (final String id : DreamProfiler.reports()) {
                final JsonObject entry = new JsonObject();
                entry.addProperty("id", id);
                entry.addProperty("size", Files.size(DreamProfiler.FOLDER.resolve(id + ".json.gz")));
                list.add(entry);
            }
            final JsonObject body = new JsonObject();
            body.add("reports", list);
            final DreamProfiler.Status status = DreamProfiler.status();
            if (status != null) {
                final JsonObject live = new JsonObject();
                live.addProperty("startedBy", status.startedBy());
                live.addProperty("elapsedSeconds", status.elapsedSeconds());
                live.addProperty("maxSeconds", status.maxSeconds());
                live.addProperty("ticks", status.ticks());
                live.addProperty("samples", status.samples());
                body.add("running", live);
            }
            send(exchange, 200, "application/json", body.toString().getBytes(StandardCharsets.UTF_8), false);
            return;
        }
        if (route.startsWith("reports/")) {
            final String id = route.substring("reports/".length());
            final Path file = DreamProfiler.FOLDER.resolve(id + ".json.gz");
            if (REPORT_ID.matcher(id).matches() && Files.isRegularFile(file)) {
                exchange.getResponseHeaders().set("Cache-Control", "private, max-age=31536000, immutable");
                send(exchange, 200, "application/json", Files.readAllBytes(file), true);
                return;
            }
        }
        send(exchange, 404, "application/json", "{\"error\":\"not found\"}".getBytes(StandardCharsets.UTF_8), false);
    }

    private static void send(final HttpExchange exchange, final int code, final String type, final byte[] body, final boolean gzip) throws IOException {
        exchange.getResponseHeaders().set("Content-Type", type + (type.startsWith("text/") || type.endsWith("json") || type.endsWith("javascript") ? "; charset=utf-8" : ""));
        if (gzip) exchange.getResponseHeaders().set("Content-Encoding", "gzip");
        exchange.sendResponseHeaders(code, body.length == 0 ? -1 : body.length);
        try (OutputStream out = exchange.getResponseBody()) {
            out.write(body);
        }
    }

    private static String contentType(final String name) {
        return switch (name.substring(name.lastIndexOf('.') + 1).toLowerCase(Locale.ROOT)) {
            case "html" -> "text/html";
            case "js" -> "text/javascript";
            case "css" -> "text/css";
            case "svg" -> "image/svg+xml";
            case "png" -> "image/png";
            case "woff2" -> "font/woff2";
            default -> "application/json";
        };
    }
}
