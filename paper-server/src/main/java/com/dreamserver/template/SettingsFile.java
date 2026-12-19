package com.dreamserver.template;

import com.google.gson.Gson;
import com.google.gson.GsonBuilder;
import java.io.BufferedReader;
import java.io.File;
import java.io.IOException;
import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.util.ArrayList;
import java.util.Collection;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.TreeSet;
import java.util.regex.Pattern;
import org.bukkit.configuration.InvalidConfigurationException;
import org.bukkit.configuration.file.YamlConfiguration;
import org.jspecify.annotations.Nullable;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * Writes dream.yml and the templates with every setting in them and what it does (dream-settings.txt). A setting nobody chose is
 * a comment that shows the value in use, so a file only decides what its owner wrote: were the defaults real values, dream.yml
 * would win over the template in everything.
 */
public final class SettingsFile {

    private static final Logger LOGGER = LoggerFactory.getLogger("DreamServer");
    private static final String MARK = "# dream-format: 1";
    private static final Pattern PLAIN = Pattern.compile("[A-Za-z][A-Za-z0-9_./-]*(:[A-Za-z0-9_./-]+)?( [A-Za-z0-9_./-]+)*");
    private static final Pattern KEYWORD = Pattern.compile("(?i)true|false|yes|no|on|off|null|y|n");
    private static final Gson QUOTE = new GsonBuilder().disableHtmlEscaping().create();

    private static @Nullable Map<String, List<String>> texts;

    /** A section, or a setting when it has no children. */
    private static final class Node {
        final Map<String, Node> children = new LinkedHashMap<>();
    }

    private SettingsFile() {
    }

    /** Reads a file strictly: a typing mistake must never look like an empty file, which would then be written back. */
    public static YamlConfiguration read(final File file) throws IOException {
        final YamlConfiguration yaml = new YamlConfiguration();
        if (!file.exists()) return yaml;
        try {
            yaml.load(file);
        } catch (final InvalidConfigurationException ex) {
            throw new IOException(file.getName() + " has a mistake and was not used or changed. " + ex.getMessage(), ex);
        }
        return yaml;
    }

    /** Key or section to its explanation, in the order of the file. */
    static synchronized Map<String, List<String>> texts() {
        if (texts != null) return texts;
        final Map<String, List<String>> found = new LinkedHashMap<>();
        try (BufferedReader reader = new BufferedReader(new InputStreamReader(Objects.requireNonNull(SettingsFile.class.getResourceAsStream("/dream-settings.txt")), StandardCharsets.UTF_8))) {
            List<String> current = null;
            for (String line; (line = reader.readLine()) != null; ) {
                if (line.startsWith("[") && line.endsWith("]")) found.put(line.substring(1, line.length() - 1), current = new ArrayList<>());
                else if (current != null && !line.isBlank()) current.add(line);
            }
        } catch (final IOException ex) {
            throw new IllegalStateException(ex);
        }
        return texts = found;
    }

    /** {@code below}: what the template says, for the settings that are not chosen here. */
    static String dream(final String template, final Collection<String> templates, final Map<String, Object> overrides, final Map<String, Map<String, Object>> worlds, final Map<String, Object> below, final Map<String, String> notes) {
        final StringBuilder out = new StringBuilder();
        comment(out, 0, List.of(
            "CONFIGURAÇÃO DO DREAMSERVER",
            "",
            "Como mudar uma opção: apague o # do começo da linha dela e troque o valor. Só o #, sem mexer nos espaços.",
            "Linha com # não vale nada: mostra o valor que está em uso agora, que vem do padrão ou do template.",
            "Para voltar atrás, apague a linha; ela reaparece com #. Aplique com /dream template reload.",
            "O que diz [precisa reiniciar] só muda quando o servidor liga de novo.",
            "",
            "Este arquivo é reescrito pelo servidor: seus valores ficam, e também o comentário no fim da linha de uma opção sua.",
            "Outros comentários seus se perdem."));
        out.append(MARK).append("\n\n");
        comment(out, 0, List.of(
            "TEMPLATE: o tipo do servidor. É um arquivo da pasta templates/, sem o .yml, e decide o ponto de partida de tudo abaixo.",
            "vanilla: igual ao Paper. survival: survival mais leve. performance: survival para muita gente. skyblock, prison, rankup,",
            "creative, minigame e lobby: desligam o que esse tipo de servidor não usa.",
            "Nesta máquina: " + String.join(", ", new TreeSet<>(templates)) + "."));
        out.append("template: ").append(value(template)).append("\n\n");
        comment(out, 0, List.of("OPÇÕES: o que você escolher aqui vence o template."));
        out.append("overrides:\n");
        body(out, overrides, below, "do template " + template, notes);
        comment(out, 0, List.of(
            "MUNDOS: opções só para um mundo. Servem as que dizem [por mundo], as gamerules e as do paper-world. Vencem tudo acima.",
            "Exemplo:",
            "    worlds:",
            "      world_nether:",
            "        entities:",
            "          spawning:",
            "            monsters: true"));
        worlds(out, worlds);
        return out.toString();
    }

