package com.dreamserver.api.data;

import io.papermc.paper.persistence.PersistentDataKey;
import java.nio.ByteBuffer;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.function.Function;
import net.kyori.adventure.key.Key;
import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.serializer.gson.GsonComponentSerializer;
import org.bukkit.Bukkit;
import org.bukkit.Location;
import org.bukkit.NamespacedKey;
import org.bukkit.World;
import org.bukkit.inventory.ItemStack;
import org.bukkit.persistence.PersistentDataAdapterContext;
import org.bukkit.persistence.PersistentDataContainer;
import org.bukkit.persistence.PersistentDataType;
import org.jetbrains.annotations.ApiStatus;
import org.jspecify.annotations.NullMarked;
import org.jspecify.annotations.Nullable;

/**
 * Types of saved values, on top of those of {@link PersistentDataType}. They work everywhere Paper saves data: items, entities,
 * chunks, worlds, and any block with {@link DreamBlock}.
 */
@NullMarked
@ApiStatus.Experimental
public final class DataTypes {

    public static final PersistentDataType<String, String> STRING = PersistentDataType.STRING;
    public static final PersistentDataType<Integer, Integer> INTEGER = PersistentDataType.INTEGER;
    public static final PersistentDataType<Long, Long> LONG = PersistentDataType.LONG;
    public static final PersistentDataType<Double, Double> DOUBLE = PersistentDataType.DOUBLE;
    public static final PersistentDataType<Byte, Boolean> BOOLEAN = PersistentDataType.BOOLEAN;

    public static final PersistentDataType<byte[], java.util.UUID> UUID = simple(byte[].class, java.util.UUID.class,
        id -> ByteBuffer.allocate(16).putLong(id.getMostSignificantBits()).putLong(id.getLeastSignificantBits()).array(),
        bytes -> {
            final ByteBuffer buffer = ByteBuffer.wrap(bytes);
            return new java.util.UUID(buffer.getLong(), buffer.getLong());
        });

    /** With its amount and everything on it. */
    public static final PersistentDataType<byte[], ItemStack> ITEM = simple(byte[].class, ItemStack.class,
        item -> item.isEmpty() ? new byte[0] : item.serializeAsBytes(), bytes -> bytes.length == 0 ? ItemStack.empty() : ItemStack.deserializeBytes(bytes));

    public static final PersistentDataType<String, Component> TEXT = simple(String.class, Component.class, GsonComponentSerializer.gson()::serialize, GsonComponentSerializer.gson()::deserialize);

    /** The world of the location is null when it is not loaded at the time of reading. */
    public static final PersistentDataType<String, Location> LOCATION = simple(String.class, Location.class,
        l -> (l.isWorldLoaded() ? l.getWorld().getKey().toString() : "") + " " + l.getX() + " " + l.getY() + " " + l.getZ() + " " + l.getYaw() + " " + l.getPitch(),
        text -> {
            final String[] p = text.split(" ", -1);
            final NamespacedKey key = p[0].isEmpty() ? null : NamespacedKey.fromString(p[0]);
            final World world = key == null ? null : Bukkit.getWorld(key);
            return new Location(world, Double.parseDouble(p[1]), Double.parseDouble(p[2]), Double.parseDouble(p[3]), Float.parseFloat(p[4]), Float.parseFloat(p[5]));
        });

    private DataTypes() {
    }

    /** A key with a type: {@code DataTypes.key("myplugin:owner", DataTypes.UUID)}. Make it once and keep it in a constant. */
    public static <T> PersistentDataKey<T> key(final String key, final PersistentDataType<?, T> type) {
        return PersistentDataKey.of(Key.key(key), type);
    }

    /** A type of your own, saved as one that already exists: {@code DataTypes.of(DataTypes.STRING, Color.class, Color::toHex, Color::fromHex)}. */
    public static <P, B, T> PersistentDataType<P, T> of(final PersistentDataType<P, B> base, final Class<T> type, final Function<T, B> save, final Function<B, T> load) {
        return new PersistentDataType<>() {
            @Override
            public Class<P> getPrimitiveType() {
                return base.getPrimitiveType();
            }

            @Override
            public Class<T> getComplexType() {
                return type;
            }

            @Override
            public P toPrimitive(final T value, final PersistentDataAdapterContext context) {
                return base.toPrimitive(save.apply(value), context);
            }

            @Override
            public T fromPrimitive(final P saved, final PersistentDataAdapterContext context) {
                return load.apply(base.fromPrimitive(saved, context));
            }
        };
    }

