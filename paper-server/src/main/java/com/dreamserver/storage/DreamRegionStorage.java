package com.dreamserver.storage;

import com.dreamserver.template.GlobalSettings;
import java.io.IOException;
import java.io.RandomAccessFile;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Locale;
import java.util.stream.Stream;
import net.minecraft.world.level.chunk.storage.RegionFile;
import net.minecraft.world.level.chunk.storage.RegionStorageInfo;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * Chooses between Anvil (.mca, vanilla) and the DreamServer container (.dreg) and converts between them.
 * With {@code storage.container: dream}, every .mca is converted the first time its region is opened (or all at
 * startup) and deleted only after every chunk was read back and compared byte for byte. With {@code anvil}, any
 * .dreg is converted back to .mca at startup, so the world opens in vanilla, Paper and map tools again.
 */
public final class DreamRegionStorage {

    private static final Logger LOGGER = LoggerFactory.getLogger("DreamServer");
    private static final int SECTOR = 4096;

    private DreamRegionStorage() {
    }

    public static boolean enabled() {
        return GlobalSettings.INSTANCE.regionContainer.trim().toLowerCase(Locale.ROOT).equals("dream");
    }

    public static Path dregPath(final Path mcaPath) {
        final String name = mcaPath.getFileName().toString();
        return mcaPath.resolveSibling(name.substring(0, name.length() - 4) + DreamRegionContainer.EXTENSION);
    }

    /** True when this region exists in either format. */
    public static boolean exists(final Path mcaPath) {
        return Files.isRegularFile(dregPath(mcaPath)) || Files.isRegularFile(mcaPath);
    }

    /** Opens the .dreg of a region, converting its .mca first when only that exists. */
    public static RegionFile open(final RegionStorageInfo info, final Path mcaPath, final Path folder, final boolean sync) throws IOException {
        final Path dreg = dregPath(mcaPath);
        if (!Files.isRegularFile(dreg) && Files.isRegularFile(mcaPath)) {
            anvilToDream(mcaPath, dreg);
        }
        return new RegionFile(info, dreg, folder, sync, new DreamRegionContainer(dreg, sync));
    }

    // ------------------------------------------------------------------ startup conversion

    /** Converts every region of the server's worlds to the configured container. Runs before worlds load. */
    public static void convertAllOnStartup(final Path server) {
        final boolean toDream = enabled();
        try {
            final List<Path> files = new ArrayList<>();
            try (Stream<Path> worlds = Files.list(server)) {
                for (final Path world : worlds.filter(p -> Files.isRegularFile(p.resolve("level.dat"))).toList()) {
                    try (Stream<Path> walk = Files.walk(world)) {
                        walk.filter(p -> {
                            final String name = p.getFileName().toString();
                            final String parent = p.getParent().getFileName().toString();
                            final boolean regionDir = parent.equals("region") || parent.equals("entities") || parent.equals("poi");
                            return regionDir && name.endsWith(toDream ? ".mca" : DreamRegionContainer.EXTENSION);
                        }).forEach(files::add);
                    }
                }
            }
            if (files.isEmpty()) return;
            LOGGER.info("[container] converting {} region files to {} ...", files.size(), toDream ? ".dreg (DreamServer)" : ".mca (Anvil)");
            long before = 0, after = 0;
            final long start = System.nanoTime();
            for (final Path file : files) {
                before += Files.size(file);
                if (toDream) {
                    final Path dreg = dregPath(file);
                    if (Files.isRegularFile(dreg)) continue; // already converted; the .mca is a leftover of an interrupted run
                    anvilToDream(file, dreg);
                    after += Files.size(dreg);
                } else {
                    final String name = file.getFileName().toString();
                    final Path mca = file.resolveSibling(name.substring(0, name.length() - DreamRegionContainer.EXTENSION.length()) + ".mca");
                    dreamToAnvil(file, mca);
                    after += Files.size(mca);
                }
            }
            LOGGER.info("[container] {} region files converted in {} s: {} MiB -> {} MiB", files.size(),
                (System.nanoTime() - start) / 1_000_000_000L, before / 1048576, after / 1048576);
        } catch (final IOException | RuntimeException ex) {
            LOGGER.error("[container] region conversion failed; unconverted files keep their format and still load", ex);
        }
    }

    // ------------------------------------------------------------------ anvil -> dream

    static void anvilToDream(final Path mca, final Path dreg) throws IOException {
        final byte[][] payloads = readAnvil(mca);
        final Path tmp = dreg.resolveSibling(dreg.getFileName() + ".converting");
        Files.deleteIfExists(tmp);
        try (DreamRegionContainer container = new DreamRegionContainer(tmp, false)) {
            for (int i = 0; i < 1024; i++) {
                if (payloads[i] != null) container.write(i, payloads[i]);
            }
        }
        // verify every chunk before the original goes away
        try (DreamRegionContainer check = new DreamRegionContainer(tmp, false)) {
            for (int i = 0; i < 1024; i++) {
                final byte[] back = check.read(i);
                if (!Arrays.equals(back, payloads[i])) {
                    throw new IOException("verification failed for chunk " + i + " of " + mca + "; the .mca was kept");
                }
            }
        }
        Files.move(tmp, dreg, StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING);
        for (final Path external : externalFiles(mca)) Files.deleteIfExists(external);
        Files.delete(mca);
    }

