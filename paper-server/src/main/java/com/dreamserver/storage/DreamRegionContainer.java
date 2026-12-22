package com.dreamserver.storage;

import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.channels.FileChannel;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.nio.file.StandardOpenOption;
import java.util.zip.CRC32C;
import org.jspecify.annotations.Nullable;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * Region container without 4 KiB sectors ({@code r.X.Z.dreg}). Chunks are appended one after another, so a 1.4 KiB chunk
 * takes 1.4 KiB + 20 bytes instead of a whole 4 KiB sector.
 *
 * <pre>
 * header (8256 bytes)
 *   0   "DREG" magic, u16 version, u16 reserved, then reserved bytes up to 64
 *   64  1024 entries: u32 record offset (0 = absent), u32 record length (record header + payload)
 * records, appended from byte 8256
 *   u16 0xD7EA marker, u16 local chunk index, u32 payload length, u64 sequence, u32 CRC32C(payload), payload
 *   payload = the exact Anvil chunk payload: 1 compression byte (2 deflate, 127 dreamserver:zstd, ...) + data
 *   a payload length of 0 is a tombstone (chunk deleted)
 * </pre>
 *
 * Crash safety: a record is written before its header entry points to it. Every read verifies marker, index and CRC;
 * when anything does not match, the index is rebuilt by scanning all records, the newest valid record per chunk wins
 * and tombstones remove chunks. When dead records exceed 30% of the file, live records are copied to a temp file that
 * atomically replaces the region file.
 */
public final class DreamRegionContainer implements java.io.Closeable {

    private static final Logger LOGGER = LoggerFactory.getLogger("DreamServer");
    public static final String EXTENSION = ".dreg";
    private static final int MAGIC = 0x44524547; // "DREG"
    private static final short VERSION = 1;
    private static final int ENTRIES_OFFSET = 64;
    public static final int HEADER_SIZE = ENTRIES_OFFSET + 1024 * 8;
    private static final short MARKER = (short) 0xD7EA;
    private static final int RECORD_HEADER = 2 + 2 + 4 + 8 + 4;
    private static final double COMPACT_GARBAGE_FRACTION = 0.30;
    private static final double CLOSE_GARBAGE_FRACTION = 0.10;
    private static final long COMPACT_MIN_GARBAGE = 64 * 1024;

    private final Path path;
    private final boolean sync;
    private FileChannel file;
    private static final int SCAN_BLOCK = 128 * 1024;

    private final int[] offsets = new int[1024];
    private final int[] lengths = new int[1024];
    private long end;
    private long garbage;
    private long sequence;
    private boolean closed;
    private boolean cold; // header byte 8: every chunk was recompressed by the cold tier and nothing changed since

    public DreamRegionContainer(final Path path, final boolean sync) throws IOException {
        this.path = path;
        this.sync = sync;
        this.file = open(path, sync);
        if (this.file.size() < HEADER_SIZE) {
            this.initialise();
        } else {
            this.load();
        }
    }

    private static FileChannel open(final Path path, final boolean sync) throws IOException {
        return sync
            ? FileChannel.open(path, StandardOpenOption.CREATE, StandardOpenOption.READ, StandardOpenOption.WRITE, StandardOpenOption.DSYNC)
            : FileChannel.open(path, StandardOpenOption.CREATE, StandardOpenOption.READ, StandardOpenOption.WRITE);
    }

    private void initialise() throws IOException {
        final ByteBuffer header = ByteBuffer.allocate(HEADER_SIZE);
        header.putInt(0, MAGIC);
        header.putShort(4, VERSION);
        writeFully(this.file, header, 0);
        this.file.truncate(HEADER_SIZE);
        this.end = HEADER_SIZE;
    }

