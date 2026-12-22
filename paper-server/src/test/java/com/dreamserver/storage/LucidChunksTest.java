package com.dreamserver.storage;

import com.dreamserver.template.GlobalSettings;
import java.io.IOException;
import java.nio.file.Path;
import java.util.Random;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.nbt.ListTag;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.chunk.LevelChunkSection;
import net.minecraft.world.level.chunk.PalettedContainerFactory;
import org.bukkit.support.RegistryHelper;
import org.bukkit.support.environment.AllFeatures;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import static org.junit.jupiter.api.Assertions.*;

/** Nobody who reads a chunk can take the blocks from someone else who reads or writes it. */
@AllFeatures
class LucidChunksTest {

    private static final int SECTIONS = 24;
    private final LevelChunkSection[] sections = new LevelChunkSection[SECTIONS];
    private String format;
    private String container;

    @BeforeEach
    void lucid() {
        this.format = GlobalSettings.INSTANCE.chunkFormat;
        this.container = GlobalSettings.INSTANCE.regionContainer;
        GlobalSettings.INSTANCE.chunkFormat = "lucid";
        GlobalSettings.INSTANCE.regionContainer = "dream";
        LucidChunks.factory = PalettedContainerFactory.create(RegistryHelper.registryAccess());
    }

    @AfterEach
    void back() {
        GlobalSettings.INSTANCE.chunkFormat = this.format;
        GlobalSettings.INSTANCE.regionContainer = this.container;
        LucidChunks.factory = null;
    }

    private CompoundTag chunk(final int seed) {
        final Random random = new Random(seed);
        final CompoundTag chunk = new CompoundTag();
        chunk.putString("Status", "minecraft:full");
        final ListTag list = new ListTag();
        for (int s = 0; s < SECTIONS; s++) {
            final LevelChunkSection section = new LevelChunkSection(LucidChunks.factory.createForBlockStates(), LucidChunks.factory.createForBiomes());
            final int kinds = 1 + random.nextInt(s % 3 == 0 ? 2 : 60);
            for (int i = 0; i < 4096; i++) section.setBlockState(i & 15, i >> 8, i >> 4 & 15, Block.stateById(random.nextInt(kinds)), false);
            this.sections[s] = section;
            final CompoundTag tag = new CompoundTag();
            assertTrue(LucidChunks.attach(tag, section));
            tag.putByte("Y", (byte) s);
            list.add(tag);
        }
        chunk.put("sections", list);
        return chunk;
    }

    private void same(final CompoundTag chunk) {
        final ListTag list = chunk.getListOrEmpty("sections");
        assertEquals(SECTIONS, list.size());
        for (int s = 0; s < SECTIONS; s++) {
            final CompoundTag tag = list.getCompoundOrEmpty(s);
            assertEquals(s, tag.getByteOr("Y", (byte) -1));
            final LucidChunks.Section got = LucidChunks.takeDecoded(tag);
            assertNotNull(got);
            for (int i = 0; i < 4096; i++) {
                final BlockState expected = this.sections[s].getBlockState(i & 15, i >> 8, i >> 4 & 15);
                assertSame(expected, got.blocks().get(i & 15, i >> 8, i >> 4 & 15));
            }
            got.blocks().set(0, 0, 0, Blocks.DIAMOND_BLOCK.defaultBlockState()); // whoever reads may change what it got
        }
    }

    @Test
    void readWhileTheWriteWaits() throws IOException {
        final CompoundTag waiting = this.chunk(1);
        this.same(waiting.copy());
        this.same(waiting);
        this.same(LucidChunks.decode(LucidChunks.encode(waiting), false));
        this.same(LucidChunks.decode(LucidChunks.encode(waiting), false)); // written again
    }

    @Test
    void readByTwo() throws IOException {
        final CompoundTag read = LucidChunks.decode(LucidChunks.encode(this.chunk(2)), false);
        final CompoundTag other = read.copy();
        this.same(read);
        this.same(other);
        this.same(read);
    }

    @Test
    void completeNbtLeavesTheChunkAlone() throws IOException {
        final CompoundTag waiting = this.chunk(3);
        final CompoundTag nbt = LucidChunks.materialize(waiting);
        assertFalse(LucidChunks.isMarked(nbt));
        for (int s = 0; s < SECTIONS; s++) assertTrue(nbt.getListOrEmpty("sections").getCompoundOrEmpty(s).contains("block_states"));
        this.same(waiting);
        final CompoundTag converted = LucidChunks.decode(LucidChunks.fromNbtPayload(LucidChunks.toNbtPayload(LucidChunks.encode(this.dated(waiting))), tag -> tag), false);
        this.same(converted);
    }

    private CompoundTag dated(final CompoundTag chunk) {
        chunk.putInt("DataVersion", net.minecraft.SharedConstants.getCurrentVersion().dataVersion().version());
        return chunk;
    }

    @Test
    void neverWithoutBlocks() {
        final CompoundTag lost = this.chunk(4);
        lost.getListOrEmpty("sections").getCompoundOrEmpty(5).putLongArray("dream:lucid", new long[0]); // the blocks did not come along
        assertThrows(IOException.class, () -> LucidChunks.encode(lost));
        assertThrows(IllegalStateException.class, () -> LucidChunks.materialize(lost));
    }

    @Test
    void recompressedReadsTheSame() throws IOException {
        final byte[] cold = LucidChunks.recompress(LucidChunks.encode(this.chunk(5)), 19);
        assertNotNull(cold);
        this.same(LucidChunks.decode(cold, false));
    }

    /** Records of all sizes, so that their headers fall everywhere in the blocks that are read when a region opens. */
    @Test
    void regionOpensAfterManyWrites(@TempDir final Path folder) throws IOException {
        final Path file = folder.resolve("r.0.0.dreg");
        final byte[][] written = new byte[1024][];
        final Random random = new Random(6);
        for (int round = 0; round < 4; round++) {
            try (DreamRegionContainer region = new DreamRegionContainer(file, false)) {
                for (int i = 0; i < 1024; i++) assertArrayEquals(written[i], region.read(i));
                for (int n = 0; n < 700; n++) {
                    final int i = random.nextInt(1024);
                    written[i] = new byte[1 + random.nextInt(n % 50 == 0 ? 300_000 : 6000)];
                    random.nextBytes(written[i]);
                    region.write(i, written[i]);
                }
            }
        }
        java.nio.file.Files.write(file, new byte[] {1, 2, 3, 4, 5, 6, 7, 8, 9, 10, 11, 12, 13, 14, 15, 16, 17, 18, 19, 20, 21, 22, 23}, java.nio.file.StandardOpenOption.APPEND); // a crash while writing
        for (int round = 0; round < 2; round++) {
            try (DreamRegionContainer region = new DreamRegionContainer(file, false)) {
                for (int i = 0; i < 1024; i++) assertArrayEquals(written[i], region.read(i));
            }
        }
    }
}
