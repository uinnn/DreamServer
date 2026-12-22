package com.dreamserver.api.profiler;

import java.util.Map;
import java.util.function.DoubleSupplier;
import java.util.function.Supplier;
import org.bukkit.plugin.Plugin;
import org.jetbrains.annotations.ApiStatus;
import org.jspecify.annotations.NullMarked;
import org.jspecify.annotations.Nullable;

/**
 * What a plugin adds to the reports of the Dream Profiler: its own measurements and what they mean. It gets a page in the
 * report and a section in the text for an AI.
 *
 * <pre>{@code
 * ProfilerModule module = ProfilerModule.register(plugin, "shop", "Shop")
 *     .about("Player shops with a database behind them.")
 *     .explain("search", "Looks for offers in memory.", "under 1 ms", "Lower search.max-results.")
 *     .warnAbove("search", 5, "Lower search.max-results.")
 *     .context(() -> Map.of("offers", offers.size()));
 *
 * module.push("search");
 * try { ... } finally { module.pop("search"); }
 * }</pre>
 *
 * <p>On Paper this class does not exist: look for it with {@code Class.forName} and keep the code that uses it in a class
 * of its own. The marks ({@link #push}, {@link #pop}, {@link #count}, {@link #group}) can be called from any thread and cost
 * one field read while nothing is recorded. They are kept only in recordings with exact timings; context, gauges and CPU
 * parts are in every recording. Do not put names of players, coordinates or secrets in any text: reports get shared.
 */
@NullMarked
@ApiStatus.Experimental
@ApiStatus.NonExtendable
public interface ProfilerModule {

    /** {@return whether modules can be registered} */
    static boolean available() {
        return Holder.factory != null;
    }

    /**
     * Adds a module, or replaces the one with the same id.
     *
     * @param id a-z, 0-9, _ and -
     * @param title the name shown in the report
     */
    static ProfilerModule register(final Plugin plugin, final String id, final String title) {
        final Factory factory = Holder.factory;
        if (factory == null) throw new IllegalStateException("the server has not started yet");
        return factory.create(plugin, id, title);
    }

    /** Takes the module out of the next reports. */
    void unregister();

    // ------------------------------------------------------------------ what it means

    /** One or two sentences about what the plugin does here. */
    ProfilerModule about(String text);

    /** The counter that totals are divided by: {@code per("chunks", "chunk")} shows times per chunk. */
    ProfilerModule per(String counter, String label);

    /**
     * Explains a stage, counter, gauge or kind of group.
     *
     * @param name its name; a {@code *} at the end stands for any ending
     * @param normal what is a normal value, or null
     * @param reduce how to make it cheaper, or null
     */
    ProfilerModule explain(String name, String meaning, @Nullable String normal, @Nullable String reduce);

    /**
     * Puts a warning in the diagnosis when the average is above a limit.
     *
     * @param name a stage (milliseconds each time) or a gauge (its own unit); a {@code *} at the end stands for any ending
     */
    ProfilerModule warnAbove(String name, double limit, String fix);

    /** Facts such as versions and settings. Read when a report is written, on any thread. */
    ProfilerModule context(Supplier<? extends Map<String, ?>> facts);

    /** A value read once per second on the main thread, so it has to be cheap. */
    ProfilerModule gauge(String name, String unit, DoubleSupplier value);

    /** Groups the CPU samples that pass through this code: for work that runs too often to be timed. */
    ProfilerModule cpu(String label, String... packagesOrClasses);

    // ------------------------------------------------------------------ measuring

    /** {@return whether marks are being kept now} Skip expensive preparations when they are not. */
    boolean recording();

    /** A stage begins on this thread, inside the one that is open. Use few different names, never one per player or place. */
    void push(String stage);

    /** The stage ends; the ones left open inside it are dropped. */
    void pop(String stage);

    void count(String counter, long amount);

    /** Time by something other than the stage: {@code group("biome", "forest", nanos)}. */
    void group(String kind, String name, long nanos);

    @ApiStatus.Internal
    interface Factory {
        ProfilerModule create(Plugin plugin, String id, String title);
    }

    /** Not for plugins. */
    @ApiStatus.Internal
    final class Holder {
        private static volatile @Nullable Factory factory;

        private Holder() {
        }

        public static void set(final Factory implementation) {
            if (factory != null) throw new UnsupportedOperationException("already set");
            factory = implementation;
        }
    }
}
