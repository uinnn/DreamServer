package com.dreamserver.storage;

import java.io.ByteArrayInputStream;
import java.io.DataInputStream;
import java.io.DataOutputStream;
import java.io.IOException;
import java.io.OutputStream;
import java.io.RandomAccessFile;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;
import java.util.stream.Stream;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.nbt.ListTag;
import net.minecraft.nbt.NbtAccounter;
import net.minecraft.nbt.NbtIo;
import net.minecraft.nbt.Tag;

/**
 * Measures where a server's disk space goes: folders, region file layout (useful data vs sector padding and
 * free sectors), what each chunk is made of, and how much each storage technique would save on this data.
 * Read-only: never writes to world files.
 */
public final class DiskAnalyzer {

    private static final int SECTOR = 4096;

    private DiskAnalyzer() {
    }

    // ================================================================== folders

    public record Entry(String name, long bytes) {
    }

    public record WorldFolders(String world, long total, List<Entry> parts) {
    }

    /** Top-level folders/files of the server, largest first. */
    public static List<Entry> topLevel(final Path server) throws IOException {
        final List<Entry> out = new ArrayList<>();
        try (Stream<Path> list = Files.list(server)) {
            for (final Path p : list.toList()) {
                out.add(new Entry(p.getFileName().toString() + (Files.isDirectory(p) ? "/" : ""), size(p)));
            }
        }
        out.sort(Comparator.comparingLong(Entry::bytes).reversed());
        return out;
    }

    /** Every world (folder with level.dat) split into dimension/data folders. */
    public static List<WorldFolders> worlds(final Path server) throws IOException {
        final List<WorldFolders> out = new ArrayList<>();
        try (Stream<Path> list = Files.list(server)) {
            for (final Path world : list.filter(p -> Files.isRegularFile(p.resolve("level.dat"))).sorted().toList()) {
                out.add(folders(world));
            }
        }
        return out;
    }

    /** Sizes of any folder (a world or a single dimension) split into region/entities/poi/data parts. */
    public static WorldFolders folders(final Path folder) throws IOException {
        final Map<String, Long> parts = new TreeMap<>();
        try (Stream<Path> walk = Files.walk(folder)) {
            for (final Path file : walk.filter(Files::isRegularFile).toList()) {
                parts.merge(category(folder.relativize(file)), Files.size(file), Long::sum);
            }
        }
        final List<Entry> entries = new ArrayList<>();
        parts.forEach((k, v) -> entries.add(new Entry(k, v)));
        entries.sort(Comparator.comparingLong(Entry::bytes).reversed());
        return new WorldFolders(folder.getFileName().toString(), entries.stream().mapToLong(Entry::bytes).sum(), entries);
    }

    /** "region", "nether/region", "entities", "playerdata"... */
    private static String category(final Path rel) {
        final List<String> dirs = new ArrayList<>();
        for (int i = 0; i < rel.getNameCount() - 1; i++) dirs.add(rel.getName(i).toString());
        if (dirs.isEmpty()) return "(files)";
        for (int i = 0; i < dirs.size(); i++) {
            final String d = dirs.get(i);
            if (d.equals("region") || d.equals("entities") || d.equals("poi")) {
                final String dim = dimension(dirs.subList(0, i));
                return dim.isEmpty() ? d : dim + "/" + d;
            }
        }
        return dirs.get(0);
    }

    private static String dimension(final List<String> path) {
        if (path.isEmpty()) return "";
        final String joined = String.join("/", path);
        if (joined.contains("DIM-1") || joined.contains("the_nether")) return "nether";
        if (joined.contains("DIM1") || joined.contains("the_end")) return "end";
        return path.get(path.size() - 1);
    }

    private static long size(final Path path) throws IOException {
        if (Files.isRegularFile(path)) return Files.size(path);
        try (Stream<Path> walk = Files.walk(path)) {
            return walk.filter(Files::isRegularFile).mapToLong(p -> {
                try {
                    return Files.size(p);
                } catch (final IOException ex) {
                    return 0;
                }
            }).sum();
        }
    }

    // ================================================================== region layout

    public static final class Layout {
        public int files;
        public long fileBytes;
        public long headerBytes;
        public long payloadBytes;      // length field + type + compressed data
        public long paddingBytes;      // allocated sectors minus payload
        public long freeSectorBytes;   // sectors no chunk points to
        public long chunks;
        public long externalChunks;
        public long externalBytes;
        public final Map<String, Long> compression = new TreeMap<>();

        public long wasted() {
            return this.paddingBytes + this.freeSectorBytes;
        }
    }