    static String template(final Template template, final Map<String, Object> inherited, final Map<String, String> notes) {
        final StringBuilder out = new StringBuilder();
        comment(out, 0, List.of(
            "TEMPLATE DO DREAMSERVER. Para usar: template: " + template.id() + " no dream.yml, ou /dream template use " + template.id() + ".",
            "Pode editar. Para fazer o seu sem mexer neste: /dream template create <nome> " + template.id(),
            "",
            "Como mudar uma opção: apague o # do começo da linha dela e troque o valor. Só o #, sem mexer nos espaços.",
            "Linha com # não vale nada: mostra o valor que vem do padrão ou do template de cima (extends).",
            "Seus valores ficam quando o servidor reescreve o arquivo, e também o comentário no fim da linha de uma opção sua."));
        out.append(MARK).append("\n\n");
        out.append("name: ").append(value(template.name())).append('\n');
        out.append("description: ").append(value(template.description())).append("\n\n");
        comment(out, 0, List.of("EXTENDS: começa com tudo o que este outro template tem. Pode ser mais de um: [skyblock, prison]; o último vence."));
        if (template.parents().isEmpty()) out.append("#extends: vanilla\n\n");
        else out.append("extends: ").append(value(template.parents().size() == 1 ? template.parents().get(0) : template.parents())).append("\n\n");
        out.append("settings:\n");
        body(out, template.settings(), inherited, "do template de cima", notes);
        comment(out, 0, List.of("MUNDOS: opções só para um mundo, com o nome dele. Servem as que dizem [por mundo], as gamerules e as do paper-world."));
        worlds(out, template.worlds());
        return out.toString();
    }

    private static void worlds(final StringBuilder out, final Map<String, Map<String, Object>> worlds) {
        if (worlds.values().stream().allMatch(Map::isEmpty)) {
            out.append("worlds: {}\n");
            return;
        }
        out.append("worlds:\n");
        worlds.forEach((world, values) -> {
            if (values.isEmpty()) return;
            out.append("  ").append(key(world)).append(":\n");
            final Node root = new Node();
            values.keySet().forEach(key -> add(root, key));
            plain(out, root, "", 4, values);
        });
    }

    private static void plain(final StringBuilder out, final Node node, final String path, final int indent, final Map<String, Object> values) {
        node.children.forEach((name, child) -> {
            final String full = path + name;
            if (child.children.isEmpty()) {
                out.append(" ".repeat(indent)).append(key(name)).append(": ").append(value(values.get(full))).append('\n');
            } else {
                out.append(" ".repeat(indent)).append(key(name)).append(":\n");
                plain(out, child, full + ".", indent + 2, values);
            }
        });
    }

    private static void body(final StringBuilder out, final Map<String, Object> chosen, final Map<String, Object> below, final String source, final Map<String, String> notes) {
        final Node root = new Node();
        texts().keySet().forEach(key -> add(root, key));
        SettingsRegistry.entries().keySet().forEach(key -> add(root, key));
        chosen.keySet().forEach(key -> add(root, key)); // also what this version does not know: nothing may get lost
        sections(out, root, "", 2, chosen, below, source, notes);
        out.append('\n');
    }

