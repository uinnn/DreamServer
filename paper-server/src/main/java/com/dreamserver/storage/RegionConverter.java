package com.dreamserver.storage;

import java.io.ByteArrayOutputStream;
import java.io.DataOutputStream;
import java.io.IOException;
import java.io.RandomAccessFile;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.util.ArrayList;
import java.util.List;
import java.util.stream.Stream;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * Rewrites region files into another compression before any world is loaded, so a world can move between
 * zstd (DreamServer only) and deflate (readable by vanilla, Paper and map tools). Chunks are copied one by one;
 * timestamps and oversized external chunks are kept. Each file is written to a temp file and moved into place.
 */
public final class RegionConverter {

    private static final Logger LOGGER = LoggerFactory.getLogger("DreamServer");
    private static final int SECTOR = 4096;
    private static final int EXTERNAL_FLAG = 128;

    private RegionConverter() {
    }

    public enum Target { DEFLATE, ZSTD }

    /** Converts every region/*.mca below the server folder's worlds (folders with level.dat). */
    public static void convertAll(final Path serverFolder, final Target target, final int deflateLevel) throws IOException {
        final List<Path> files = new ArrayList<>();
        try (Stream<Path> worlds = Files.list(serverFolder)) {
            for (final Path world : worlds.filter(p -> Files.isRegularFile(p.resolve("level.dat"))).toList()) {
                ZstdDictionaries.loadFolder(world.resolve(ZstdDictionaries.WORLD_SUBDIR)); // needed to read zstd chunks of this world
                try (Stream<Path> walk = Files.walk(world)) {
                    walk.filter(p -> p.getFileName().toString().endsWith(".mca")
                        && p.getParent().getFileName().toString().equals("region")).forEach(files::add);
                }
            }
        }
        if (target == Target.ZSTD && ZstdDictionaries.activeId() == 0) {
            // train before converting so the converted chunks already use a dictionary
            final List<byte[]> samples = new ArrayList<>();
            for (final Path file : files) {
                if (samples.size() >= 4000) break;
                samples.addAll(RegionBenchmark.loadChunksFromFile(file, 4000 - samples.size()));
            }
            if (samples.size() >= 200) {
                final byte[] dictionary = ZstdDictionaries.train(samples, ZstdDictionaries.DEFAULT_DICT_SIZE);
                final List<Path> worldFolders = new ArrayList<>();
                try (Stream<Path> worlds = Files.list(serverFolder)) {
                    worlds.filter(p -> Files.isRegularFile(p.resolve("level.dat"))).forEach(worldFolders::add);
                }
                ZstdDictionaries.save(dictionary, worldFolders);
                ZstdDictionaries.setActive(ZstdDictionaries.register(dictionary));
                LOGGER.info("[convert] trained zstd dictionary {} from {} chunks", Long.toUnsignedString(ZstdDictionaries.activeId()), samples.size());
            }
        }
        long chunks = 0, before = 0, after = 0;
        final long start = System.nanoTime();
        for (final Path file : files) {
            before += Files.size(file);
            chunks += convertFile(file, target, deflateLevel);
            after += Files.size(file);
        }
        LOGGER.info("[convert] {} region files, {} chunks converted to {} in {} s: {} MiB -> {} MiB", files.size(), chunks, target,
            (System.nanoTime() - start) / 1_000_000_000L, before / 1048576, after / 1048576);
    }

    /** Returns the number of chunks rewritten. */
    static int convertFile(final Path file, final Target target, final int deflateLevel) throws IOException {
        final byte[][] payloads = new byte[1024][];
        final int[] types = new int[1024];
        final int[] timestamps = new int[1024];
        int converted = 0;
        try (RandomAccessFile in = new RandomAccessFile(file.toFile(), "r")) {
            if (in.length() < 2L * SECTOR) return 0;
            final int[] offsets = new int[1024];
            for (int i = 0; i < 1024; i++) offsets[i] = in.readInt();
            for (int i = 0; i < 1024; i++) timestamps[i] = in.readInt();
            for (int i = 0; i < 1024; i++) {
                final int sector = offsets[i] >>> 8;
                if (sector < 2) continue;
                in.seek((long) sector * SECTOR);
                final int length = in.readInt();
                if (length <= 0 || (long) sector * SECTOR + 4 + length > in.length()) continue;
                final int type = in.readUnsignedByte();
                final byte[] data = new byte[length - 1];
                in.readFully(data);
                if ((type & EXTERNAL_FLAG) != 0) {
                    // oversized chunk stored in an external .mcc file: keep the stub as is
                    types[i] = type;
                    payloads[i] = data;
                    continue;
                }
                final int wanted = target == Target.ZSTD ? 127 : 2;
                if (type == wanted && !(type == 127 && needsDictionaryUpgrade(data))) {
                    types[i] = type;
                    payloads[i] = data;
                    continue;
                }
                final byte[] raw = RegionCodecs.decompressAny(type, data);
                if (raw == null) {
                    LOGGER.warn("[convert] {}: chunk {} has unreadable data (type {}), kept unchanged", file, i, type);
                    types[i] = type;
                    payloads[i] = data;
                    continue;
                }
                if (target == Target.ZSTD) {
                    final ByteArrayOutputStream bytes = new ByteArrayOutputStream(raw.length / 5 + 64);
                    final DataOutputStream out = new DataOutputStream(bytes);
                    out.writeUTF(ZstdRegionCodec.NAME);
                    out.write(ZstdRegionCodec.compressFrame(raw));
                    payloads[i] = bytes.toByteArray();
                    types[i] = 127;
                } else {
                    payloads[i] = RegionCodecs.deflateJava(raw, deflateLevel);
                    types[i] = 2;
                }
                converted++;
            }
        }
        if (converted == 0) return 0;

        final Path tmp = file.resolveSibling(file.getFileName() + ".converting");
        try (RandomAccessFile out = new RandomAccessFile(tmp.toFile(), "rw")) {
            out.setLength(0);
            final int[] offsets = new int[1024];
            int nextSector = 2;
            out.seek(2L * SECTOR);
            for (int i = 0; i < 1024; i++) {
                if (payloads[i] == null) continue;
                final int length = payloads[i].length + 1;
                final int sectors = (length + 4 + SECTOR - 1) / SECTOR;
                if (sectors > 255) {
                    throw new IOException("chunk " + i + " of " + file + " needs " + sectors + " sectors; keep the original compression");
                }
                out.seek((long) nextSector * SECTOR);
                out.writeInt(length);
                out.writeByte(types[i]);
                out.write(payloads[i]);
                offsets[i] = nextSector << 8 | sectors;
                nextSector += sectors;
            }
            out.setLength((long) nextSector * SECTOR);
            out.seek(0);
            for (int i = 0; i < 1024; i++) out.writeInt(offsets[i]);
            for (int i = 0; i < 1024; i++) out.writeInt(timestamps[i]);
            out.getFD().sync();
        }
        Files.move(tmp, file, StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE);
        return converted;
    }

    /** zstd chunks written without a dictionary are re-encoded once a dictionary exists. */
    private static boolean needsDictionaryUpgrade(final byte[] payload) {
        if (ZstdDictionaries.activeId() == 0) return false;
        try {
            final java.io.DataInputStream in = new java.io.DataInputStream(new java.io.ByteArrayInputStream(payload));
            in.readUTF();
            return com.github.luben.zstd.Zstd.getDictIdFromFrame(in.readAllBytes()) == 0;
        } catch (final IOException ex) {
            return false;
        }
    }
}