    /** Region file layout for every .mca under the folders named {@code kind} ("region", "entities" or "poi"). */
    public static Layout layout(final Path world, final String kind) throws IOException {
        final Layout layout = new Layout();
        for (final Path file : regionFiles(world, kind)) {
            final long length = Files.size(file);
            layout.files++;
            layout.fileBytes += length;
            if (length < 2L * SECTOR) continue;
            layout.headerBytes += 2L * SECTOR;
            long used = 0;
            try (RandomAccessFile raf = new RandomAccessFile(file.toFile(), "r")) {
                final int[] offsets = new int[1024];
                for (int i = 0; i < 1024; i++) offsets[i] = raf.readInt();
                for (int i = 0; i < 1024; i++) {
                    final int sector = offsets[i] >>> 8;
                    final int count = offsets[i] & 0xFF;
                    if (sector < 2 || count == 0) continue;
                    if ((long) sector * SECTOR + 5 > length) continue;
                    raf.seek((long) sector * SECTOR);
                    final int dataLength = raf.readInt();
                    final int type = raf.readUnsignedByte();
                    layout.chunks++;
                    used += (long) count * SECTOR;
                    final long payload = Math.min((long) count * SECTOR, 4L + dataLength);
                    layout.payloadBytes += payload;
                    layout.paddingBytes += (long) count * SECTOR - payload;
                    if ((type & 128) != 0) {
                        layout.externalChunks++;
                    }
                    layout.compression.merge(compressionName(type & 127), 1L, Long::sum);
                }
            }
            layout.freeSectorBytes += Math.max(0, length - 2L * SECTOR - used);
        }
        // DreamServer .dreg containers: no sector padding, dead records count as free space until compaction
        try (Stream<Path> walk = Files.walk(world)) {
            for (final Path file : walk.filter(p -> p.getFileName().toString().endsWith(DreamRegionContainer.EXTENSION)
                && p.getParent().getFileName().toString().equals(kind)).toList()) {
                final long length = Files.size(file);
                layout.files++;
                layout.fileBytes += length;
                layout.headerBytes += DreamRegionContainer.HEADER_SIZE;
                try (RandomAccessFile raf = new RandomAccessFile(file.toFile(), "r")) {
                    long live = 0;
                    for (int i = 0; i < 1024; i++) {
                        raf.seek(64 + i * 8L);
                        final int offset = raf.readInt();
                        final int len = raf.readInt();
                        if (offset == 0) continue;
                        layout.chunks++;
                        live += len;
                        raf.seek(offset + 20L);
                        layout.compression.merge(compressionName(raf.readUnsignedByte() & 127) + " (.dreg)", 1L, Long::sum);
                    }
                    layout.payloadBytes += live;
                    layout.freeSectorBytes += Math.max(0, length - DreamRegionContainer.HEADER_SIZE - live);
                }
            }
        }
        try (Stream<Path> walk = Files.walk(world)) {
            layout.externalBytes = walk.filter(p -> p.getFileName().toString().endsWith(".mcc")).mapToLong(p -> {
                try {
                    return Files.size(p);
                } catch (final IOException ex) {
                    return 0;
                }
            }).sum();
        }
        return layout;
    }

    static String compressionName(final int type) {
        return switch (type) {
            case 1 -> "gzip";
            case 2 -> "deflate";
            case 3 -> "none";
            case 4 -> "lz4";
            case 127 -> "zstd/custom";
            default -> "type " + type;
        };
    }

    static List<Path> regionFiles(final Path world, final String kind) throws IOException {
        try (Stream<Path> walk = Files.walk(world)) {
            return walk.filter(p -> p.getFileName().toString().endsWith(".mca") && p.getParent().getFileName().toString().equals(kind)).sorted().toList();
        }
    }

    // ================================================================== chunk content

    public static final class Content {
        public int chunks;
        public long rawBytes;
        public int virgin;            // InhabitedTime == 0
        public long virginCompressed;
        public long sections;
        public long airSections;
        public final Map<String, Long> fields = new LinkedHashMap<>();       // top-level fields (uncompressed)
        public final Map<String, Long> sectionFields = new LinkedHashMap<>(); // inside sections (uncompressed)
        public final Map<String, Long> status = new TreeMap<>();
        // compressed totals (deflate level 6) per variant
        public long deflate;
        public long noLight;
        public long noHeightmaps;
        public long noAirSections;
        public long allThree;
        public long zstd3;
        public long zstd19;
    }