    private void load() throws IOException {
        final ByteBuffer header = ByteBuffer.allocate(HEADER_SIZE);
        readFully(this.file, header, 0);
        if (header.getInt(0) != MAGIC) {
            throw new IOException("Not a DreamServer region file: " + this.path);
        }
        if (header.getShort(4) > VERSION) {
            throw new IOException("Region file " + this.path + " was written by a newer DreamServer (format " + header.getShort(4) + ")");
        }
        long live = 0;
        final long size = this.file.size();
        boolean valid = true;
        for (int i = 0; i < 1024; i++) {
            this.offsets[i] = header.getInt(ENTRIES_OFFSET + i * 8);
            this.lengths[i] = header.getInt(ENTRIES_OFFSET + i * 8 + 4);
            if (this.offsets[i] != 0) {
                if (this.offsets[i] < HEADER_SIZE || (long) this.offsets[i] + this.lengths[i] > size || this.lengths[i] < RECORD_HEADER) {
                    valid = false;
                }
                live += this.lengths[i];
            }
        }
        this.end = size;
        this.cold = header.get(8) == 1;
        // the newest sequence is needed for new writes; scanning is cheap (record headers only)
        if (!valid) {
            LOGGER.warn("Region file {} has an inconsistent index, rebuilding it from its records", this.path);
            this.rebuild();
        } else {
            this.sequence = this.scanRecords();
            this.garbage = Math.max(0, this.end - HEADER_SIZE - live);
        }
    }

    // ------------------------------------------------------------------ reads

    /** The Anvil-style payload (compression byte + data) of a chunk, or null when absent. */
    public synchronized byte @Nullable [] read(final int index) throws IOException {
        this.ensureOpen();
        if (this.offsets[index] == 0) {
            return null;
        }
        final byte[] payload = this.readRecord(this.offsets[index], this.lengths[index], index);
        if (payload != null) {
            return payload;
        }
        LOGGER.warn("Chunk {} of {} failed verification, rebuilding the index", index, this.path);
        this.rebuild();
        return this.offsets[index] == 0 ? null : this.readRecord(this.offsets[index], this.lengths[index], index);
    }

    public synchronized boolean has(final int index) {
        return this.offsets[index] != 0;
    }

    private byte @Nullable [] readRecord(final long offset, final int length, final int index) throws IOException {
        if (length < RECORD_HEADER || offset + length > this.end) return null;
        final ByteBuffer record = ByteBuffer.allocate(length);
        readFully(this.file, record, offset);
        if (record.getShort(0) != MARKER || (record.getShort(2) & 0xFFFF) != index) return null;
        final int payloadLength = record.getInt(4);
        if (payloadLength <= 0 || RECORD_HEADER + payloadLength != length) return null;
        final byte[] payload = new byte[payloadLength];
        record.get(RECORD_HEADER, payload);
        final CRC32C crc = new CRC32C();
        crc.update(payload);
        return (int) crc.getValue() == record.getInt(16) ? payload : null;
    }

    // ------------------------------------------------------------------ writes

    /** Appends a new version of a chunk, then points the index at it. */
    public synchronized void write(final int index, final byte[] payload) throws IOException {
        this.ensureOpen();
        this.markHot();
        final long offset = this.end;
        final int length = this.append(index, payload);
        if (this.offsets[index] != 0) this.garbage += this.lengths[index];
        this.setEntry(index, (int) offset, length);
        this.maybeCompact();
    }

    public synchronized void delete(final int index) throws IOException {
        this.ensureOpen();
        this.markHot();
        if (this.offsets[index] == 0) return;
        final long before = this.end;
        this.append(index, new byte[0]); // tombstone so a rebuild does not bring the chunk back
        this.garbage += this.lengths[index] + (this.end - before);
        this.setEntry(index, 0, 0);
        this.maybeCompact();
    }

    private int append(final int index, final byte[] payload) throws IOException {
        if (this.end + RECORD_HEADER + (long) payload.length > Integer.MAX_VALUE) {
            throw new IOException("Region file " + this.path + " would exceed 2 GiB");
        }
        final ByteBuffer record = ByteBuffer.allocate(RECORD_HEADER + payload.length);
        final CRC32C crc = new CRC32C();
        crc.update(payload);
        record.putShort(MARKER).putShort((short) index).putInt(payload.length).putLong(++this.sequence).putInt((int) crc.getValue()).put(payload);
        record.flip();
        writeFully(this.file, record, this.end);
        this.end += record.capacity();
        return record.capacity();
    }