    /** Chunk payloads (compression byte + data) of an .mca; oversized chunks are read from their .mcc. */
    static byte[][] readAnvil(final Path mca) throws IOException {
        final byte[][] payloads = new byte[1024][];
        try (RandomAccessFile in = new RandomAccessFile(mca.toFile(), "r")) {
            if (in.length() < 2L * SECTOR) return payloads;
            final int[] offsets = new int[1024];
            for (int i = 0; i < 1024; i++) offsets[i] = in.readInt();
            final int[] regionXZ = regionCoords(mca);
            for (int i = 0; i < 1024; i++) {
                final int sector = offsets[i] >>> 8;
                if (sector < 2) continue;
                if ((long) sector * SECTOR + 5 > in.length()) continue;
                in.seek((long) sector * SECTOR);
                final int length = in.readInt();
                final int type = in.readUnsignedByte();
                if ((type & 128) != 0) {
                    final Path mcc = mca.resolveSibling("c." + (regionXZ[0] * 32 + (i & 31)) + "." + (regionXZ[1] * 32 + (i >>> 5)) + ".mcc");
                    if (!Files.isRegularFile(mcc)) continue;
                    final byte[] data = Files.readAllBytes(mcc);
                    final byte[] payload = new byte[data.length + 1];
                    payload[0] = (byte) (type & 127);
                    System.arraycopy(data, 0, payload, 1, data.length);
                    payloads[i] = payload;
                } else {
                    if (length <= 1 || (long) sector * SECTOR + 4 + length > in.length()) continue;
                    final byte[] payload = new byte[length];
                    payload[0] = (byte) type;
                    in.readFully(payload, 1, length - 1);
                    payloads[i] = payload;
                }
            }
        }
        return payloads;
    }

    // ------------------------------------------------------------------ dream -> anvil

    static void dreamToAnvil(final Path dreg, final Path mca) throws IOException {
        final byte[][] payloads = new byte[1024][];
        try (DreamRegionContainer container = new DreamRegionContainer(dreg, false)) {
            for (int i = 0; i < 1024; i++) payloads[i] = container.read(i);
        }
        final int[] regionXZ = regionCoords(mca);
        final Path tmp = mca.resolveSibling(mca.getFileName() + ".converting");
        try (RandomAccessFile out = new RandomAccessFile(tmp.toFile(), "rw")) {
            out.setLength(0);
            final int[] offsets = new int[1024];
            final int timestamp = (int) (System.currentTimeMillis() / 1000L);
            int next = 2;
            for (int i = 0; i < 1024; i++) {
                if (payloads[i] == null) continue;
                byte[] payload = payloads[i];
                int sectors = (payload.length + 4 + SECTOR - 1) / SECTOR;
                if (sectors > 255) {
                    // vanilla stores chunks over ~1 MiB in an external .mcc file
                    final Path mcc = mca.resolveSibling("c." + (regionXZ[0] * 32 + (i & 31)) + "." + (regionXZ[1] * 32 + (i >>> 5)) + ".mcc");
                    Files.write(mcc, Arrays.copyOfRange(payload, 1, payload.length));
                    payload = new byte[] {(byte) (payload[0] | 128)};
                    sectors = 1;
                }
                out.seek((long) next * SECTOR);
                out.writeInt(payload.length);
                out.write(payload);
                offsets[i] = next << 8 | sectors;
                next += sectors;
            }
            out.setLength((long) next * SECTOR);
            out.seek(0);
            for (int i = 0; i < 1024; i++) out.writeInt(offsets[i]);
            for (int i = 0; i < 1024; i++) out.writeInt(payloads[i] == null ? 0 : timestamp);
            out.getFD().sync();
        }
        Files.move(tmp, mca, StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING);
        Files.delete(dreg);
    }

    // ------------------------------------------------------------------ helpers

    private static int[] regionCoords(final Path file) {
        final String[] parts = file.getFileName().toString().split("\\.");
        return new int[] {Integer.parseInt(parts[1]), Integer.parseInt(parts[2])};
    }

    private static List<Path> externalFiles(final Path mca) throws IOException {
        final int[] xz = regionCoords(mca);
        final List<Path> out = new ArrayList<>();
        for (int i = 0; i < 1024; i++) {
            final Path mcc = mca.resolveSibling("c." + (xz[0] * 32 + (i & 31)) + "." + (xz[1] * 32 + (i >>> 5)) + ".mcc");
            if (Files.exists(mcc)) out.add(mcc);
        }
        return out;
    }
}
