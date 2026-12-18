package com.dreamserver.world;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.function.UnaryOperator;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.nbt.DoubleTag;
import net.minecraft.nbt.FloatTag;
import net.minecraft.nbt.ListTag;
import net.minecraft.nbt.Tag;
import net.minecraft.resources.Identifier;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.Mirror;
import net.minecraft.world.level.block.Rotation;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.block.state.properties.AttachFace;
import net.minecraft.world.level.block.state.properties.BlockStateProperties;
import net.minecraft.world.level.block.state.properties.DoubleBlockHalf;
import net.minecraft.world.level.block.state.properties.Half;
import net.minecraft.world.level.block.state.properties.Property;
import net.minecraft.world.level.block.state.properties.SlabType;
import net.minecraft.world.level.chunk.PalettedContainerFactory;
import org.jspecify.annotations.Nullable;

/**
 * Other versions of a model: {@code rotate:90 mirror:x flip swap:stone=deepslate theme:oak=spruce repeat:3x1x2 scale:2 crop},
 * one after the other. Wrong ones give an {@link IllegalArgumentException} that can be shown to who wrote them.
 */
public final class ModelChange {

    public static final List<String> EXAMPLES = List.of("rotate:90", "rotate:180", "rotate:270", "mirror:x", "mirror:z", "flip", "swap:stone=deepslate", "theme:oak=spruce", "repeat:2x1x2", "scale:2", "crop");
    private static final long MAX_BLOCKS = 64_000_000L;

    private ModelChange() {
    }

    public static AreaModel apply(final AreaModel model, final String changes, final PalettedContainerFactory factory) {
        AreaModel out = model;
        for (final String change : changes.trim().toLowerCase(Locale.ROOT).split("\\s+")) if (!change.isEmpty()) out = one(out, change, factory);
        return out;
    }

    private static AreaModel one(final AreaModel m, final String change, final PalettedContainerFactory f) {
        final int colon = change.indexOf(':');
        final String name = colon < 0 ? change : change.substring(0, colon), value = colon < 0 ? "" : change.substring(colon + 1);
        return switch (name) {
            case "rotate" -> switch (value) {
                case "90" -> quarter(m, f);
                case "180" -> quarter(quarter(m, f), f);
                case "270" -> quarter(quarter(quarter(m, f), f), f);
                default -> throw new IllegalArgumentException("rotate takes 90, 180 or 270");
            };
            case "mirror" -> switch (value) {
                case "x" -> turned(m, f, m.sizeX, m.sizeZ, (x, z) -> m.sizeX - 1 - x, (x, z) -> z, state -> state.mirror(Mirror.FRONT_BACK),
                    (x, z) -> m.sizeX - x, (x, z) -> z, yaw -> -yaw, Mirror.FRONT_BACK::mirror);
                case "z" -> turned(m, f, m.sizeX, m.sizeZ, (x, z) -> x, (x, z) -> m.sizeZ - 1 - z, state -> state.mirror(Mirror.LEFT_RIGHT),
                    (x, z) -> x, (x, z) -> m.sizeZ - z, yaw -> 180 - yaw, Mirror.LEFT_RIGHT::mirror);
                default -> throw new IllegalArgumentException("mirror takes x or z");
            };
            case "flip" -> flip(m, f);
            case "swap" -> swap(m, f, swaps(value));
            case "theme" -> theme(m, f, value);
            case "repeat" -> repeat(m, f, value);
            case "scale" -> scale(m, f, number(value, 2, 8, "scale takes 2 to 8"));
            case "crop" -> crop(m, f);
            default -> throw new IllegalArgumentException("there is no change called " + name + "; use rotate, mirror, flip, swap, theme, repeat, scale or crop");
        };
    }

    private static int number(final String text, final int min, final int max, final String wrong) {
        try {
            final int value = Integer.parseInt(text);
            if (value >= min && value <= max) return value;
        } catch (final NumberFormatException ignored) {
        }
        throw new IllegalArgumentException(wrong);
    }

    static Block block(final String name) {
        final Identifier id = Identifier.tryParse(name.trim().toLowerCase(Locale.ROOT));
        return (id == null ? java.util.Optional.<Block>empty() : BuiltInRegistries.BLOCK.getOptional(id)).orElseThrow(() -> new IllegalArgumentException("there is no block called " + name));
    }