    private static <P, T> PersistentDataType<P, T> simple(final Class<P> primitive, final Class<T> type, final Function<T, P> save, final Function<P, T> load) {
        return new PersistentDataType<>() {
            @Override
            public Class<P> getPrimitiveType() {
                return primitive;
            }

            @Override
            public Class<T> getComplexType() {
                return type;
            }

            @Override
            public P toPrimitive(final T value, final PersistentDataAdapterContext context) {
                return save.apply(value);
            }

            @Override
            public T fromPrimitive(final P saved, final PersistentDataAdapterContext context) {
                return load.apply(saved);
            }
        };
    }

    /** One of an enum, saved by name. {@code unknown} is given when the saved name no longer exists. */
    public static <E extends Enum<E>> PersistentDataType<String, E> enumOf(final Class<E> type, final E unknown) {
        return simple(String.class, type, Enum::name, name -> {
            for (final E value : type.getEnumConstants()) if (value.name().equalsIgnoreCase(name)) return value;
            return unknown;
        });
    }

    /** {@code DataTypes.listOf(DataTypes.UUID)}. The list that is read is a copy: save it again after changing it. */
    public static <P, T> PersistentDataType<List<P>, List<T>> listOf(final PersistentDataType<P, T> type) {
        return PersistentDataType.LIST.listTypeFrom(type);
    }

    private static final NamespacedKey ENTRIES = new NamespacedKey("dream", "entries"), KEY = new NamespacedKey("dream", "k"), VALUE = new NamespacedKey("dream", "v");

    /** {@code DataTypes.mapOf(DataTypes.INTEGER)} for a {@code Map<String, Integer>}; any text can be a key. The map that is read is a copy. */
    @SuppressWarnings({"unchecked", "rawtypes"})
    public static <T> PersistentDataType<PersistentDataContainer, Map<String, T>> mapOf(final PersistentDataType<?, T> type) {
        return new PersistentDataType<>() {
            @Override
            public Class<PersistentDataContainer> getPrimitiveType() {
                return PersistentDataContainer.class;
            }

            @Override
            public Class<Map<String, T>> getComplexType() {
                return (Class) Map.class;
            }

            @Override
            public PersistentDataContainer toPrimitive(final Map<String, T> value, final PersistentDataAdapterContext context) {
                final List<PersistentDataContainer> entries = new ArrayList<>();
                value.forEach((k, v) -> {
                    final PersistentDataContainer entry = context.newPersistentDataContainer();
                    entry.set(KEY, STRING, k);
                    entry.set(VALUE, type, v);
                    entries.add(entry);
                });
                final PersistentDataContainer out = context.newPersistentDataContainer();
                out.set(ENTRIES, PersistentDataType.LIST.dataContainers(), entries);
                return out;
            }

            @Override
            public Map<String, T> fromPrimitive(final PersistentDataContainer saved, final PersistentDataAdapterContext context) {
                final Map<String, T> out = new LinkedHashMap<>();
                for (final PersistentDataContainer entry : saved.getOrDefault(ENTRIES, PersistentDataType.LIST.dataContainers(), List.of())) {
                    final T value = entry.get(VALUE, type);
                    if (value != null) out.put(entry.getOrDefault(KEY, STRING, ""), value);
                }
                return out;
            }
        };
    }

    /**
     * A whole object: a Java record or a Kotlin data class, field by field.
     *
     * <p>Fields can be numbers, booleans, {@code String}, {@code UUID}, {@code ItemStack}, {@code Component}, {@code Location}, enums,
     * lists and maps (with text as key) of these, and other objects of this kind. The class can change later: a new field gets its
     * Kotlin default, or else 0, false, null, or an empty list or map; a field that is gone is ignored; a renamed one is found with
     * {@link Formerly}; a number can become another kind of number.</p>
     *
     * @throws IllegalArgumentException when the class has something that cannot be saved, right away and not when saving
     */
    public static <T> PersistentDataType<PersistentDataContainer, T> object(final Class<T> type) {
        return new ObjectType<>(type);
    }

    static @Nullable PersistentDataType<?, ?> known(final Class<?> type) {
        if (type == String.class) return STRING;
        if (type == boolean.class || type == Boolean.class) return BOOLEAN;
        if (type == int.class || type == Integer.class) return INTEGER;
        if (type == long.class || type == Long.class) return LONG;
        if (type == double.class || type == Double.class) return DOUBLE;
        if (type == float.class || type == Float.class) return PersistentDataType.FLOAT;
        if (type == short.class || type == Short.class) return PersistentDataType.SHORT;
        if (type == byte.class || type == Byte.class) return PersistentDataType.BYTE;
        if (type == java.util.UUID.class) return UUID;
        if (type == ItemStack.class) return ITEM;
        if (type == Component.class) return TEXT;
        if (type == Location.class) return LOCATION;
        return null;
    }

    static String name(final String field) { // ownerName -> owner_name
        return field.replaceAll("([a-z0-9])([A-Z])", "$1_$2").toLowerCase(Locale.ROOT).replaceAll("[^a-z0-9_]", "_");
    }
}
