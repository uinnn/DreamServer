package com.dreamserver.world;

import it.unimi.dsi.fastutil.HashCommon;
import java.util.LinkedHashMap;
import java.util.Locale;
import java.util.Map;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.state.BlockState;
import org.jspecify.annotations.Nullable;

/** What a mine is made of: blocks and how common they are, the same for one seed every time it is asked. */
final class AreaFill {

    private final BlockState[] states;
    private final double[] until; // ends at 1
    private final @Nullable Block only;
    private final long seed;
    final double solid; // share that is not air

    private AreaFill(final BlockState[] states, final double[] until, final @Nullable Block only, final long seed, final double solid) {
        this.states = states;
        this.until = until;
        this.only = only;
        this.seed = seed;
        this.solid = solid;
    }

    static @Nullable AreaFill of(final Map<String, Double> parts, final String only, final long seed) {
        if (parts.isEmpty()) return null;
        final BlockState[] states = new BlockState[parts.size()];
        final double[] until = new double[states.length];
        final double total = parts.values().stream().mapToDouble(Double::doubleValue).sum();
        double sum = 0, solid = 0;
        int i = 0;
        for (final Map.Entry<String, Double> part : parts.entrySet()) {
            states[i] = ModelChange.block(part.getKey()).defaultBlockState();
            sum += part.getValue() / total;
            if (!states[i].isAir()) solid += part.getValue() / total;
            until[i++] = sum;
        }
        until[i - 1] = 1;
        return new AreaFill(states, until, only.isEmpty() ? null : ModelChange.block(only), seed, solid);
    }

    /** {@code stone=60 coal_ore=30 diamond_ore=10}, also with commas. The numbers are shares, they need not add up to 100. */
    static Map<String, Double> parse(final String text) {
        final Map<String, Double> out = new LinkedHashMap<>();
        for (final String part : text.trim().toLowerCase(Locale.ROOT).split("[,\\s]+")) {
            final String[] sides = part.split("=");
            double share = 0;
            try {
                if (sides.length == 2) share = Double.parseDouble(sides[1].replace("%", ""));
            } catch (final NumberFormatException ignored) {
            }
            if (!(share > 0) || share > 1e6) throw new IllegalArgumentException("a fill is written as stone=60 coal_ore=30 diamond_ore=10");
            out.put(BuiltInRegistries.BLOCK.getKey(ModelChange.block(sides[0])).toString(), share);
        }
        return out;
    }

    boolean replaces(final BlockState model) {
        return this.only == null || model.is(this.only);
    }

    @Nullable Block only() {
        return this.only;
    }

    BlockState at(final int x, final int y, final int z) {
        final double u = (HashCommon.mix(this.seed ^ (x * 3129871L ^ z * 116129781L ^ (long) y * 42317861L) * 0x9E3779B97F4A7C15L) >>> 11) * 0x1.0p-53;
        int i = 0;
        while (u >= this.until[i]) i++;
        return this.states[i];
    }
}
