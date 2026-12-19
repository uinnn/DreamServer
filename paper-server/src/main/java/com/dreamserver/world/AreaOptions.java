package com.dreamserver.world;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.Comparator;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.stream.Collectors;
import net.kyori.adventure.text.minimessage.MiniMessage;
import org.bukkit.Location;
import org.jspecify.annotations.Nullable;

/** The options of an area as text, for commands and plugins. A wrong value gives an {@link IllegalArgumentException} to show. */
public final class AreaOptions {

    public static final List<String> NAMES = List.of("every", "percent", "empty", "warn", "message", "players", "fill", "only", "models", "order", "style", "air");
    private static final List<String> STYLES = List.of("up", "down", "north", "south", "east", "west");

    private AreaOptions() {
    }

    /** {@code here} is where the one who asks stands, when it is a player. */
    public static void set(final Areas.Area area, final String option, final String text, final @Nullable Location here) {
        final String value = text.trim(), low = value.toLowerCase(Locale.ROOT);
        final boolean off = low.equals("off") || low.isEmpty();
        switch (option.toLowerCase(Locale.ROOT)) {
            case "every" -> area.every = off ? 0 : Math.max(5, seconds(low));
            case "empty" -> area.empty = off ? 0 : Math.max(1, seconds(low));
            case "percent" -> {
                final double percent = off ? 0 : decimal(low.replace("%", ""), "percent is a number from 1 to 100");
                if (percent != 0 && (percent < 1 || percent > 100)) throw new IllegalArgumentException("percent is a number from 1 to 100");
                area.percent = (int) percent;
            }
            case "warn" -> {
                final List<Integer> warn = new ArrayList<>();
                if (!off) for (final String part : low.split("[,\\s]+")) warn.add(seconds(part));
                warn.sort(Comparator.reverseOrder());
                area.warn = warn;
            }
            case "message" -> {
                if (!off) MiniMessage.miniMessage().deserialize(value); // written wrong: tells where
                area.message = off ? "" : value;
            }
            case "players" -> area.players = players(low, here);
            case "fill" -> area.fill = off ? new java.util.LinkedHashMap<>() : AreaFill.parse(low);
            case "only" -> area.only = off ? "" : net.minecraft.core.registries.BuiltInRegistries.BLOCK.getKey(ModelChange.block(low)).toString();
            case "models" -> {
                final List<String> models = new ArrayList<>();
                if (!off) {
                    for (final String part : low.split(",(?![^\\s,]*=)")) { // not the commas inside swap:a=b,c=d
                        final String[] spec = ModelChange.split(part);
                        if (!Areas.modelExists(spec[0])) throw new IllegalArgumentException("there is no model called " + spec[0]);
                        final String wrong = ModelChange.wrong(spec[1]);
                        if (wrong != null) throw new IllegalArgumentException(wrong);
                        models.add((spec[0] + " " + spec[1]).trim());
                    }
                }
                area.models = models;
                area.turn = 0;
            }
            case "order" -> {
                if (!low.equals("random") && !low.equals("sequence")) throw new IllegalArgumentException("order is sequence or random");
                area.random = low.equals("random");
            }
            case "style" -> {
                final String[] parts = low.split("\\s+");
                if (!off && !STYLES.contains(parts[0])) throw new IllegalArgumentException("style is off or one of " + String.join(", ", STYLES) + ", with the seconds it takes: up 3s");
                area.style = off ? "" : parts[0];
                area.styleSeconds = off ? 0 : parts.length > 1 ? Math.clamp(decimal(parts[1].replace("s", ""), "the time of a style is in seconds: up 3s"), 0.05, 600) : 3;
            }
            case "air" -> {
                if (!low.equals("keep") && !low.equals("replace")) throw new IllegalArgumentException("air is replace (the area becomes exactly the model) or keep (what stands where the model has air stays)");
                area.keepAir = low.equals("keep");
            }
            default -> throw new IllegalArgumentException("there is no option called " + option + "; use " + String.join(", ", NAMES));
        }
        area.changed();
    }

