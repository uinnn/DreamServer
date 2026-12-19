package com.dreamserver.ui;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.minimessage.MiniMessage;
import org.bukkit.command.CommandSender;

/**
 * Chat cards in the house style (see the menu-lore skill): accent-colored title, small-caps subtitle,
 * '|' sections with "key: value" lines, one accent color per card plus neutrals, semantic colors for values,
 * empty line between sections and a leading space on body lines. Lines can be clickable with a hover hint.
 *
 * <pre>
 * Card.of(Card.STORAGE, "item/emerald", "Region compression", "server storage")
 *     .section("Format").stat("Codec", "zstd").stat("Level", "3")
 *     .action("Click to run the benchmark", "/dream region bench", "Measures every codec on real chunks")
 *     .send(sender);
 * </pre>
 */
public final class Card {

    // accents (one per domain)
    public static final String TEMPLATE = "#A8FF60";
    public static final String STORAGE = "#4FC3FF";
    public static final String DISK = "#FFD24A";
    public static final String BLOCKS = "#FF9F43";
    public static final String DREAM = "#C77DFF";
    public static final String ERROR = "#FF3B5C";
    // neutrals and semantic values
    public static final String WHITE = "#FFFFFF";
    public static final String VALUE = "#C8C8C8";
    public static final String DIM = "#6E6E6E";
    public static final String GOOD = "#7CFC8A";
    public static final String BAD = "#FF6B6B";
    public static final String WARN = "#FFD24A";

    private static final MiniMessage MM = MiniMessage.miniMessage();
    private final String accent;
    private final List<String> lines = new ArrayList<>();
    private boolean sectionOpen;

    private Card(final String accent) {
        this.accent = accent;
    }

    /** New card: optional item/block sprite (e.g. "item/emerald", "block/hopper"), title and small-caps subtitle. */
    public static Card of(final String accent, final String sprite, final String title, final String subtitle) {
        final Card card = new Card(accent);
        card.lines.add("");
        card.lines.add((sprite == null ? "" : sprite(sprite) + " ") + "<" + accent + "><bold>" + esc(title) + "</bold>");
        if (subtitle != null && !subtitle.isEmpty()) {
            card.lines.add("<" + DIM + ">" + smallCaps(subtitle));
        }
        return card;
    }

    /** One-line message in the card palette (for quick confirmations and errors). */
    public static void line(final CommandSender to, final String accent, final String sprite, final String text) {
        to.sendMessage(MM.deserialize((sprite == null ? "" : sprite(sprite) + " ") + "<" + accent + ">" + esc(text)));
    }

    public static void error(final CommandSender to, final String text) {
        line(to, ERROR, "item/barrier", text);
    }

    public static String sprite(final String path) {
        final boolean block = path.startsWith("block/");
        return block ? "<sprite:" + path + ">" : "<sprite:'minecraft:items':'" + path + "'>";
    }

    // ------------------------------------------------------------------ blocks

    /** Starts a section: empty line + header in the accent color. */
    public Card section(final String header) {
        this.lines.add("");
        this.lines.add(" <" + this.accent + ">" + esc(header));
        this.sectionOpen = true;
        return this;
    }

    /** "| key: value" with the value in light gray. */
    public Card stat(final String key, final Object value) {
        return this.stat(key, value, VALUE);
    }

    /** "| key: value" with a semantic color for the value. */
    public Card stat(final String key, final Object value, final String valueColor) {
        this.ensureSection();
        this.lines.add(" <" + this.accent + ">| <" + WHITE + ">" + smallCaps(key) + ": <" + valueColor + ">" + esc(String.valueOf(value)));
        return this;
    }

    /** "| key: value" where the value is raw MiniMessage (already built with colors/icons). */
    public Card statRaw(final String key, final String miniMessageValue) {
        this.ensureSection();
        this.lines.add(" <" + this.accent + ">| <" + WHITE + ">" + smallCaps(key) + ": " + miniMessageValue);
        return this;
    }

    /** "| text" in light gray. */
    public Card bullet(final String text) {
        this.ensureSection();
        this.lines.add(" <" + this.accent + ">| <" + VALUE + ">" + esc(text));
        return this;
    }

    /** "| text" that runs (or suggests) a command when clicked. */
    public Card clickable(final String text, final String command, final String hover, final boolean run) {
        this.ensureSection();
        this.lines.add(" <" + this.accent + ">| " + click(command, hover, run) + "<" + WHITE + ">" + esc(text) + "</click>");
        return this;
    }

    /** Raw MiniMessage line inside the current section, prefixed with "|". */
    public Card raw(final String miniMessage) {
        this.ensureSection();
        this.lines.add(" <" + this.accent + ">| " + miniMessage);
        return this;
    }

