package com.dreamserver.profiler;

import com.dreamserver.template.TemplateManager;
import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.time.LocalDateTime;
import java.time.LocalTime;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import net.minecraft.server.MinecraftServer;
import org.bukkit.Bukkit;
import org.jspecify.annotations.Nullable;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * Goals, profiles that change settings at certain hours, and tests of one setting (off, on, on, off). Profiles and tests
 * never write dream.yml: their values live in {@link TemplateManager#temporary}, so a crash cannot leave one behind.
 * Server thread only. Nothing happens until somebody creates a profile or starts a test on the site.
 */
final class Plans {

    private static final Logger LOGGER = LoggerFactory.getLogger("DreamProfiler");
    private static final Path FILE = DreamProfiler.FOLDER.resolve("plans.json");
    private static final int KEEP_TESTS = 40;
    private static final long SETTLE_SECONDS = 10;
    /** A profile that needs players stays on this long after they leave, so that it does not flicker. */
    private static final long PLAYERS_GRACE = 5 * 60_000_000_000L;

    private record Profile(String name, boolean on, LocalTime from, LocalTime to, Set<Integer> days, int players, Map<String, Object> changes) {
        boolean inHours(final LocalDateTime now) {
            final LocalTime time = now.toLocalTime();
            final int today = now.getDayOfWeek().getValue();
            if (this.from.equals(this.to)) return this.days.contains(today);
            if (this.from.isBefore(this.to)) return this.days.contains(today) && !time.isBefore(this.from) && time.isBefore(this.to);
            // past midnight: the part after it belongs to the day before
            return !time.isBefore(this.from) ? this.days.contains(today) : time.isBefore(this.to) && this.days.contains(today == 1 ? 7 : today - 1);
        }
    }

    private static final class Phase {
        final boolean on;
        final List<Double> seconds = new ArrayList<>();
        double entities, players;

        Phase(final boolean on) {
            this.on = on;
        }

        double mean() {
            return this.seconds.stream().mapToDouble(v -> v).average().orElse(0);
        }
    }

    /** One setting measured off, on, on, off: a slow drift of the load hits both sides the same. */
    private static final class Test {
        final String key, from, to;
        final Object value;
        final int length;
        final long started = System.currentTimeMillis();
        final List<Phase> phases = new ArrayList<>(List.of(new Phase(false)));
        long settleUntil;
        int slowSeconds;

        Test(final String key, final String from, final Object value, final int length) {
            this.key = key;
            this.from = from;
            this.to = String.valueOf(value);
            this.value = value;
            this.length = length;
        }
    }

    private static boolean loaded;
    private static JsonObject data = new JsonObject();
    private static List<Profile> profiles = List.of();
    private static final Map<String, Long> enoughPlayers = new LinkedHashMap<>();
    private static List<String> active = List.of();
    private static @Nullable Test test;
    private static long secondStart;
    private static long secondNanos;
    private static int secondTicks;

    private Plans() {
    }

    // ------------------------------------------------------------------ every tick

    static void tick(final long tickStart, final long tickEnd) {
        if (!loaded) {
            loaded = true;
            secondStart = tickEnd;
            load();
        }
        secondNanos += tickEnd - tickStart;
        secondTicks++;
        if (tickEnd - secondStart < 1_000_000_000L) return;
        final double mspt = secondNanos / 1e6 / secondTicks;
        final double tps = secondTicks * 1e9 / (tickEnd - secondStart);
        secondStart = tickEnd;
        secondNanos = 0;
        secondTicks = 0;
        if (test != null) {
            second(test, mspt, tps, tickEnd);
            return; // profiles wait: two changes at once could not be told apart
        }
        if (!profiles.isEmpty() || !active.isEmpty()) schedule(tickEnd);
    }

    private static void schedule(final long nanos) {
        final LocalDateTime now = LocalDateTime.now();
        final int players = Bukkit.getOnlinePlayers().size();
        final List<String> wanted = new ArrayList<>();
        for (final Profile profile : profiles) {
            if (!profile.on || !profile.inHours(now)) continue;
            if (players >= profile.players) enoughPlayers.put(profile.name, nanos);
            final Long last = enoughPlayers.get(profile.name);
            if (last != null && nanos - last <= (players >= profile.players ? Long.MAX_VALUE : PLAYERS_GRACE)) wanted.add(profile.name);
        }
        if (wanted.equals(active)) return;
        LOGGER.info("Time profiles active: {}", wanted.isEmpty() ? "none" : String.join(", ", wanted));
        active = List.copyOf(wanted);
        apply();
    }

    private static void apply() {
        final Map<String, Object> values = new LinkedHashMap<>();
        for (final Profile profile : profiles) if (active.contains(profile.name)) values.putAll(profile.changes);
        if (test != null && test.phases.getLast().on) values.put(test.key, test.value);
        else if (test != null) values.remove(test.key);
        TemplateManager.temporary(MinecraftServer.getServer(), values);
    }

    // ------------------------------------------------------------------ tests

    private static void second(final Test run, final double mspt, final double tps, final long nanos) {
        if (nanos < run.settleUntil) return;
        final Phase phase = run.phases.getLast();
        phase.seconds.add(mspt);
        phase.players += Bukkit.getOnlinePlayers().size();
        for (final var world : MinecraftServer.getServer().getAllLevels()) phase.entities += world.getWorld().getEntityCount();
        if (phase.on) {
            run.slowSeconds = tps < 12 ? run.slowSeconds + 1 : 0;
            if (run.slowSeconds >= 5 && run.phases.get(0).mean() < 40) {
                finish("slow");
                return;
            }
        }
        if (phase.seconds.size() < run.length) return;
        if (run.phases.size() == 4) {
            finish("done");
            return;
        }
        run.phases.add(new Phase(run.phases.size() < 3));
        if (run.phases.getLast().on != phase.on) {
            apply();
            run.settleUntil = System.nanoTime() + SETTLE_SECONDS * 1_000_000_000L;
        }
    }

    private static JsonObject describe(final Test run) {
        final JsonObject out = new JsonObject();
        out.addProperty("t", run.started);
        out.addProperty("key", run.key);
        out.addProperty("from", run.from);
        out.addProperty("to", run.to);
        out.addProperty("length", run.length);
        final JsonArray phases = new JsonArray();
        for (final Phase phase : run.phases) {
            final JsonObject json = new JsonObject();
            json.addProperty("on", phase.on);
            final int n = Math.max(1, phase.seconds.size());
            json.addProperty("players", Math.round(phase.players / n * 10) / 10.0);
            json.addProperty("entities", Math.round(phase.entities / n));
            final JsonArray seconds = new JsonArray();
            for (final double value : phase.seconds) seconds.add(Math.round(value * 100) / 100.0);
            json.add("seconds", seconds);
            phases.add(json);
        }
        out.add("phases", phases);
        return out;
    }

    static JsonObject startTest(final String key, final String text, final int length) throws SiteTuning.Refused {
        if (test != null) throw new SiteTuning.Refused("Já existe um teste rodando");
        if (DreamProfiler.running() || MemoryAnalyzer.status() != null) throw new SiteTuning.Refused("Pare a gravação ou a análise de memória primeiro: ela mudaria o resultado");
        if (length < 20 || length > 600) throw new SiteTuning.Refused("Cada etapa deve ter de 20 a 600 segundos");
        final Object value = SiteTuning.check(key, text);
        final String from = SiteTuning.shown(key);
        if (from.equalsIgnoreCase(String.valueOf(value))) throw new SiteTuning.Refused("O servidor já usa esse valor");
        test = new Test(key, from, value, length);
        test.settleUntil = System.nanoTime() + 2_000_000_000L;
        LOGGER.info("Testing {}: {} -> {}, 4 x {} s", key, from, value, length);
        return state();
    }

    static JsonObject stopTest() throws SiteTuning.Refused {
        if (test == null) throw new SiteTuning.Refused("Nenhum teste rodando");
        finish("stopped");
        return state();
    }

    private static void finish(final String reason) {
        final Test run = test;
        final JsonObject result = describe(run);
        result.addProperty("end", reason);
        test = null;
        apply(); // the old value comes back; keeping the new one is the owner's choice
        final JsonArray tests = array("tests");
        tests.add(result);
        while (tests.size() > KEEP_TESTS) tests.remove(0);
        data.add("tests", tests);
        save();
        LOGGER.info("Test of {} ended ({}); the setting is back to {}", run.key, reason, run.from);
    }

    // ------------------------------------------------------------------ site

    private static JsonArray array(final String name) {
        return data.has(name) && data.get(name).isJsonArray() ? data.getAsJsonArray(name) : new JsonArray();
    }

    static JsonObject state() {
        final JsonObject out = new JsonObject();
        for (final String name : new String[] {"goals", "profiles", "tests"}) out.add(name, array(name).deepCopy());
        final JsonArray now = new JsonArray();
        active.forEach(now::add);
        out.add("active", now);
        out.addProperty("time", LocalDateTime.now().withNano(0).toString());
        if (test != null) {
            final JsonObject running = describe(test);
            final long left = test.settleUntil - System.nanoTime();
            running.addProperty("settling", left > 0 ? left / 1_000_000_000L + 1 : 0);
            out.add("running", running);
        }
        return out;
    }

    /** Replaces the goals or the profiles; every value is checked before anything changes. */
    static JsonObject edit(final JsonObject request) throws SiteTuning.Refused {
        if (request.has("goals")) {
            final JsonArray goals = new JsonArray();
            for (final JsonElement element : request.getAsJsonArray("goals")) {
                final JsonObject goal = new JsonObject();
                goal.addProperty("metric", clean(element.getAsJsonObject().get("metric").getAsString(), 30));
                goal.addProperty("target", element.getAsJsonObject().get("target").getAsDouble());
                goals.add(goal);
            }
            if (goals.size() > 20) throw new SiteTuning.Refused("No máximo 20 metas");
            data.add("goals", goals);
        }
        if (request.has("profiles")) {
            final JsonArray wanted = request.getAsJsonArray("profiles");
            final List<Profile> read = profiles(wanted);
            data.add("profiles", wanted.deepCopy());
            profiles = read;
            if (test == null) {
                active = List.of("\0"); // forces the values to be applied again, even when the same profiles stay on
                schedule(System.nanoTime());
            }
        }
        save();
        return state();
    }

    private static String clean(final String text, final int max) throws SiteTuning.Refused {
        final String out = text.strip();
        if (out.isEmpty() || out.length() > max) throw new SiteTuning.Refused("Use de 1 a " + max + " letras no nome");
        return out;
    }

    private static List<Profile> profiles(final JsonArray array) throws SiteTuning.Refused {
        final List<Profile> out = new ArrayList<>();
        final Set<String> names = new HashSet<>();
        if (array.size() > 20) throw new SiteTuning.Refused("No máximo 20 perfis");
        for (final JsonElement element : array) {
            final JsonObject json = element.getAsJsonObject();
            final String name = clean(json.get("name").getAsString(), 40);
            if (!names.add(name)) throw new SiteTuning.Refused("Dois perfis com o nome " + name);
            final Set<Integer> days = new HashSet<>();
            for (final JsonElement day : json.getAsJsonArray("days")) if (day.getAsInt() >= 1 && day.getAsInt() <= 7) days.add(day.getAsInt());
            if (days.isEmpty()) throw new SiteTuning.Refused(name + ": escolha pelo menos um dia");
            final Map<String, Object> changes = new LinkedHashMap<>();
            for (final Map.Entry<String, JsonElement> e : json.getAsJsonObject("changes").entrySet()) changes.put(e.getKey(), SiteTuning.check(e.getKey(), e.getValue().getAsString()));
            if (changes.isEmpty()) throw new SiteTuning.Refused(name + ": escolha pelo menos uma configuração");
            try {
                out.add(new Profile(name, json.get("on").getAsBoolean(), LocalTime.parse(json.get("from").getAsString()), LocalTime.parse(json.get("to").getAsString()), days,
                    Math.max(0, json.get("players").getAsInt()), changes));
            } catch (final java.time.format.DateTimeParseException ex) {
                throw new SiteTuning.Refused(name + ": horário inválido");
            }
        }
        return out;
    }

    // ------------------------------------------------------------------ file

    private static void load() {
        if (!Files.isRegularFile(FILE)) return;
        try {
            data = JsonParser.parseString(Files.readString(FILE, StandardCharsets.UTF_8)).getAsJsonObject();
            profiles = profiles(array("profiles"));
        } catch (final IOException | RuntimeException | SiteTuning.Refused ex) {
            LOGGER.warn("Could not read {}: time profiles are off", FILE, ex);
        }
    }

    private static void save() {
        try {
            Files.createDirectories(FILE.getParent());
            final Path temp = FILE.resolveSibling("plans.json.tmp");
            Files.writeString(temp, data.toString(), StandardCharsets.UTF_8);
            Files.move(temp, FILE, StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE);
        } catch (final IOException ex) {
            LOGGER.warn("Could not save {}", FILE, ex);
        }
    }
}