    private void setEntry(final int index, final int offset, final int length) throws IOException {
        this.offsets[index] = offset;
        this.lengths[index] = length;
        final ByteBuffer entry = ByteBuffer.allocate(8).putInt(offset).putInt(length);
        entry.flip();
        writeFully(this.file, entry, ENTRIES_OFFSET + index * 8L);
    }

    // ------------------------------------------------------------------ recovery and compaction

    /**
     * Walks the record headers: returns the newest sequence and cuts off a torn tail (a crash while appending),
     * so new records are never written after garbage that a later rebuild would stop at.
     */
    private long scanRecords() throws IOException {
        long max = 0;
        long position = HEADER_SIZE;
        // many records for each read: one read for each of the up to 1024 chunks took most of the time of opening a region
        final ByteBuffer block = ByteBuffer.allocate((int) Math.min(SCAN_BLOCK, Math.max(RECORD_HEADER, this.end - HEADER_SIZE)));
        long blockStart = 0;
        long blockEnd = 0;
        while (position + RECORD_HEADER <= this.end) {
            if (position + RECORD_HEADER > blockEnd) {
                blockStart = position;
                blockEnd = Math.min(this.end, position + block.capacity());
                block.clear().limit((int) (blockEnd - blockStart));
                readFully(this.file, block, blockStart);
            }
            final int head = (int) (position - blockStart);
            final int payloadLength = block.getInt(head + 4);
            if (block.getShort(head) != MARKER || payloadLength < 0 || position + RECORD_HEADER + payloadLength > this.end) break;
            max = Math.max(max, block.getLong(head + 8));
            position += RECORD_HEADER + (long) payloadLength;
        }
        if (position < this.end) {
            boolean referenced = false;
            for (int i = 0; i < 1024; i++) {
                if (this.offsets[i] != 0 && (long) this.offsets[i] + this.lengths[i] > position) referenced = true;
            }
            if (referenced) {
                // the index points past the last readable record: rebuild instead of truncating live data
                LOGGER.warn("Region file {} has unreadable records the index points to, rebuilding it", this.path);
                this.rebuild();
                return this.sequence;
            }
            LOGGER.warn("Region file {} ends with {} bytes of an interrupted write, removing them", this.path, this.end - position);
            this.file.truncate(position);
            this.end = position;
        }
        return max;
    }

    /** Rebuilds the index from the records: newest valid record per chunk wins, tombstones delete. */
    private void rebuild() throws IOException {
        final long[] bestSequence = new long[1024];
        final int[] offsets = new int[1024];
        final int[] lengths = new int[1024];
        long position = HEADER_SIZE;
        long maxSequence = 0;
        long live = 0;
        final long size = this.file.size();
        final ByteBuffer head = ByteBuffer.allocate(RECORD_HEADER);
        while (position + RECORD_HEADER <= size) {
            head.clear();
            readFully(this.file, head, position);
            final int payloadLength = head.getInt(4);
            if (head.getShort(0) != MARKER || payloadLength < 0 || position + RECORD_HEADER + payloadLength > size) {
                break; // torn tail write: everything after it is unusable
            }
            final int index = head.getShort(2) & 0x3FF;
            final long seq = head.getLong(8);
            final int length = RECORD_HEADER + payloadLength;
            final boolean ok = payloadLength == 0 || this.readRecord(position, length, index) != null;
            if (ok && seq >= bestSequence[index]) {
                bestSequence[index] = seq;
                offsets[index] = payloadLength == 0 ? 0 : (int) position;
                lengths[index] = payloadLength == 0 ? 0 : length;
            }
            maxSequence = Math.max(maxSequence, seq);
            position += length;
        }
        this.end = position;
        this.file.truncate(position);
        for (int i = 0; i < 1024; i++) {
            this.setEntry(i, offsets[i], lengths[i]);
            live += lengths[i];
        }
        this.sequence = maxSequence;
        this.garbage = Math.max(0, this.end - HEADER_SIZE - live);
        this.file.force(true);
    }

    private void maybeCompact() throws IOException {
        if (this.garbage < COMPACT_MIN_GARBAGE || this.garbage < (this.end - HEADER_SIZE) * COMPACT_GARBAGE_FRACTION) {
            return;
        }
        this.compact();
    }

