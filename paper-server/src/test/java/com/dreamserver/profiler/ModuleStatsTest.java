package com.dreamserver.profiler;

import com.dreamserver.api.profiler.ProfilerModule;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import com.google.gson.stream.JsonWriter;
import java.io.IOException;
import java.io.StringWriter;
import java.util.Map;
import org.bukkit.plugin.Plugin;
import org.bukkit.support.environment.Normal;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

@Normal
class ModuleStatsTest {

    private static ModuleStats.Node at(final ModuleStats.Data data, final String... path) {
        ModuleStats.Node node = data.root;
        for (final String name : path) node = node.children.get(name);
        return node;
    }

    private static void mark(final ModuleStats.Data data, final String stage) {
        data.push(stage);
        data.pop(stage, System.nanoTime());
    }

    @Test
    void stagesNestAndSameNamesAddUp() {
        final ModuleStats stats = new ModuleStats();
        for (int i = 0; i < 3; i++) {
            final ModuleStats.Data d = stats.data("terra");
            d.push("chunk");
            mark(d, "trees");
            d.pop("chunk", System.nanoTime());
        }
        final ModuleStats.Data all = stats.merged("terra");
        assertEquals(3, at(all, "chunk").stat.calls);
        assertEquals(3, at(all, "chunk", "trees").stat.calls);
        assertTrue(at(all, "chunk").stat.nanos >= at(all, "chunk", "trees").stat.nanos);
        assertTrue(stats.merged("other").root.children.isEmpty());
    }

    @Test
    void endWithoutBeginningIsIgnored() { // the recording began in the middle of a stage
        final ModuleStats.Data d = new ModuleStats().data("a");
        d.pop("chunk", System.nanoTime());
        d.push("chunk");
        d.pop("other", System.nanoTime());
        d.pop("chunk", System.nanoTime());
        assertEquals(1, at(d, "chunk").stat.calls);
        assertEquals(1, d.root.children.size());
    }

    @Test
    void exceptionInsideAStageDoesNotBreakTheNextOnes() {
        final ModuleStats.Data d = new ModuleStats().data("a");
        d.push("chunk");
        d.push("broken"); // never ends
        d.pop("chunk", System.nanoTime());
        mark(d, "chunk");
        assertEquals(2, at(d, "chunk").stat.calls);
        assertEquals(0, at(d, "chunk", "broken").stat.calls);
        assertEquals(1, d.root.children.size());
    }

    @Test
    void threadsAreAddedTogether() throws InterruptedException {
        final ModuleStats stats = new ModuleStats();
        final Thread[] threads = new Thread[4];
        for (int t = 0; t < threads.length; t++) {
            threads[t] = new Thread(() -> {
                for (int i = 0; i < 1000; i++) {
                    final ModuleStats.Data d = stats.data("a");
                    mark(d, "work");
                    d.count("things", 2);
                    d.group("biome", "forest", 5);
                }
            });
            threads[t].start();
        }
        for (final Thread thread : threads) thread.join();
        final ModuleStats.Data all = stats.merged("a");
        assertEquals(4000, at(all, "work").stat.calls);
        assertEquals(8000L, all.counters.get("things"));
        assertEquals(20000, all.groups.get("biome").get("forest").nanos);
        assertEquals(5, all.groups.get("biome").get("forest").max);
    }

    @Test
    void memoryHasALimit() {
        final ModuleStats.Data d = new ModuleStats().data("a");
        for (int i = 0; i < ModuleStats.MAX_NODES + 50; i++) {
            mark(d, "s" + i);
            d.group("g", "n" + i, 1);
        }
        assertEquals(ModuleStats.MAX_NODES + 1, d.root.children.size());
        assertEquals(50, at(d, ModuleStats.OTHERS).stat.calls);
        assertEquals(50, d.groups.get("g").get(ModuleStats.OTHERS).calls);
        for (int i = 0; i < 40; i++) d.push("deep");
        for (int i = 0; i < 40; i++) d.pop("deep", System.nanoTime());
        mark(d, "s0");
        assertEquals(2, at(d, "s0").stat.calls);
    }

    @Test
    void aModuleThatFailsDoesNotSpoilTheReport() throws IOException {
        final Plugin plugin = mock(Plugin.class);
        when(plugin.isEnabled()).thenReturn(true);
        when(plugin.getName()).thenReturn("Test");
        final ProfilerModule good = ProfilerModules.create(plugin, "good", "Good").context(() -> Map.of("db-password", "hunter2")).per("chunks", "chunk").gauge("queue", "items", () -> 4);
        final ProfilerModule bad = ProfilerModules.create(plugin, "bad", "Bad").context(() -> { throw new IllegalStateException("test"); });
        try {
            final ModuleStats stats = new ModuleStats();
            stats.data("good").count("chunks", 7);
            final ProfilerModules.Gauges gauges = new ProfilerModules.Gauges();
            gauges.sample();
            final StringWriter out = new StringWriter();
            final JsonWriter w = new JsonWriter(out);
            w.beginObject();
            ProfilerModules.write(w, stats, gauges);
            w.endObject();
            final JsonObject first = JsonParser.parseString(out.toString()).getAsJsonObject().getAsJsonArray("modules").get(0).getAsJsonObject();
            final JsonObject second = JsonParser.parseString(out.toString()).getAsJsonObject().getAsJsonArray("modules").get(1).getAsJsonObject();
            assertTrue(first.get("failed").getAsBoolean());
            assertFalse(second.has("failed"));
            assertFalse(out.toString().contains("hunter2"));
            assertEquals(7, second.getAsJsonArray("counters").get(0).getAsJsonArray().get(1).getAsInt());
            assertEquals(4, second.getAsJsonArray("gauges").get(0).getAsJsonArray().get(2).getAsInt());
        } finally {
            good.unregister();
            bad.unregister();
        }
    }
}
