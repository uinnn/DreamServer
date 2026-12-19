package com.dreamserver.block;

import java.lang.reflect.Constructor;
import java.lang.reflect.Method;
import java.lang.reflect.Proxy;
import java.util.HashMap;
import java.util.Map;
import java.util.Random;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.world.level.BlockGetter;
import net.minecraft.world.level.LevelReader;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.SlabBlock;
import net.minecraft.world.level.block.StairBlock;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.material.FlowingFluid;
import net.minecraft.world.level.material.Fluids;
import org.bukkit.support.environment.AllFeatures;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** The breadth-first slope search must answer exactly what the search of the game answers. */
@AllFeatures
class FluidSlopeTest {

    @Test
    void sameDistanceAsTheGame() throws Exception {
        final Class<?> contextClass = Class.forName(FlowingFluid.class.getName() + "$SpreadContext");
        final Constructor<?> newContext = contextClass.getDeclaredConstructor(FlowingFluid.class, BlockGetter.class, BlockPos.class);
        final Method old = FlowingFluid.class.getDeclaredMethod("getSlopeDistance", LevelReader.class, BlockPos.class, int.class, Direction.class, BlockState.class, contextClass);
        final Method now = FlowingFluid.class.getDeclaredMethod("dreamSlopeDistance", LevelReader.class, BlockPos.class, Direction.class, BlockState.class, contextClass, int.class);
        final Method isHole = contextClass.getDeclaredMethod("isHole", BlockPos.class);
        newContext.setAccessible(true);
        old.setAccessible(true);
        now.setAccessible(true);

        final BlockState air = Blocks.AIR.defaultBlockState();
        final BlockState stone = Blocks.STONE.defaultBlockState();
        final BlockState[] floor = {
            air, air, air, air, air, stone, stone, Blocks.WATER.defaultBlockState(), Fluids.FLOWING_WATER.getFlowing(5, false).createLegacyBlock(),
            Blocks.STONE_SLAB.defaultBlockState(), Blocks.OAK_STAIRS.defaultBlockState().setValue(StairBlock.FACING, Direction.EAST),
            Blocks.STONE_SLAB.defaultBlockState().setValue(SlabBlock.WATERLOGGED, true), Blocks.OAK_FENCE.defaultBlockState(), null // null = not loaded
        };
        final Random random = new Random(26);
        final BlockPos origin = new BlockPos(-3, 64, 5);
        final int[] answers = new int[1001];

        for (int world = 0; world < 20_000; ++world) {
            final Map<BlockPos, BlockState> blocks = new HashMap<>();
            final int holes = random.nextInt(60) + 3;
            final int obstacles = random.nextInt(floor.length) + 1;
            for (int x = -8; x <= 8; ++x) {
                for (int z = -8; z <= 8; ++z) {
                    blocks.put(origin.offset(x, 0, z), random.nextBoolean() ? air : floor[random.nextInt(obstacles)]);
                    blocks.put(origin.offset(x, -1, z), random.nextInt(holes) == 0 ? air : stone);
                }
            }
            final LevelReader level = (LevelReader) Proxy.newProxyInstance(LevelReader.class.getClassLoader(), new Class<?>[]{LevelReader.class}, (proxy, method, args) -> switch (method.getName()) {
                case "getBlockState", "getBlockStateIfLoaded" -> blocks.get((BlockPos) args[0]);
                default -> throw new UnsupportedOperationException(method.toString());
            });
            for (final FlowingFluid fluid : new FlowingFluid[]{Fluids.FLOWING_WATER, Fluids.WATER}) {
                for (final Direction direction : Direction.Plane.HORIZONTAL) {
                    final BlockPos start = origin.relative(direction);
                    final BlockState state = blocks.get(start);
                    if (state == null || (boolean) isHole.invoke(newContext.newInstance(fluid, level, origin), start)) continue; // the game does not search from a hole
                    final int expected = (int) old.invoke(fluid, level, start, 1, direction.getOpposite(), state, newContext.newInstance(fluid, level, origin));
                    ++answers[expected];
                    assertEquals(expected, (int) now.invoke(fluid, level, start, direction.getOpposite(), state, newContext.newInstance(fluid, level, origin), 1000));
                    for (int limit = 0; limit <= 4; ++limit) {
                        final int limited = (int) now.invoke(fluid, level, start, direction.getOpposite(), state, newContext.newInstance(fluid, level, origin), limit);
                        assertEquals(expected <= limit ? expected : 1000, limited);
                    }
                }
            }
        }
        for (final int answer : new int[]{1, 2, 3, 4, 1000}) assertTrue(answers[answer] > 100, "not tried enough: " + answer);
    }
}