    /** Copies live records into a new file and atomically replaces this one. */
    public synchronized void compact() throws IOException {
        this.ensureOpen();
        final Path tmp = this.path.resolveSibling(this.path.getFileName() + ".compact");
        final int[] newOffsets = new int[1024];
        final int[] newLengths = new int[1024];
        try (FileChannel out = FileChannel.open(tmp, StandardOpenOption.CREATE, StandardOpenOption.TRUNCATE_EXISTING, StandardOpenOption.WRITE)) {
            long position = HEADER_SIZE;
            for (int i = 0; i < 1024; i++) {
                if (this.offsets[i] == 0) continue;
                final ByteBuffer record = ByteBuffer.allocate(this.lengths[i]);
                readFully(this.file, record, this.offsets[i]);
                record.flip();
                writeFully(out, record, position);
                newOffsets[i] = (int) position;
                newLengths[i] = this.lengths[i];
                position += this.lengths[i];
            }
            final ByteBuffer header = ByteBuffer.allocate(HEADER_SIZE);
            header.putInt(0, MAGIC);
            header.putShort(4, VERSION);
            for (int i = 0; i < 1024; i++) {
                header.putInt(ENTRIES_OFFSET + i * 8, newOffsets[i]);
                header.putInt(ENTRIES_OFFSET + i * 8 + 4, newLengths[i]);
            }
            writeFully(out, header, 0);
            out.force(true);
            this.end = position;
        }
        this.file.close();
        Files.move(tmp, this.path, StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE);
        this.file = open(this.path, this.sync);
        System.arraycopy(newOffsets, 0, this.offsets, 0, 1024);
        System.arraycopy(newLengths, 0, this.lengths, 0, 1024);
        this.garbage = 0;
    }

    // ------------------------------------------------------------------ cold tier

    public synchronized boolean isCold() {
        return this.cold;
    }

    /** Marks every chunk as recompressed by the cold tier; any later write clears the mark. */
    public synchronized void markCold() throws IOException {
        this.cold = true;
        writeFully(this.file, ByteBuffer.wrap(new byte[] {1}), 8);
    }

    private void markHot() throws IOException {
        if (this.cold) {
            this.cold = false;
            writeFully(this.file, ByteBuffer.wrap(new byte[] {0}), 8);
        }
    }

    // ------------------------------------------------------------------ lifecycle

    public synchronized void flush() throws IOException {
        if (!this.closed) this.file.force(true);
    }

    public synchronized void close() throws IOException {
        if (this.closed) return;
        // nobody waits for a region that closes: a good moment to give back what old versions of its chunks take
        if (this.garbage >= COMPACT_MIN_GARBAGE && this.garbage >= (this.end - HEADER_SIZE) * CLOSE_GARBAGE_FRACTION) {
            try {
                this.compact();
            } catch (final IOException ex) {
                LOGGER.warn("Could not compact {}, it stays as it is", this.path, ex);
            }
        }
        this.closed = true;
        try {
            this.file.force(true);
        } finally {
            this.file.close();
        }
    }

    public synchronized int chunkCount() {
        int n = 0;
        for (final int offset : this.offsets) if (offset != 0) n++;
        return n;
    }

    public synchronized long garbageBytes() {
        return this.garbage;
    }

    public synchronized long fileBytes() {
        return this.end;
    }

    public Path path() {
        return this.path;
    }

    private void ensureOpen() throws IOException {
        if (this.closed) throw new IOException("Region file " + this.path + " is closed");
    }

    private static void readFully(final FileChannel channel, final ByteBuffer buffer, final long position) throws IOException {
        long at = position;
        while (buffer.hasRemaining()) {
            final int n = channel.read(buffer, at);
            if (n < 0) throw new IOException("Unexpected end of region file");
            at += n;
        }
    }

    private static void writeFully(final FileChannel channel, final ByteBuffer buffer, final long position) throws IOException {
        long at = position;
        while (buffer.hasRemaining()) {
            at += channel.write(buffer, at);
        }
    }
}
