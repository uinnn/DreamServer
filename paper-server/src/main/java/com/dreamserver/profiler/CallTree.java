package com.dreamserver.profiler;

import it.unimi.dsi.fastutil.ints.Int2IntOpenHashMap;
import it.unimi.dsi.fastutil.objects.Object2IntOpenHashMap;
import java.util.ArrayList;
import java.util.List;

/**
 * Aggregated stack samples of one thread group: a prefix tree of frames stored in flat int arrays (no object per
 * node), so millions of samples cost a few MB at most.
 */
final class CallTree {

    static final int MAX_NODES = 400_000;

    private final List<String> frames;
    private final Object2IntOpenHashMap<String> frameIds;
    // node arrays: frame id, parent node, total samples, self samples
    private int[] frame;
    private int[] parent;
    private int[] total;
    private int[] self;
    private int size = 1; // node 0 is the root
    private final it.unimi.dsi.fastutil.longs.Long2IntOpenHashMap edges = new it.unimi.dsi.fastutil.longs.Long2IntOpenHashMap();
    long samples;
    long truncated;
    /** When each sample was taken (tenths of a second since the start) and the node it ended in. */
    static final int MAX_TIMED = 1_000_000; // 8 MB; about 5 hours of one busy thread
    final it.unimi.dsi.fastutil.ints.IntArrayList at = new it.unimi.dsi.fastutil.ints.IntArrayList();
    final it.unimi.dsi.fastutil.ints.IntArrayList leaf = new it.unimi.dsi.fastutil.ints.IntArrayList();

    CallTree(final List<String> frames, final Object2IntOpenHashMap<String> frameIds) {
        this(frames, frameIds, 1024);
    }

    CallTree(final List<String> frames, final Object2IntOpenHashMap<String> frameIds, final int capacity) {
        this.frame = new int[capacity];
        this.parent = new int[capacity];
        this.total = new int[capacity];
        this.self = new int[capacity];
        this.frames = frames;
        this.frameIds = frameIds;
        this.frame[0] = -1;
        this.parent[0] = -1;
        this.edges.defaultReturnValue(-1);
    }

    int frameId(final String name) {
        int id = this.frameIds.getInt(name);
        if (id == -1) {
            id = this.frames.size();
            this.frames.add(name);
            this.frameIds.put(name, id);
        }
        return id;
    }

    /** Adds one sample taken {@code tenths} of a second after the start, see {@link #add(int[], int)}. */
    void add(final int[] stack, final int length, final long tenths) {
        final int node = this.add(stack, length);
        if (this.at.size() >= MAX_TIMED) return;
        this.at.add((int) Math.max(0, tenths));
        this.leaf.add(node);
    }

    /** Adds one sample; {@code stack} goes from the root (index 0) to the leaf. Returns the node of the leaf. */
    int add(final int[] stack, final int length) {
        this.samples++;
        int node = 0;
        this.total[0]++;
        for (int i = 0; i < length; i++) {
            final long key = ((long) node << 32) | (stack[i] & 0xFFFFFFFFL);
            int child = this.edges.get(key);
            if (child == -1) {
                if (this.size >= MAX_NODES) {
                    this.truncated++;
                    break;
                }
                child = this.size++;
                if (child >= this.frame.length) this.grow();
                this.frame[child] = stack[i];
                this.parent[child] = node;
                this.edges.put(key, child);
            }
            node = child;
            this.total[node]++;
        }
        this.self[node]++;
        return node;
    }

    private void grow() {
        final int n = this.frame.length * 2;
        this.frame = java.util.Arrays.copyOf(this.frame, n);
        this.parent = java.util.Arrays.copyOf(this.parent, n);
        this.total = java.util.Arrays.copyOf(this.total, n);
        this.self = java.util.Arrays.copyOf(this.self, n);
    }

    int size() {
        return this.size;
    }

    /** Flat arrays for the report: [frame, parent, total, self] per node, node 0 = root. */
    int[][] export() {
        return new int[][] {
            java.util.Arrays.copyOf(this.frame, this.size),
            java.util.Arrays.copyOf(this.parent, this.size),
            java.util.Arrays.copyOf(this.total, this.size),
            java.util.Arrays.copyOf(this.self, this.size)
        };
    }

    /** Samples per frame where it is the leaf (self time), for the hot-method table. */
    List<int[]> selfByFrame() {
        final Int2IntOpenHashMap sum = new Int2IntOpenHashMap();
        for (int i = 1; i < this.size; i++) {
            if (this.self[i] > 0) sum.addTo(this.frame[i], this.self[i]);
        }
        final List<int[]> out = new ArrayList<>(sum.size());
        sum.int2IntEntrySet().forEach(e -> out.add(new int[] {e.getIntKey(), e.getIntValue()}));
        out.sort((a, b) -> Integer.compare(b[1], a[1]));
        return out;
    }
}