    /** An empty model of another size, for the same place in the world. */
    private static AreaModel sized(final AreaModel from, final long x, final long y, final long z, final boolean entities) {
        if (x * y * z > MAX_BLOCKS) throw new IllegalArgumentException(String.format(Locale.ROOT, "the result would have %,d blocks, the most is %,d", x * y * z, MAX_BLOCKS));
        final AreaModel out = new AreaModel((int) x, (int) y, (int) z, new ArrayList<>(), from.entities != null && entities ? new ArrayList<>() : null);
        out.origin = from.origin;
        out.mainBiome = from.mainBiome();
        return out;
    }

    private interface Each {
        void at(int x, int y, int z, BlockState state);
    }

    private static void blocks(final AreaModel m, final Each each) {
        for (int y = 0; y < m.sizeY; y++) {
            for (int z = 0; z < m.sizeZ; z++) {
                for (int x = 0; x < m.sizeX; x++) {
                    final BlockState state = m.get(x, y, z);
                    if (!state.isAir()) each.at(x, y, z, state);
                }
            }
        }
    }

    private static CompoundTag at(final CompoundTag blockEntity, final int x, final int y, final int z) {
        final BlockPos old = AreaModel.position(blockEntity);
        return AreaModel.movedBlockEntity(blockEntity, x - old.getX(), y - old.getY(), z - old.getZ());
    }

    // ------------------------------------------------------------------ turning

    private interface Cell {
        int of(int x, int z);
    }

    private interface Point {
        double of(double x, double z);
    }

    private interface Yaw {
        float of(float yaw);
    }

    private static AreaModel quarter(final AreaModel m, final PalettedContainerFactory f) { // clockwise, seen from above
        return turned(m, f, m.sizeZ, m.sizeX, (x, z) -> m.sizeZ - 1 - z, (x, z) -> x, state -> state.rotate(Rotation.CLOCKWISE_90),
            (x, z) -> m.sizeZ - z, (x, z) -> x, yaw -> yaw + 90, Rotation.CLOCKWISE_90::rotate);
    }

    private static AreaModel turned(final AreaModel m, final PalettedContainerFactory f, final int sizeX, final int sizeZ, final Cell newX, final Cell newZ, final UnaryOperator<BlockState> state,
                                    final Point pointX, final Point pointZ, final Yaw yaw, final UnaryOperator<Direction> direction) {
        final AreaModel out = sized(m, sizeX, m.sizeY, sizeZ, true);
        final Map<BlockState, BlockState> known = new HashMap<>();
        blocks(m, (x, y, z, old) -> out.set(f, newX.of(x, z), y, newZ.of(x, z), known.computeIfAbsent(old, state)));
        for (final CompoundTag tag : m.blockEntities) {
            final BlockPos pos = AreaModel.position(tag);
            out.blockEntities.add(at(tag, newX.of(pos.getX(), pos.getZ()), pos.getY(), newZ.of(pos.getX(), pos.getZ())));
        }
        for (final CompoundTag tag : m.data) {
            final BlockPos pos = AreaModel.position(tag);
            out.data.add(at(tag, newX.of(pos.getX(), pos.getZ()), pos.getY(), newZ.of(pos.getX(), pos.getZ())));
        }
        if (m.entities != null) for (final CompoundTag tag : m.entities) out.entities.add(turnedEntity(tag, newX, newZ, pointX, pointZ, yaw, direction));
        return out;
    }

