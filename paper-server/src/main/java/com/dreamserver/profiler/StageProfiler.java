package com.dreamserver.profiler;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.function.Supplier;
import net.minecraft.util.profiling.ProfilerFiller;
import net.minecraft.util.profiling.metrics.MetricCategory;

/**
 * Receives the push/pop zones vanilla already marks in the tick ("levels", "entities", entity types, "blockEntities",
 * "chunkSource", ...) and adds up the time of each path. Only the first {@link #maxDepth} levels are timed; deeper
 * zones (per-goal AI and so on) only move a depth counter, which keeps the cost to a couple of nanoTime calls per
 * entity. Server thread only.
 */
final class StageProfiler implements ProfilerFiller {

    private static final int LAZY_NAMED_DEPTH = 4;
    private final int maxDepth;
    // node arrays; node 0 = tick root
    private String[] name = new String[256];
    private int[] parent = new int[256];
    long[] nanos = new long[256];
    long[] calls = new long[256];
    private final List<Map<String, Integer>> children = new ArrayList<>();
    private int size = 1;
    // open zones
    private final int[] stackNode = new int[512];
    private final long[] stackStart = new long[512];
    private int depth; // includes untimed levels
    long ticks;

    StageProfiler(final int maxDepth) {
        this.maxDepth = Math.max(1, Math.min(64, maxDepth));
        this.name[0] = "tick";
        this.parent[0] = -1;
        this.children.add(null);
    }

    private int child(final int node, final String key) {
        Map<String, Integer> map = this.children.get(node);
        if (map == null) {
            map = new HashMap<>(8); // by text: some zone names are built per call (entity type names)
            this.children.set(node, map);
        }
        Integer found = map.get(key);
        if (found == null) {
            if (this.size == this.name.length) this.grow();
            found = this.size++;
            this.name[found] = key;
            this.parent[found] = node;
            this.children.add(null);
            map.put(key, found);
        }
        return found;
    }

    private void grow() {
        final int n = this.name.length * 2;
        this.name = Arrays.copyOf(this.name, n);
        this.parent = Arrays.copyOf(this.parent, n);
        this.nanos = Arrays.copyOf(this.nanos, n);
        this.calls = Arrays.copyOf(this.calls, n);
    }

    /** The game's own startTick/endTick (Profiler.use scopes) are ignored: the session opens and closes measured ticks. */
    @Override
    public void startTick() {
    }

    @Override
    public void endTick() {
    }

    void open() {
        this.depth = 0;
        this.stackNode[0] = 0;
        this.stackStart[0] = System.nanoTime();
    }

    void close() {
        // close anything left open (exceptions skip pops)
        while (this.depth > 0) this.pop();
        this.nanos[0] += System.nanoTime() - this.stackStart[0];
        this.calls[0]++;
        this.ticks++;
    }

    /** Set when something went wrong: timing stops, the game never sees an exception from the profiler. */
    private boolean broken;

    @Override
    public void push(final String zone) {
        final int d = ++this.depth;
        if (this.broken || d > this.maxDepth || d >= this.stackNode.length) return;
        if (this.stackNode[d - 1] < 0) { // inside an untimed lazy zone: nothing below it is timed either
            this.stackNode[d] = -1;
            return;
        }
        try {
            this.stackNode[d] = this.child(this.stackNode[d - 1], zone);
            this.stackStart[d] = System.nanoTime();
        } catch (final RuntimeException ex) {
            this.broken = true;
            org.slf4j.LoggerFactory.getLogger("DreamProfiler").error("Tick stage timing disabled for this session", ex);
        }
    }

    @Override
    public void push(final Supplier<String> zone) {
        final int d = this.depth + 1;
        // Shallow lazy zones (one per world) are named and timed. Deep ones are per-object names (entity and block
        // entity types, thousands per tick): the entity/block entity hooks time those exactly, so building the name
        // here would only add cost. They are not timed, and neither is anything below them.
        if (d <= LAZY_NAMED_DEPTH) {
            final String name = zone.get();
            // the game names the zones of a command after its whole text, which may hold a password (/login)
            this.push(name == null ? "?" : name.startsWith("/") ? "command" : name.startsWith("execute ") ? "execute" : name.startsWith("prepare ") ? "prepare" : name);
            return;
        }
        this.depth = d;
        if (d < this.stackNode.length) this.stackNode[d] = -1; // its pop must not be timed
    }

    @Override
    public void pop() {
        final int d = this.depth;
        if (d <= 0) return;
        this.depth = d - 1;
        if (this.broken || d > this.maxDepth || d >= this.stackNode.length) return;
        final int node = this.stackNode[d];
        if (node < 0) return; // untimed lazy zone
        this.nanos[node] += System.nanoTime() - this.stackStart[d];
        this.calls[node]++;
    }

    @Override
    public void popPush(final String zone) {
        this.pop();
        this.push(zone);
    }

    @Override
    public void popPush(final Supplier<String> zone) {
        this.pop();
        this.push(zone);
    }

    @Override
    public void markForCharting(final MetricCategory category) {
    }

    @Override
    public void incrementCounter(final String counter, final int amount) {
    }

    @Override
    public void incrementCounter(final Supplier<String> counter, final int amount) {
    }

    int size() {
        return this.size;
    }

    String name(final int node) {
        return this.name[node];
    }

    int parent(final int node) {
        return this.parent[node];
    }
}