    private static void sections(final StringBuilder out, final Node node, final String path, final int indent, final Map<String, Object> chosen, final Map<String, Object> below, final String source, final Map<String, String> notes) {
        node.children.forEach((name, child) -> {
            final String full = path + name, space = " ".repeat(indent);
            final SettingsRegistry.Entry entry = SettingsRegistry.entries().get(full);
            final boolean bridge = path.isEmpty() && SettingsRegistry.isKnown(full + ".x"); // gamerules, paper-world, paper-global
            if (path.isEmpty()) {
                out.append('\n').append(space).append("# ").append("=".repeat(100)).append('\n');
            } else if (entry != null || texts().containsKey(full)) {
                out.append('\n');
            }
            comment(out, indent, texts().getOrDefault(full, entry == null ? List.of() : List.of(entry.meta().description())));
            if (entry == null && (!child.children.isEmpty() || bridge)) {
                out.append(space).append(key(name)).append(":\n");
                sections(out, child, full + ".", indent + 2, chosen, below, source, notes);
                return;
            }
            final boolean set = chosen.containsKey(full);
            if (entry != null) {
                final boolean inherited = below.containsKey(full);
                out.append(space).append("# Padrão: ").append(value(entry.defaultValue()));
                if (inherited) out.append(" | ").append(source).append(": ").append(value(below.get(full)));
                out.append(entry.global() ? " [servidor inteiro]" : " [por mundo]").append(entry.meta().restart() ? " [precisa reiniciar]\n" : "\n");
                if (!set) {
                    out.append(space).append('#').append(key(name)).append(": ").append(value(inherited ? below.get(full) : entry.defaultValue())).append('\n');
                    return;
                }
            } else if (!SettingsRegistry.isKnown(full)) {
                out.append(space).append("# ATENÇÃO: esta opção não existe. Confira o nome, ou apague a linha.\n");
            }
            out.append(space).append(key(name)).append(": ").append(value(chosen.get(full)));
            final String note = notes.get(full);
            if (note != null) out.append(" # ").append(note);
            out.append('\n');
        });
    }

    private static void add(final Node root, final String key) {
        Node node = root;
        for (final String part : key.split("\\.")) node = node.children.computeIfAbsent(part, p -> new Node());
    }

    private static void comment(final StringBuilder out, final int indent, final List<String> lines) {
        for (final String line : lines) out.append(" ".repeat(indent)).append(line.isEmpty() ? "#" : "# ").append(line).append('\n');
    }

    private static String key(final String name) {
        return name.matches("[A-Za-z_][A-Za-z0-9_-]*") && !KEYWORD.matcher(name).matches() ? name : QUOTE.toJson(name);
    }

    private static String value(final @Nullable Object value) {
        if (value instanceof Boolean || value instanceof Number) return value.toString();
        if (value instanceof final List<?> list) return "[" + String.join(", ", list.stream().map(SettingsFile::value).toList()) + "]";
        if (value instanceof final String text && PLAIN.matcher(text).matches() && !KEYWORD.matcher(text).matches()) return text;
        return QUOTE.toJson(value); // JSON is YAML too
    }

    /** Comments at the end of the lines of chosen settings. */
    static Map<String, String> notes(final YamlConfiguration yaml, final String section, final Collection<String> keys) {
        final Map<String, String> notes = new LinkedHashMap<>();
        for (final String key : keys) {
            final List<String> lines = yaml.getInlineComments(section + "." + key);
            final String text = String.join(" ", lines.stream().filter(Objects::nonNull).map(String::trim).toList()).trim();
            if (!text.isEmpty()) notes.put(key, text);
        }
        return notes;
    }

    /** Writes only when something changed; the file as it was before this format is kept as {@code <name>.old}. */
    static void write(final File file, final String content) {
        final Path path = file.toPath().toAbsolutePath();
        try {
            if (Files.exists(path)) {
                final String before = Files.readString(path, StandardCharsets.UTF_8);
                if (before.equals(content)) return;
                if (!before.contains("# dream-format:")) Files.copy(path, path.resolveSibling(file.getName() + ".old"), StandardCopyOption.REPLACE_EXISTING);
            }
            final Path temp = path.resolveSibling(file.getName() + ".tmp");
            Files.writeString(temp, content, StandardCharsets.UTF_8);
            Files.move(temp, path, StandardCopyOption.REPLACE_EXISTING);
        } catch (final IOException ex) {
            LOGGER.warn("Could not write {}", file, ex);
        }
    }
}