    private static CompoundTag turnedEntity(final CompoundTag tag, final Cell newX, final Cell newZ, final Point pointX, final Point pointZ, final Yaw yaw, final UnaryOperator<Direction> direction) {
        final CompoundTag copy = tag.copy();
        final ListTag pos = tag.getListOrEmpty("Pos"), moved = new ListTag();
        if (pos.size() == 3) {
            final double x = pos.getDoubleOr(0, 0), z = pos.getDoubleOr(2, 0);
            moved.add(DoubleTag.valueOf(pointX.of(x, z)));
            moved.add(pos.get(1).copy());
            moved.add(DoubleTag.valueOf(pointZ.of(x, z)));
            copy.put("Pos", moved);
        }
        final ListTag rotation = tag.getListOrEmpty("Rotation"), turned = new ListTag();
        if (rotation.size() == 2) {
            turned.add(FloatTag.valueOf(yaw.of(rotation.getFloatOr(0, 0))));
            turned.add(rotation.get(1).copy());
            copy.put("Rotation", turned);
        }
        tag.getIntArray("block_pos").filter(at -> at.length == 3).ifPresent(at -> copy.putIntArray("block_pos", new int[] {newX.of(at[0], at[2]), at[1], newZ.of(at[0], at[2])}));
        tag.getByte("Facing").ifPresent(facing -> { // item frames, also on floors and ceilings
            final Direction old = Direction.from3DDataValue(facing);
            if (old.getAxis().isHorizontal()) copy.putByte("Facing", (byte) direction.apply(old).get3DDataValue());
        });
        tag.getByte("facing").ifPresent(facing -> copy.putByte("facing", (byte) direction.apply(Direction.from2DDataValue(facing)).get2DDataValue())); // paintings
        final ListTag passengers = tag.getListOrEmpty("Passengers");
        if (!passengers.isEmpty()) {
            final ListTag all = new ListTag();
            for (final Tag passenger : passengers) if (passenger instanceof final CompoundTag p) all.add(turnedEntity(p, newX, newZ, pointX, pointZ, yaw, direction));
            copy.put("Passengers", all);
        }
        return copy;
    }

    /** Upside down. Entities are left out: nothing can stand on the ceiling. */
    private static AreaModel flip(final AreaModel m, final PalettedContainerFactory f) {
        final AreaModel out = sized(m, m.sizeX, m.sizeY, m.sizeZ, false);
        final Map<BlockState, BlockState> known = new HashMap<>();
        blocks(m, (x, y, z, old) -> out.set(f, x, m.sizeY - 1 - y, z, known.computeIfAbsent(old, ModelChange::flipped)));
        for (final CompoundTag tag : m.blockEntities) {
            final BlockPos pos = AreaModel.position(tag);
            out.blockEntities.add(at(tag, pos.getX(), m.sizeY - 1 - pos.getY(), pos.getZ()));
        }
        for (final CompoundTag tag : m.data) out.data.add(at(tag, AreaModel.position(tag).getX(), m.sizeY - 1 - AreaModel.position(tag).getY(), AreaModel.position(tag).getZ()));
        return out;
    }

    private static BlockState flipped(final BlockState state) {
        BlockState out = state;
        for (final Property<?> property : state.getProperties()) {
            final Object value = state.getValue(property);
            final Object other = switch (value) {
                case Direction.UP -> Direction.DOWN;
                case Direction.DOWN -> Direction.UP;
                case Half.TOP -> Half.BOTTOM;
                case Half.BOTTOM -> Half.TOP;
                case SlabType.TOP -> SlabType.BOTTOM;
                case SlabType.BOTTOM -> SlabType.TOP;
                case DoubleBlockHalf.UPPER -> DoubleBlockHalf.LOWER;
                case DoubleBlockHalf.LOWER -> DoubleBlockHalf.UPPER;
                case AttachFace.FLOOR -> AttachFace.CEILING;
                case AttachFace.CEILING -> AttachFace.FLOOR;
                default -> value;
            };
            if (other != value && property.getPossibleValues().contains(other)) out = with(out, property, other);
        }
        if (state.hasProperty(BlockStateProperties.HANGING)) out = out.setValue(BlockStateProperties.HANGING, !state.getValue(BlockStateProperties.HANGING)); // lanterns
        if (state.hasProperty(BlockStateProperties.UP) && state.hasProperty(BlockStateProperties.DOWN)) {
            out = out.setValue(BlockStateProperties.UP, state.getValue(BlockStateProperties.DOWN)).setValue(BlockStateProperties.DOWN, state.getValue(BlockStateProperties.UP));
        }
        return out;
    }

    @SuppressWarnings({"unchecked", "rawtypes"})
    private static BlockState with(final BlockState state, final Property property, final Object value) {
        return (BlockState) state.setValue(property, (Comparable) value);
    }

