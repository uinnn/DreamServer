package com.dreamserver.world;

import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.util.ArrayList;
import java.util.List;

/** A square or circle of chunks, and the file of each dimension that remembers which ones were generated ahead. */
public record PregenArea(boolean circle, int centerX, int centerZ, int radius) {

    private static final String FILE = "dreamserver-pregen.json";

    /** All in chunks. The circle includes every chunk whose centre is inside it. */
    public boolean contains(final int x, final int z) {
        final long dx = Math.abs((long) x - this.centerX);
        final long dz = Math.abs((long) z - this.centerZ);
        if (dx > this.radius || dz > this.radius) return false;
        return !this.circle || dx * dx + dz * dz <= (long) this.radius * this.radius;
    }

    public long chunks() {
        if (!this.circle) return (2L * this.radius + 1) * (2L * this.radius + 1);
        long total = 0;
        for (long dz = -this.radius; dz <= this.radius; dz++) {
            long half = (long) Math.sqrt((double) ((long) this.radius * this.radius - dz * dz));
            while ((half + 1) * (half + 1) + dz * dz <= (long) this.radius * this.radius) half++;
            while (half * half + dz * dz > (long) this.radius * this.radius) half--;
            total += 2 * half + 1;
        }
        return total;
    }

    JsonObject toJson() {
        final JsonObject out = new JsonObject();
        out.addProperty("shape", this.circle ? "circle" : "square");
        out.addProperty("x", this.centerX);
        out.addProperty("z", this.centerZ);
        out.addProperty("radius", this.radius);
        return out;
    }

    static PregenArea fromJson(final JsonObject json) {
        return new PregenArea(json.get("shape").getAsString().equals("circle"), json.get("x").getAsInt(), json.get("z").getAsInt(), json.get("radius").getAsInt());
    }

    // ------------------------------------------------------------------ file

    static JsonObject read(final Path dimension) {
        final Path file = dimension.resolve(FILE);
        if (!Files.isRegularFile(file)) return new JsonObject();
        try {
            return JsonParser.parseString(Files.readString(file, StandardCharsets.UTF_8)).getAsJsonObject();
        } catch (final IOException | RuntimeException ex) {
            org.slf4j.LoggerFactory.getLogger("DreamServer").warn("[pregen] could not read {}", file, ex);
            return new JsonObject();
        }
    }

    static void write(final Path dimension, final JsonObject json) throws IOException {
        Files.createDirectories(dimension);
        final Path temp = dimension.resolve(FILE + ".tmp");
        Files.writeString(temp, json.toString(), StandardCharsets.UTF_8);
        Files.move(temp, dimension.resolve(FILE), StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE);
    }

    /** Areas of a dimension that were generated ahead on purpose: storage.prune-virgin must not delete them. */
    public static List<PregenArea> keptAreas(final Path dimension) {
        final List<PregenArea> out = new ArrayList<>();
        final JsonObject json = read(dimension);
        if (json.has("areas")) for (final JsonElement area : json.getAsJsonArray("areas")) out.add(fromJson(area.getAsJsonObject()));
        if (json.has("job")) out.add(fromJson(json.getAsJsonObject("job"))); // half done: goes on after the restart
        return out;
    }

    static void keep(final JsonObject file, final PregenArea area) {
        final JsonArray areas = file.has("areas") ? file.getAsJsonArray("areas") : new JsonArray();
        for (final JsonElement old : areas) if (fromJson(old.getAsJsonObject()).equals(area)) return;
        areas.add(area.toJson());
        file.add("areas", areas);
    }
}
