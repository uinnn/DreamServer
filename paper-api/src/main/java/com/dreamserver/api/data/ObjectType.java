package com.dreamserver.api.data;

import java.lang.reflect.AnnotatedElement;
import java.lang.reflect.Constructor;
import java.lang.reflect.Field;
import java.lang.reflect.InvocationTargetException;
import java.lang.reflect.Modifier;
import java.lang.reflect.ParameterizedType;
import java.lang.reflect.Type;
import java.lang.reflect.WildcardType;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collection;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.bukkit.NamespacedKey;
import org.bukkit.persistence.PersistentDataAdapterContext;
import org.bukkit.persistence.PersistentDataContainer;
import org.bukkit.persistence.PersistentDataType;
import org.jspecify.annotations.NullMarked;
import org.jspecify.annotations.Nullable;

/** {@link DataTypes#object}: the fields of a class and the constructor that takes all of them in the same order. */
@NullMarked
final class ObjectType<T> implements PersistentDataType<PersistentDataContainer, T> {

    private static final ThreadLocal<Set<Class<?>>> OPEN = ThreadLocal.withInitial(HashSet::new);
    private static final List<PersistentDataType<?, ? extends Number>> NUMBERS = List.of(INTEGER, LONG, DOUBLE, FLOAT, SHORT, BYTE);

    private record Part(Field field, List<NamespacedKey> keys, PersistentDataType<?, ?> type) {
    }

    private final Class<T> type;
    private final List<Part> parts = new ArrayList<>();
    private final Constructor<T> constructor;
    /** The one Kotlin makes for default values: the same parameters, a bit for each missing one, and a marker. */
    private final @Nullable Constructor<T> withDefaults;

    @SuppressWarnings("unchecked")
    ObjectType(final Class<T> type) {
        if (type.isInterface() || type.isEnum() || type.isPrimitive() || type.isArray() || Modifier.isAbstract(type.getModifiers()) || type.getName().startsWith("java.")) throw new IllegalArgumentException(type.getName() + " cannot be saved; use a record, a data class or DataTypes.of");
        if (!OPEN.get().add(type)) throw new IllegalArgumentException(type.getName() + " contains itself");
        try {
            this.type = type;
            final List<Field> fields = Arrays.stream(type.getDeclaredFields()).filter(f -> !Modifier.isStatic(f.getModifiers()) && !f.isSynthetic()).toList();
            final Class<?>[] parameters = fields.stream().map(Field::getType).toArray(Class[]::new);
            try {
                this.constructor = type.getDeclaredConstructor(parameters);
            } catch (final NoSuchMethodException ex) {
                throw new IllegalArgumentException(type.getName() + " needs a constructor with all its fields in the same order: " + Arrays.toString(parameters));
            }
            this.constructor.setAccessible(true);
            Constructor<T> defaults = null;
            final int masks = (parameters.length + 31) / 32;
            for (final Constructor<?> candidate : type.getDeclaredConstructors()) {
                final Class<?>[] own = candidate.getParameterTypes();
                if (own.length == parameters.length + masks + 1 && own[own.length - 1].getName().equals("kotlin.jvm.internal.DefaultConstructorMarker") && Arrays.equals(Arrays.copyOf(own, parameters.length), parameters)) defaults = (Constructor<T>) candidate;
            }
            if (defaults != null) defaults.setAccessible(true);
            this.withDefaults = defaults;
            final Set<String> names = new HashSet<>();
            for (int i = 0; i < fields.size(); i++) {
                final Field field = fields.get(i);
                field.setAccessible(true);
                final List<NamespacedKey> keys = new ArrayList<>();
                keys.add(new NamespacedKey("dream", DataTypes.name(field.getName())));
                if (!names.add(keys.getFirst().getKey())) throw new IllegalArgumentException(type.getName() + " has two fields that are saved as " + keys.getFirst().getKey());
                for (final AnnotatedElement element : new AnnotatedElement[] {field, this.constructor.getParameters()[i]}) {
                    final Formerly formerly = element.getAnnotation(Formerly.class);
                    if (formerly != null) for (final String old : formerly.value()) keys.add(new NamespacedKey("dream", DataTypes.name(old)));
                }
                this.parts.add(new Part(field, keys, typeOf(field.getGenericType(), type.getName() + "." + field.getName())));
            }
        } finally {
            OPEN.get().remove(type);
        }
    }

