package com.dreamserver.storage;

import com.github.luben.zstd.Zstd;
import com.github.luben.zstd.ZstdCompressCtx;
import com.github.luben.zstd.ZstdDecompressCtx;
import com.github.luben.zstd.ZstdDictCompress;
import com.github.luben.zstd.ZstdDictDecompress;
import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.DataInputStream;
import java.io.DataOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.io.RandomAccessFile;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.function.Consumer;
import java.util.stream.Stream;
import java.util.zip.DeflaterOutputStream;
import java.util.zip.GZIPInputStream;
import java.util.zip.InflaterInputStream;
import net.jpountz.lz4.LZ4BlockInputStream;
import net.jpountz.lz4.LZ4BlockOutputStream;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.nbt.NbtAccounter;
import net.minecraft.nbt.NbtIo;

/**
 * Compares region compression codecs on real chunks read from a world's .mca files.
 * Reports compress/decompress time per chunk and the compressed size, plus NBT read/write cost for scale.
 */
public final class RegionBenchmark {

    private RegionBenchmark() {
    }

    /** Uncompressed NBT bytes of up to {@code limit} chunks found in region/ folders below {@code worldFolder}. */
    public static List<byte[]> loadChunks(final Path worldFolder, final int limit) throws IOException {
        return loadChunks(worldFolder, limit, false);
    }

    /** With lucid, Lucid chunks come too, as the bytes that are compressed for them and not as NBT. */
    static List<byte[]> loadChunks(final Path worldFolder, final int limit, final boolean lucid) throws IOException {
        final List<Path> regions;
        try (Stream<Path> walk = Files.walk(worldFolder)) {
            regions = walk.filter(p -> (p.getFileName().toString().endsWith(".mca") || p.getFileName().toString().endsWith(DreamRegionContainer.EXTENSION))
                    && p.getParent().getFileName().toString().equals("region"))
                .sorted().toList();
        }
        final List<byte[]> out = new ArrayList<>();
        for (final Path region : regions) {
            if (out.size() >= limit) break;
            readRegion(region, out, limit, lucid);
        }
        return out;
    }

    public static List<byte[]> loadChunksFromFile(final Path region, final int limit) throws IOException {
        final List<byte[]> out = new ArrayList<>();
        readRegion(region, out, limit, false);
        return out;
    }

    private static void readRegion(final Path file, final List<byte[]> out, final int limit, final boolean lucid) throws IOException {
        if (file.getFileName().toString().endsWith(DreamRegionContainer.EXTENSION)) {
            try (DreamRegionContainer container = new DreamRegionContainer(file, false)) {
                for (int i = 0; i < 1024 && out.size() < limit; i++) {
                    final byte[] payload = container.read(i);
                    if (payload == null || payload.length < 2) continue;
                    final byte[] raw = lucid && payload[0] == LucidChunks.PAYLOAD_TYPE ? LucidChunks.body(payload) : RegionCodecs.decompressAny(payload[0] & 0x7F, java.util.Arrays.copyOfRange(payload, 1, payload.length));
                    if (raw != null) out.add(raw);
                }
            }
            return;
        }
        try (RandomAccessFile raf = new RandomAccessFile(file.toFile(), "r")) {
            if (raf.length() < 8192) return;
            final int[] offsets = new int[1024];
            for (int i = 0; i < 1024; i++) offsets[i] = raf.readInt();
            for (int i = 0; i < 1024 && out.size() < limit; i++) {
                final int sector = offsets[i] >>> 8;
                if (sector < 2) continue;
                raf.seek(sector * 4096L);
                final int length = raf.readInt();
                if (length <= 1 || sector * 4096L + 4 + length > raf.length()) continue;
                final int type = raf.readUnsignedByte();
                final byte[] data = new byte[length - 1];
                raf.readFully(data);
                final byte[] raw = RegionCodecs.decompressAny(type, data);
                if (raw != null) out.add(raw);
            }
        }
    }

    public interface Codec {
        String name();
        byte[] compress(byte[] raw) throws Exception;
        byte[] decompress(byte[] data, int rawLength) throws Exception;
    }

    private static Codec stream(final String name, final StreamFactory<OutputStream> out, final StreamFactory<InputStream> in) {
        return new Codec() {
            public String name() { return name; }
            public byte[] compress(final byte[] raw) throws Exception {
                final ByteArrayOutputStream bytes = new ByteArrayOutputStream(raw.length / 4 + 64);
                try (OutputStream os = out.wrap(bytes)) { os.write(raw); }
                return bytes.toByteArray();
            }
            public byte[] decompress(final byte[] data, final int rawLength) throws Exception {
                try (InputStream is = in.wrap(new ByteArrayInputStream(data))) { return is.readAllBytes(); }
            }
        };
    }

    private interface StreamFactory<T> {
        T wrap(T stream) throws IOException;
    }

    private static Codec zstd(final String name, final int level, final byte[] dictionary) {
        final ZstdCompressCtx cctx = new ZstdCompressCtx().setLevel(level).setContentSize(true).setChecksum(false);
        final ZstdDecompressCtx dctx = new ZstdDecompressCtx();
        if (dictionary != null) {
            cctx.loadDict(new ZstdDictCompress(dictionary, level));
            dctx.loadDict(new ZstdDictDecompress(dictionary));
        }
        return new Codec() {
            public String name() { return name; }
            public byte[] compress(final byte[] raw) { return cctx.compress(raw); }
            public byte[] decompress(final byte[] data, final int rawLength) { return dctx.decompress(data, rawLength); }
        };
    }