    private static String players(final String value, final @Nullable Location here) {
        if (value.equals("stay") || value.equals("up")) return value;
        if (value.equals("here")) {
            if (here == null) throw new IllegalArgumentException("only a player can use here; write x y z");
            return String.format(Locale.ROOT, "%.2f %.2f %.2f", here.getX(), here.getY(), here.getZ());
        }
        final String[] parts = value.split("\\s+");
        final String wrong = "players is stay, up, here or x y z in the same world";
        if (parts.length != 3) throw new IllegalArgumentException(wrong);
        for (final String part : parts) decimal(part, wrong);
        return String.join(" ", parts);
    }

    private static double decimal(final String text, final String wrong) {
        try {
            final double value = Double.parseDouble(text);
            if (Double.isFinite(value)) return value;
        } catch (final NumberFormatException ignored) {
        }
        throw new IllegalArgumentException(wrong);
    }

    /** 90, 90s, 10m, 1h or 1h30m. */
    public static int seconds(final String text) {
        final var matcher = java.util.regex.Pattern.compile("(?:(\\d{1,4})h)?(?:(\\d{1,5})m)?(?:(\\d{1,6})s?)?").matcher(text.trim().toLowerCase(Locale.ROOT));
        if (text.isBlank() || !matcher.matches()) throw new IllegalArgumentException("a time is written as 30s, 10m or 1h30m");
        return part(matcher.group(1)) * 3600 + part(matcher.group(2)) * 60 + part(matcher.group(3));
    }

    private static int part(final @Nullable String number) {
        return number == null ? 0 : Integer.parseInt(number);
    }

    public static String time(final int seconds) {
        return seconds <= 0 ? "off" : ((seconds >= 3600 ? seconds / 3600 + "h" : "") + (seconds % 3600 >= 60 ? seconds % 3600 / 60 + "m" : "") + (seconds % 60 > 0 ? seconds % 60 + "s" : ""));
    }

    /** What is set now. */
    public static Map<String, String> read(final Areas.Area area) {
        final Map<String, String> out = new java.util.LinkedHashMap<>();
        out.put("every", time(area.every));
        out.put("percent", area.percent <= 0 ? "off" : area.percent + "%");
        out.put("empty", time(area.empty));
        out.put("warn", area.warn.isEmpty() ? "off" : area.warn.stream().map(s -> s + "s").collect(Collectors.joining(" ")));
        out.put("players", area.players);
        final double total = area.fill.values().stream().mapToDouble(Double::doubleValue).sum();
        out.put("fill", area.fill.isEmpty() ? "off" : area.fill.entrySet().stream().map(e -> e.getKey().replace("minecraft:", "") + " " + Math.round(1000 * e.getValue() / total) / 10.0 + "%").collect(Collectors.joining(", ")));
        if (!area.only.isEmpty()) out.put("only", area.only.replace("minecraft:", ""));
        out.put("models", area.models.isEmpty() ? "off" : String.join(", ", area.models));
        if (area.models.size() > 1) out.put("order", area.random ? "random" : "sequence");
        out.put("style", area.style.isEmpty() ? "off" : area.style + " " + area.styleSeconds + "s");
        out.put("air", area.keepAir ? "keep" : "replace");
        return out;
    }

    /** Examples for tab completion. */
    public static List<String> examples(final String option) {
        return switch (option) {
            case "every" -> List.of("5m", "10m", "30m", "1h", "off");
            case "empty" -> List.of("10s", "30s", "2m", "off");
            case "percent" -> List.of("30", "50", "70", "90", "off");
            case "warn" -> List.of("30", "10", "5", "3", "2", "1", "off");
            case "players" -> List.of("stay", "up", "here");
            case "order" -> List.of("sequence", "random");
            case "style" -> new ArrayList<>(Arrays.asList("up", "down", "north", "south", "east", "west", "off"));
            case "air" -> List.of("replace", "keep");
            case "fill" -> List.of("stone=60", "coal_ore=25", "iron_ore=10", "diamond_ore=5", "off");
            case "only" -> List.of("sponge", "bedrock", "off");
            case "models" -> Areas.models();
            default -> List.of("off");
        };
    }
}
