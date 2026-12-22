package com.dreamserver.profiler;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.jspecify.annotations.Nullable;

/**
 * Marks of the plugin modules during one recording. Every thread has its own tree, so threads never wait for each other;
 * the lock of a tree is only contended while the report is being written.
 */
final class ModuleStats {

    static final int MAX_NODES = 512;
    static final int MAX_DEPTH = 32;
    static final String OTHERS = "(outros)";

    static final class Stat {
        long nanos, calls, max;

        void add(final long dt) {
            this.nanos += dt;
            this.calls++;
            if (dt > this.max) this.max = dt;
        }

        void add(final Stat other) {
            this.nanos += other.nanos;
            this.calls += other.calls;
            this.max = Math.max(this.max, other.max);
        }
    }

    static final class Node {
        final Stat stat = new Stat();
        final Map<String, Node> children = new LinkedHashMap<>();

        private void merge(final Node other) {
            this.stat.add(other.stat);
            other.children.forEach((name, child) -> this.children.computeIfAbsent(name, k -> new Node()).merge(child));
        }
    }

    /** Marks of one module: of one thread while recording, of all of them once merged. */
    static final class Data {
        final Node root = new Node();
        final Map<String, Long> counters = new LinkedHashMap<>();
        final Map<String, Map<String, Stat>> groups = new LinkedHashMap<>();
        private int nodes;
        private int groupNames;
        private int depth;
        private int tooDeep;
        private final Node[] open = new Node[MAX_DEPTH];
        private final String[] names = new String[MAX_DEPTH];
        private final long[] starts = new long[MAX_DEPTH];

        synchronized void push(final String stage) {
            if (this.depth == MAX_DEPTH) {
                this.tooDeep++;
                return;
            }
            final Map<String, Node> siblings = (this.depth == 0 ? this.root : this.open[this.depth - 1]).children;
            Node node = siblings.get(stage);
            if (node == null) {
                if (this.nodes >= MAX_NODES) node = siblings.computeIfAbsent(OTHERS, k -> new Node());
                else {
                    this.nodes++;
                    siblings.put(stage, node = new Node());
                }
            }
            this.open[this.depth] = node;
            this.names[this.depth] = stage;
            this.starts[this.depth++] = System.nanoTime();
        }

        synchronized void pop(final String stage, final long now) {
            if (this.tooDeep > 0) {
                this.tooDeep--;
                return;
            }
            int i = this.depth - 1;
            while (i >= 0 && !this.names[i].equals(stage)) i--;
            if (i < 0) return; // it began before the recording
            this.open[i].stat.add(now - this.starts[i]);
            this.depth = i; // an exception may have skipped the end of the stages inside
        }

        synchronized void count(final String counter, final long amount) {
            if (this.counters.size() < MAX_NODES || this.counters.containsKey(counter)) this.counters.merge(counter, amount, Long::sum);
        }

        synchronized void group(final String kind, final String name, final long nanos) {
            final Map<String, Stat> group = this.groups.computeIfAbsent(kind, k -> new HashMap<>());
            Stat stat = group.get(name);
            if (stat == null) {
                if (this.groupNames >= MAX_NODES) stat = group.computeIfAbsent(OTHERS, k -> new Stat());
                else {
                    this.groupNames++;
                    group.put(name, stat = new Stat());
                }
            }
            stat.add(nanos);
        }

        private void merge(final Data other) {
            synchronized (other) {
                this.root.merge(other.root);
                other.counters.forEach((name, amount) -> this.counters.merge(name, amount, Long::sum));
                other.groups.forEach((kind, group) -> {
                    final Map<String, Stat> mine = this.groups.computeIfAbsent(kind, k -> new HashMap<>());
                    group.forEach((name, stat) -> mine.computeIfAbsent(name, k -> new Stat()).add(stat));
                });
            }
        }
    }

    /** Trees of one thread; most threads work for a single module, so the last one is remembered. */
    private static final class ThreadData {
        private @Nullable String lastId;
        private @Nullable Data last;
        private final Map<String, Data> byModule = new HashMap<>();
    }

    private final List<Map.Entry<String, Data>> all = new ArrayList<>(); // guarded by itself
    private final ThreadLocal<ThreadData> local = ThreadLocal.withInitial(ThreadData::new);

    /** Marks of a module on this thread. */
    Data data(final String module) {
        final ThreadData mine = this.local.get();
        if (module.equals(mine.lastId)) return mine.last;
        Data data = mine.byModule.get(module);
        if (data == null) {
            mine.byModule.put(module, data = new Data());
            synchronized (this.all) {
                this.all.add(Map.entry(module, data));
            }
        }
        mine.lastId = module;
        mine.last = data;
        return data;
    }

    /** What all threads marked for a module so far. */
    Data merged(final String module) {
        final List<Map.Entry<String, Data>> copy;
        synchronized (this.all) {
            copy = List.copyOf(this.all);
        }
        final Data out = new Data();
        for (final Map.Entry<String, Data> entry : copy) if (entry.getKey().equals(module)) out.merge(entry.getValue());
        return out;
    }
}