    @SuppressWarnings({"unchecked", "rawtypes"})
    private static PersistentDataType<?, ?> typeOf(final Type type, final String where) {
        if (type instanceof final WildcardType wildcard) return typeOf(wildcard.getUpperBounds()[0], where); // List<? extends X> from Kotlin
        if (type instanceof final ParameterizedType generic && generic.getRawType() instanceof final Class<?> raw) {
            final Type[] of = generic.getActualTypeArguments();
            if (raw == List.class || raw == Collection.class) return DataTypes.listOf((PersistentDataType) typeOf(of[0], where));
            if (raw == Map.class && of[0] == String.class) return DataTypes.mapOf(typeOf(of[1], where));
            throw new IllegalArgumentException(where + " has the type " + type + ", which cannot be saved; lists and maps with text as key can");
        }
        if (!(type instanceof final Class<?> plain)) throw new IllegalArgumentException(where + " has the type " + type + ", which cannot be saved");
        final PersistentDataType<?, ?> known = DataTypes.known(plain);
        if (known != null) return known;
        if (plain.isEnum()) return DataTypes.enumOf((Class) plain, (Enum) plain.getEnumConstants()[0]);
        try {
            return new ObjectType<>(plain);
        } catch (final IllegalArgumentException ex) {
            throw new IllegalArgumentException(where + ": " + ex.getMessage());
        }
    }

    @Override
    public Class<PersistentDataContainer> getPrimitiveType() {
        return PersistentDataContainer.class;
    }

    @Override
    public Class<T> getComplexType() {
        return this.type;
    }

    @Override
    @SuppressWarnings("unchecked")
    public PersistentDataContainer toPrimitive(final T value, final PersistentDataAdapterContext context) {
        final PersistentDataContainer out = context.newPersistentDataContainer();
        for (final Part part : this.parts) {
            try {
                final Object field = part.field.get(value);
                if (field != null) out.set(part.keys.getFirst(), (PersistentDataType<Object, Object>) part.type, field);
            } catch (final IllegalAccessException ex) {
                throw new IllegalStateException(ex);
            }
        }
        return out;
    }

    private static @Nullable Object read(final PersistentDataContainer saved, final Part part) {
        for (final NamespacedKey key : part.keys) {
            if (!saved.has(key)) continue;
            if (saved.has(key, part.type)) return saved.get(key, part.type);
            for (final PersistentDataType<?, ? extends Number> other : NUMBERS) { // int before, double now
                if (NUMBERS.contains(part.type) && saved.has(key, other)) return convert(saved.get(key, other), part.type);
            }
        }
        return null;
    }

    private static Object convert(final Number number, final PersistentDataType<?, ?> to) {
        if (to == INTEGER) return number.intValue();
        if (to == LONG) return number.longValue();
        if (to == DOUBLE) return number.doubleValue();
        if (to == FLOAT) return number.floatValue();
        if (to == SHORT) return number.shortValue();
        return number.byteValue();
    }

    private static @Nullable Object empty(final Class<?> type) {
        if (type == boolean.class) return false;
        if (type == int.class) return 0;
        if (type == long.class) return 0L;
        if (type == double.class) return 0.0;
        if (type == float.class) return 0F;
        if (type == short.class) return (short) 0;
        if (type == byte.class) return (byte) 0;
        return null;
    }

    @Override
    public T fromPrimitive(final PersistentDataContainer saved, final PersistentDataAdapterContext context) {
        final int count = this.parts.size(), masks = (count + 31) / 32;
        final Object[] arguments = new Object[this.withDefaults == null ? count : count + masks + 1];
        final int[] missing = new int[masks];
        boolean any = false;
        for (int i = 0; i < count; i++) {
            final Part part = this.parts.get(i);
            final Class<?> field = part.field.getType();
            arguments[i] = read(saved, part);
            if (arguments[i] != null) continue;
            arguments[i] = empty(field);
            missing[i / 32] |= 1 << i % 32;
            any = true;
            if (this.withDefaults == null && (field == List.class || field == Collection.class)) arguments[i] = List.of();
            if (this.withDefaults == null && field == Map.class) arguments[i] = Map.of();
        }
        try {
            if (!any || this.withDefaults == null) return this.constructor.newInstance(Arrays.copyOf(arguments, count));
            for (int i = 0; i < masks; i++) arguments[count + i] = missing[i];
            return this.withDefaults.newInstance(arguments);
        } catch (final InvocationTargetException ex) {
            throw new IllegalArgumentException("could not make a " + this.type.getSimpleName() + " from what was saved", ex.getCause());
        } catch (final ReflectiveOperationException ex) {
            throw new IllegalStateException(ex);
        }
    }
}