    /** Short description in white small caps, no header (loose description block). */
    public Card description(final String text) {
        this.lines.add("");
        for (final String part : wrap(text, 46)) {
            this.lines.add(" <" + WHITE + ">" + smallCaps(part));
        }
        return this;
    }

    /** Dark-gray note line. */
    public Card note(final String text) {
        this.lines.add(" <" + DIM + ">" + esc(text));
        return this;
    }

    /** Final action line in the accent color, clickable. */
    public Card action(final String text, final String command, final String hover) {
        this.lines.add("");
        this.lines.add(" " + click(command, hover, true) + "<" + this.accent + "><u>" + esc(text) + "</u></click>");
        return this;
    }

    /** Final action line that opens a web page. */
    public Card link(final String text, final String url, final String hover) {
        this.lines.add("");
        this.lines.add(" <hover:show_text:'<" + VALUE + ">" + esc(hover).replace("'", "\\'") + "'><click:open_url:'" + url.replace("'", "\\'") + "'><" + this.accent + "><u>" + esc(text) + "</u></click>");
        return this;
    }

    /** Controls section: "| <click> ➞ <result>" entries that suggest the command. */
    public Card controls(final String... pairs) {
        this.section("Controls");
        // triples: label, result, command to suggest
        for (int i = 0; i + 2 < pairs.length; i += 3) {
            this.lines.add(" <" + this.accent + ">| " + click(pairs[i + 2], "Click to fill in: " + pairs[i + 2], false)
                + "<" + this.accent + ">" + esc(pairs[i]) + " <" + DIM + ">➞ <" + WHITE + ">" + esc(pairs[i + 1]) + "</click>");
        }
        return this;
    }

    public void send(final CommandSender to) {
        for (final String line : this.lines) {
            to.sendMessage(line.isEmpty() ? Component.empty() : MM.deserialize(line));
        }
    }

    private void ensureSection() {
        if (!this.sectionOpen) {
            this.lines.add("");
            this.sectionOpen = true;
        }
    }

    // ------------------------------------------------------------------ helpers

    private static String click(final String command, final String hover, final boolean run) {
        return "<hover:show_text:'<" + VALUE + ">" + esc(hover).replace("'", "\\'") + "'><click:" + (run ? "run_command" : "suggest_command")
            + ":'" + command.replace("'", "\\'") + "'>";
    }

    public static String esc(final String text) {
        return MM.escapeTags(text == null ? "" : text);
    }

    /** Colored value for MiniMessage, escaped. */
    public static String color(final String color, final Object value) {
        return "<" + color + ">" + esc(String.valueOf(value)) + "</" + color + ">";
    }

    public static String bool(final boolean value) {
        return value ? color(GOOD, "on") : color(BAD, "off");
    }

    /** Human readable bytes. */
    public static String bytes(final long bytes) {
        if (bytes < 1024) return bytes + " B";
        final String[] units = {"KiB", "MiB", "GiB", "TiB"};
        double value = bytes;
        int unit = -1;
        while (value >= 1024 && unit < units.length - 1) {
            value /= 1024;
            unit++;
        }
        return String.format(Locale.ROOT, value >= 100 ? "%.0f %s" : value >= 10 ? "%.1f %s" : "%.2f %s", value, units[unit]);
    }

    public static String percent(final double fraction) {
        return String.format(Locale.ROOT, fraction >= 0.1 ? "%.0f%%" : "%.1f%%", fraction * 100);
    }

    /** A 10-cell bar for a fraction in [0, 1]. */
    public static String bar(final double fraction, final String color) {
        final int filled = (int) Math.round(Math.max(0, Math.min(1, fraction)) * 10);
        return "<" + color + ">" + "▮".repeat(filled) + "<" + DIM + ">" + "▮".repeat(10 - filled);
    }

    private static final String NORMAL = "abcdefghijklmnopqrstuvwxyz";
    private static final String SMALL = "ᴀʙᴄᴅᴇꜰɢʜɪᴊᴋʟᴍɴᴏᴘǫʀꜱᴛᴜᴠᴡxʏᴢ";

    /** Small caps for subtitles, keys and short descriptions. */
    public static String smallCaps(final String text) {
        final StringBuilder sb = new StringBuilder(text.length());
        for (final char c : esc(text).toLowerCase(Locale.ROOT).toCharArray()) {
            final int i = NORMAL.indexOf(c);
            sb.append(i >= 0 ? SMALL.charAt(i) : c);
        }
        return sb.toString();
    }

    private static List<String> wrap(final String text, final int width) {
        final List<String> out = new ArrayList<>();
        final StringBuilder line = new StringBuilder();
        for (final String word : text.split(" ")) {
            if (line.length() > 0 && line.length() + 1 + word.length() > width) {
                out.add(line.toString());
                line.setLength(0);
            }
            if (line.length() > 0) line.append(' ');
            line.append(word);
        }
        if (line.length() > 0) out.add(line.toString());
        return out;
    }
}
