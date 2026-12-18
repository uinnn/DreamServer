package com.dreamserver.api.data;

import io.papermc.paper.persistence.PersistentDataContainerView;
import io.papermc.paper.persistence.PersistentDataKey;
import java.util.Set;
import java.util.function.UnaryOperator;
import org.bukkit.NamespacedKey;
import org.jetbrains.annotations.ApiStatus;
import org.jspecify.annotations.NullMarked;
import org.jspecify.annotations.Nullable;

/**
 * Values that are saved with the world. The keys are the same {@link PersistentDataKey} that Paper uses for items and
 * entities, see {@link DataTypes#key}. In Kotlin, {@code data[OWNER] = id} and {@code data[OWNER]} work too.
 */
@NullMarked
@ApiStatus.Experimental
@ApiStatus.NonExtendable
public interface DreamData {

    /**
     * {@return the value, or null when there is none}
     *
     * @throws IllegalArgumentException when something of another type is saved with this key
     */
    <T> @Nullable T get(PersistentDataKey<T> key);

    default <T> T get(final PersistentDataKey<T> key, final T otherwise) {
        final T value = this.get(key);
        return value == null ? otherwise : value;
    }

    /** Saves a value; null removes it. */
    <T> void set(PersistentDataKey<T> key, @Nullable T value);

    /**
     * Changes a value in one go: {@code data.update(LEVEL, 0, level -> level + 1)}.
     *
     * @param start what the change starts from when there is no value yet
     * @return the new value
     */
    default <T> T update(final PersistentDataKey<T> key, final T start, final UnaryOperator<T> change) {
        final T value = change.apply(this.get(key, start));
        this.set(key, value);
        return value;
    }

    /** Takes a value out and gives it, or null when there was none. */
    default <T> @Nullable T remove(final PersistentDataKey<T> key) {
        final T value = this.get(key);
        if (value != null || this.has(key)) this.set(key, null);
        return value;
    }

    boolean has(PersistentDataKey<?> key);

    /** {@return the keys of all plugins} */
    Set<NamespacedKey> keys();

    boolean isEmpty();

    /** Removes the values of all plugins. */
    void clear();

    /** {@return what is saved now, to read in the ways of Paper} */
    PersistentDataContainerView view();
}