    // ------------------------------------------------------------------ other blocks

    private static Map<Block, Block> swaps(final String value) {
        final Map<Block, Block> out = new HashMap<>();
        for (final String pair : value.split(",")) {
            final String[] sides = pair.split("=");
            if (sides.length != 2) throw new IllegalArgumentException("swap is written as swap:stone=deepslate,dirt=mud");
            out.put(block(sides[0]), block(sides[1]));
        }
        return out;
    }

    /** Every block of one material becomes the same block of another: planks, stairs, doors, logs. */
    private static AreaModel theme(final AreaModel m, final PalettedContainerFactory f, final String value) {
        final Map<Block, Block> swaps = new HashMap<>();
        for (final String pair : value.split(",")) {
            final String[] sides = pair.split("=");
            if (sides.length != 2 || sides[0].isEmpty() || sides[1].isEmpty()) throw new IllegalArgumentException("theme is written as theme:oak=spruce");
            int found = 0;
            for (final Block block : BuiltInRegistries.BLOCK) {
                final Identifier id = BuiltInRegistries.BLOCK.getKey(block);
                final String path = id.getPath();
                if (sides[0].equals("oak") && (path.contains("dark_oak") || path.contains("pale_oak"))) continue; // other woods
                final String other = ("_" + path + "_").replace("_" + sides[0] + "_", "_" + sides[1] + "_");
                final Identifier target = Identifier.tryBuild(id.getNamespace(), other.substring(1, other.length() - 1));
                if (target == null || target.equals(id)) continue;
                final Block replacement = BuiltInRegistries.BLOCK.getOptional(target).orElse(null);
                if (replacement == null) continue;
                swaps.put(block, replacement);
                found++;
            }
            if (found == 0) throw new IllegalArgumentException("no block of " + sides[0] + " also exists in " + sides[1]);
        }
        return swap(m, f, swaps);
    }

    private static AreaModel swap(final AreaModel m, final PalettedContainerFactory f, final Map<Block, Block> swaps) {
        final AreaModel out = sized(m, m.sizeX, m.sizeY, m.sizeZ, true);
        out.biomes.putAll(m.biomes); // nothing moved
        out.data.addAll(m.data);
        blocks(m, (x, y, z, old) -> {
            final Block other = swaps.get(old.getBlock());
            out.set(f, x, y, z, other == null ? old : other.withPropertiesOf(old));
        });
        for (final CompoundTag tag : m.blockEntities) {
            final BlockPos pos = AreaModel.position(tag);
            if (out.get(pos.getX(), pos.getY(), pos.getZ()).hasBlockEntity()) out.blockEntities.add(tag);
        }
        if (m.entities != null) out.entities.addAll(m.entities);
        return out;
    }

    // ------------------------------------------------------------------ other sizes

    private static AreaModel repeat(final AreaModel m, final PalettedContainerFactory f, final String value) {
        final String[] times = value.split("x");
        final String wrong = "repeat is written as repeat:3x1x2 (along x, y and z, up to 32)";
        if (times.length != 3) throw new IllegalArgumentException(wrong);
        final int nx = number(times[0], 1, 32, wrong), ny = number(times[1], 1, 32, wrong), nz = number(times[2], 1, 32, wrong);
        final AreaModel out = sized(m, (long) m.sizeX * nx, (long) m.sizeY * ny, (long) m.sizeZ * nz, true);
        for (int iy = 0; iy < ny; iy++) {
            for (int iz = 0; iz < nz; iz++) {
                for (int ix = 0; ix < nx; ix++) {
                    final int dx = ix * m.sizeX, dy = iy * m.sizeY, dz = iz * m.sizeZ;
                    blocks(m, (x, y, z, state) -> out.set(f, x + dx, y + dy, z + dz, state));
                    for (final CompoundTag tag : m.blockEntities) out.blockEntities.add(AreaModel.movedBlockEntity(tag, dx, dy, dz));
                    for (final CompoundTag tag : m.data) out.data.add(AreaModel.movedBlockEntity(tag, dx, dy, dz));
                    if (m.entities != null) for (final CompoundTag tag : m.entities) out.entities.add(AreaModel.movedEntity(tag, dx, dy, dz));
                }
            }
        }
        return out;
    }

