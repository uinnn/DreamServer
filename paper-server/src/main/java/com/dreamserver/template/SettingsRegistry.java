package com.dreamserver.template;

import java.lang.reflect.Field;
import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/** Discovers {@link Setting} fields and applies resolved template values to them. */
public final class SettingsRegistry {

    public record Entry(String key, Field field, Setting meta, boolean global) {
        public Object defaultValue() {
            try {
                return this.field.get(this.global ? new GlobalSettings() : new WorldSettings());
            } catch (final ReflectiveOperationException ex) {
                throw new IllegalStateException(ex);
            }
        }
    }

    private static final Map<String, Entry> ENTRIES = new LinkedHashMap<>();

    static {
        scan(GlobalSettings.class, true);
        scan(WorldSettings.class, false);
    }

    private SettingsRegistry() {
    }

    private static void scan(final Class<?> type, final boolean global) {
        for (final Field field : type.getDeclaredFields()) {
            final Setting setting = field.getAnnotation(Setting.class);
            if (setting != null) {
                field.setAccessible(true);
                ENTRIES.put(setting.value(), new Entry(setting.value(), field, setting, global));
            }
        }
    }

    public static Map<String, Entry> entries() {
        return Collections.unmodifiableMap(ENTRIES);
    }

    public static boolean isKnown(final String key) {
        return ENTRIES.containsKey(key) || key.startsWith("gamerules.") || key.startsWith(ConfigBridge.WORLD_PREFIX) || key.startsWith(ConfigBridge.GLOBAL_PREFIX);
    }

    /** Applies the values whose keys belong to the target (global or world) and returns the problems found. */
    static void apply(final Object target, final boolean global, final Map<String, Object> values, final List<String> warnings) {
        for (final Map.Entry<String, Object> value : values.entrySet()) {
            final Entry entry = ENTRIES.get(value.getKey());
            if (entry == null || entry.global() != global) {
                continue;
            }
            try {
                entry.field().set(target, coerce(entry.field().getType(), value.getValue()));
            } catch (final IllegalArgumentException | ReflectiveOperationException ex) {
                warnings.add(value.getKey() + ": cannot use value '" + value.getValue() + "' (" + entry.field().getType().getSimpleName() + " expected)");
            }
        }
    }

    static Object coerce(final Class<?> type, final Object value) {
        if (type == boolean.class) {
            if (value instanceof Boolean b) return b;
            if (value instanceof String s && (s.equalsIgnoreCase("true") || s.equalsIgnoreCase("false"))) return Boolean.parseBoolean(s);
            throw new IllegalArgumentException();
        }
        if (type == int.class) {
            if (value instanceof Number n) return n.intValue();
            return Integer.parseInt(String.valueOf(value).trim());
        }
        if (type == long.class) {
            if (value instanceof Number n) return n.longValue();
            return Long.parseLong(String.valueOf(value).trim());
        }
        if (type == double.class) {
            if (value instanceof Number n) return n.doubleValue();
            return Double.parseDouble(String.valueOf(value).trim());
        }
        if (type == List.class) {
            final List<String> list = new ArrayList<>();
            if (value instanceof List<?> l) {
                for (final Object o : l) list.add(String.valueOf(o));
            } else if (value != null && !String.valueOf(value).isBlank()) {
                list.add(String.valueOf(value));
            }
            return list;
        }
        if (type == String.class) {
            return String.valueOf(value);
        }
        throw new IllegalArgumentException();
    }
}