    public record Result(String name, int chunks, long rawBytes, long compressedBytes, double compressMicros, double decompressMicros) {
        public double ratio() { return (double) this.rawBytes / Math.max(1, this.compressedBytes); }
    }

    public static List<Result> run(final List<byte[]> chunks, final int level, final Consumer<String> progress) throws Exception {
        // train on even chunks, measure every codec on odd chunks so the dictionary is not tested on its own samples
        final List<byte[]> train = new ArrayList<>();
        final List<byte[]> test = new ArrayList<>();
        for (int i = 0; i < chunks.size(); i++) (i % 2 == 0 ? train : test).add(chunks.get(i));
        progress.accept("Training zstd dictionary on " + train.size() + " chunks...");
        final long t0 = System.nanoTime();
        final byte[] dict = ZstdDictionaries.train(train, ZstdDictionaries.DEFAULT_DICT_SIZE);
        progress.accept("Dictionary: " + dict.length / 1024 + " KiB, id " + Zstd.getDictIdFromDict(dict) + ", trained in " + (System.nanoTime() - t0) / 1_000_000 + " ms");

        final List<Codec> codecs = new ArrayList<>();
        codecs.add(stream("deflate (vanilla, new zlib per chunk)", DeflaterOutputStream::new, InflaterInputStream::new));
        codecs.add(new Codec() {
            public String name() { return "deflate (reused zlib, level " + level + ")"; }
            public byte[] compress(final byte[] raw) { return RegionCodecs.deflateJava(raw, level); }
            public byte[] decompress(final byte[] data, final int rawLength) throws Exception { return RegionCodecs.inflateJava(data, rawLength); }
        });
        codecs.add(new Codec() {
            public String name() { return "deflate (" + RegionCodecs.nativeDeflateVariant() + ", level " + level + ")"; }
            public byte[] compress(final byte[] raw) throws Exception { return RegionCodecs.deflateNative(raw, level); }
            public byte[] decompress(final byte[] data, final int rawLength) throws Exception { return RegionCodecs.inflateJava(data, rawLength); }
        });
        codecs.add(stream("gzip", java.util.zip.GZIPOutputStream::new, GZIPInputStream::new));
        codecs.add(stream("lz4 (vanilla)", LZ4BlockOutputStream::new, LZ4BlockInputStream::new));
        codecs.add(stream("none", s -> s, s -> s));
        for (final int zl : new int[] {1, 3, 6, 9}) codecs.add(zstd("zstd level " + zl, zl, null));
        for (final int zl : new int[] {1, 3, 6, 9}) codecs.add(zstd("zstd level " + zl + " + dictionary", zl, dict));
        for (final int kib : new int[] {16, 32, 64}) {
            final byte[] small = ZstdDictionaries.train(train, kib * 1024);
            for (final int zl : new int[] {1, 3, 6}) codecs.add(zstd("zstd level " + zl + " + dictionary " + kib + " KiB", zl, small));
        }

        final List<Result> results = new ArrayList<>();
        long raw = 0;
        for (final byte[] c : test) raw += c.length;
        for (final Codec codec : codecs) {
            progress.accept("Measuring " + codec.name() + "...");
            final byte[][] compressed = new byte[test.size()][];
            long bestC = Long.MAX_VALUE, bestD = Long.MAX_VALUE, size = 0;
            for (int round = 0; round < 4; round++) { // first round is warm-up for the JIT
                final long c0 = System.nanoTime();
                for (int i = 0; i < test.size(); i++) compressed[i] = codec.compress(test.get(i));
                final long c1 = System.nanoTime();
                for (int i = 0; i < test.size(); i++) {
                    final byte[] back = codec.decompress(compressed[i], test.get(i).length);
                    if (round == 0 && back.length != test.get(i).length) throw new IllegalStateException(codec.name() + " round-trip failed");
                }
                final long d1 = System.nanoTime();
                if (round > 0) {
                    bestC = Math.min(bestC, c1 - c0);
                    bestD = Math.min(bestD, d1 - c1);
                }
            }
            for (final byte[] b : compressed) size += b.length;
            results.add(new Result(codec.name(), test.size(), raw, size, bestC / 1000.0 / test.size(), bestD / 1000.0 / test.size()));
        }

        // NBT cost for scale
        long nbtRead = Long.MAX_VALUE, nbtWrite = Long.MAX_VALUE;
        for (int round = 0; round < 4; round++) {
            final long r0 = System.nanoTime();
            final List<CompoundTag> tags = new ArrayList<>(test.size());
            for (final byte[] c : test) tags.add(NbtIo.read(new DataInputStream(new ByteArrayInputStream(c)), NbtAccounter.unlimitedHeap()));
            final long r1 = System.nanoTime();
            for (final CompoundTag tag : tags) {
                final ByteArrayOutputStream bytes = new ByteArrayOutputStream(16384);
                NbtIo.write(tag, new DataOutputStream(bytes));
            }
            final long w1 = System.nanoTime();
            if (round > 0) {
                nbtRead = Math.min(nbtRead, r1 - r0);
                nbtWrite = Math.min(nbtWrite, w1 - r1);
            }
        }
        results.add(new Result("(NBT parse / NBT write, no compression)", test.size(), raw, raw, nbtWrite / 1000.0 / test.size(), nbtRead / 1000.0 / test.size()));
        return results;
    }
}