    /** Analyzes up to {@code limit} chunks of the world's terrain region files, spread over all files. */
    public static Content content(final Path world, final int limit) throws IOException {
        final Content c = new Content();
        final List<Path> files = regionFiles(world, "region");
        if (files.isEmpty()) return c;
        final int perFile = Math.max(1, (int) Math.ceil(limit / (double) files.size()));
        for (final Path file : files) {
            if (c.chunks >= limit) break;
            for (final byte[] raw : RegionBenchmark.loadChunksFromFile(file, Math.min(perFile, limit - c.chunks))) {
                analyze(c, raw);
            }
        }
        return c;
    }

    private static void analyze(final Content c, final byte[] raw) throws IOException {
        final CompoundTag tag = NbtIo.read(new DataInputStream(new ByteArrayInputStream(raw)), NbtAccounter.unlimitedHeap());
        c.chunks++;
        c.rawBytes += raw.length;
        for (final String key : tag.keySet()) {
            c.fields.merge(key, sizeOf(key, tag.get(key)), Long::sum);
        }
        c.status.merge(tag.getStringOr("Status", "?"), 1L, Long::sum);

        final CompoundTag noLight = tag.copy();
        final CompoundTag noHeightmaps = tag.copy();
        final CompoundTag noAir = tag.copy();
        final CompoundTag all = tag.copy();
        noHeightmaps.remove("Heightmaps");
        all.remove("Heightmaps");
        final ListTag sections = tag.getListOrEmpty("sections");
        c.sections += sections.size();
        for (int i = 0; i < sections.size(); i++) {
            final CompoundTag section = sections.getCompoundOrEmpty(i);
            for (final String key : section.keySet()) {
                c.sectionFields.merge(key, sizeOf(key, section.get(key)), Long::sum);
            }
            if (isAirOnly(section)) c.airSections++;
        }
        stripLight(noLight);
        stripLight(all);
        dropAirSections(noAir);
        dropAirSections(all);

        final byte[] deflated = RegionCodecs.deflateJava(raw, 6);
        c.deflate += deflated.length;
        c.noLight += RegionCodecs.deflateJava(bytes(noLight), 6).length;
        c.noHeightmaps += RegionCodecs.deflateJava(bytes(noHeightmaps), 6).length;
        c.noAirSections += RegionCodecs.deflateJava(bytes(noAir), 6).length;
        c.allThree += RegionCodecs.deflateJava(bytes(all), 6).length;
        c.zstd3 += com.github.luben.zstd.Zstd.compress(raw, 3).length;
        c.zstd19 += com.github.luben.zstd.Zstd.compress(raw, 19).length;
        if (tag.getLongOr("InhabitedTime", 0L) == 0L) {
            c.virgin++;
            c.virginCompressed += deflated.length;
        }
    }

    private static boolean isAirOnly(final CompoundTag section) {
        final CompoundTag states = section.getCompoundOrEmpty("block_states");
        final ListTag palette = states.getListOrEmpty("palette");
        if (palette.size() != 1) return false;
        final String name = palette.getCompoundOrEmpty(0).getStringOr("Name", "");
        return name.equals("minecraft:air") || name.equals("minecraft:cave_air") || name.equals("minecraft:void_air");
    }

    private static void stripLight(final CompoundTag chunk) {
        final ListTag sections = chunk.getListOrEmpty("sections");
        for (int i = 0; i < sections.size(); i++) {
            final CompoundTag section = sections.getCompoundOrEmpty(i);
            section.remove("BlockLight");
            section.remove("SkyLight");
        }
    }

    private static void dropAirSections(final CompoundTag chunk) {
        final ListTag sections = chunk.getListOrEmpty("sections");
        final ListTag kept = new ListTag();
        for (int i = 0; i < sections.size(); i++) {
            final CompoundTag section = sections.getCompoundOrEmpty(i);
            if (!isAirOnly(section)) kept.add(section);
        }
        chunk.put("sections", kept);
    }

    private static byte[] bytes(final CompoundTag tag) throws IOException {
        final java.io.ByteArrayOutputStream out = new java.io.ByteArrayOutputStream(32768);
        NbtIo.write(tag, new DataOutputStream(out));
        return out.toByteArray();
    }

    /** Serialized size of one named tag (type byte + name + payload). */
    private static long sizeOf(final String key, final Tag value) throws IOException {
        final CountingStream counter = new CountingStream();
        final DataOutputStream out = new DataOutputStream(counter);
        final CompoundTag wrapper = new CompoundTag();
        wrapper.put(key, value);
        NbtIo.write(wrapper, out);
        return counter.count - 1; // minus the end tag of the wrapper
    }

    private static final class CountingStream extends OutputStream {
        long count;

        @Override
        public void write(final int b) {
            this.count++;
        }

        @Override
        public void write(final byte[] b, final int off, final int len) {
            this.count += len;
        }
    }
}