    /** Every block becomes a cube. Entities and the contents of blocks are left out. */
    private static AreaModel scale(final AreaModel m, final PalettedContainerFactory f, final int n) {
        final AreaModel out = sized(m, (long) m.sizeX * n, (long) m.sizeY * n, (long) m.sizeZ * n, false);
        blocks(m, (x, y, z, state) -> {
            for (int dy = 0; dy < n; dy++) for (int dz = 0; dz < n; dz++) for (int dx = 0; dx < n; dx++) out.set(f, x * n + dx, y * n + dy, z * n + dz, state);
        });
        return out;
    }

    /** Without the air around it. */
    private static AreaModel crop(final AreaModel m, final PalettedContainerFactory f) {
        final int[] b = {Integer.MAX_VALUE, Integer.MAX_VALUE, Integer.MAX_VALUE, -1, -1, -1};
        blocks(m, (x, y, z, state) -> {
            b[0] = Math.min(b[0], x);
            b[1] = Math.min(b[1], y);
            b[2] = Math.min(b[2], z);
            b[3] = Math.max(b[3], x);
            b[4] = Math.max(b[4], y);
            b[5] = Math.max(b[5], z);
        });
        if (b[3] < 0) throw new IllegalArgumentException("the model has nothing but air");
        final AreaModel out = sized(m, b[3] - b[0] + 1, b[4] - b[1] + 1, b[5] - b[2] + 1, true);
        blocks(m, (x, y, z, state) -> out.set(f, x - b[0], y - b[1], z - b[2], state));
        for (final CompoundTag tag : m.blockEntities) out.blockEntities.add(AreaModel.movedBlockEntity(tag, -b[0], -b[1], -b[2]));
        for (final CompoundTag tag : m.data) {
            final BlockPos pos = AreaModel.position(tag).offset(-b[0], -b[1], -b[2]);
            if (pos.getX() >= 0 && pos.getY() >= 0 && pos.getZ() >= 0 && pos.getX() < out.sizeX && pos.getY() < out.sizeY && pos.getZ() < out.sizeZ) out.data.add(AreaModel.movedBlockEntity(tag, -b[0], -b[1], -b[2]));
        }
        if (m.entities != null) {
            for (final CompoundTag tag : m.entities) {
                final CompoundTag moved = AreaModel.movedEntity(tag, -b[0], -b[1], -b[2]);
                final ListTag pos = moved.getListOrEmpty("Pos");
                final double x = pos.getDoubleOr(0, -1), y = pos.getDoubleOr(1, -1), z = pos.getDoubleOr(2, -1);
                if (x >= 0 && y >= 0 && z >= 0 && x < out.sizeX && y < out.sizeY && z < out.sizeZ) out.entities.add(moved);
            }
        }
        if (m.origin != null) {
            out.origin = new AreaModel.Origin(m.origin.x() + b[0], m.origin.y() + b[1], m.origin.z() + b[2], m.origin.environment(), m.origin.minY());
            out.biomes.putAll(m.biomes); // the rest stays where it was
        }
        return out;
    }

    /** "name changes" split in two. */
    static String[] split(final String spec) {
        final int space = spec.trim().indexOf(' ');
        return space < 0 ? new String[] {spec.trim(), ""} : new String[] {spec.trim().substring(0, space), spec.trim().substring(space + 1).trim()};
    }

    /** Null when they can be used, without looking at a model. */
    public static @Nullable String wrong(final String changes) {
        for (final String change : changes.trim().toLowerCase(Locale.ROOT).split("\\s+")) {
            if (change.isEmpty()) continue;
            final String name = change.contains(":") ? change.substring(0, change.indexOf(':')) : change;
            if (EXAMPLES.stream().noneMatch(example -> example.equals(name) || example.startsWith(name + ":"))) return "there is no change called " + name;
            if (name.equals("swap")) {
                try {
                    swaps(change.substring(change.indexOf(':') + 1));
                } catch (final IllegalArgumentException ex) {
                    return ex.getMessage();
                }
            }
        }
        return null;
    }
}
