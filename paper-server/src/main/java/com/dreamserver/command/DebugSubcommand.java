package com.dreamserver.command;

import com.dreamserver.storage.EntitySaveFilter;
import com.dreamserver.ui.Card;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.util.ProblemReporter;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.EntitySpawnReason;
import net.minecraft.world.entity.EntityType;
import net.minecraft.world.level.storage.TagValueOutput;
import org.bukkit.command.CommandSender;

/** /dream debug lean-entities: proves the lean entity filter round-trips every loaded entity. */
final class DebugSubcommand {

    private DebugSubcommand() {
    }

    static void execute(final CommandSender sender, final String[] args) {
        if (args.length < 2 || !args[1].equalsIgnoreCase("lean-entities")) {
            Card.error(sender, "Usage: /dream debug lean-entities");
            return;
        }
        int checked = 0, identical = 0, equivalent = 0, failed = 0;
        long fullBytes = 0, leanBytes = 0;
        final java.io.ByteArrayOutputStream fullBin = new java.io.ByteArrayOutputStream();
        final java.io.ByteArrayOutputStream leanBin = new java.io.ByteArrayOutputStream();
        String firstDiff = null;
        for (final ServerLevel level : MinecraftServer.getServer().getAllLevels()) {
            for (final Entity entity : level.getAllEntities()) {
                if (entity instanceof net.minecraft.server.level.ServerPlayer || entity.isPassenger()) continue;
                final CompoundTag original = save(entity, level);
                if (original == null) continue;
                final CompoundTag lean = EntitySaveFilter.filterEntity(original);
                final Entity restored = EntityType.loadEntityRecursive(lean.copy(), level, new net.minecraft.world.entity.EntitySpawnRequest(EntitySpawnReason.LOAD, false), e -> e);
                checked++;
                fullBytes += original.toString().length();
                leanBytes += lean.toString().length();
                try {
                    net.minecraft.nbt.NbtIo.write(original, new java.io.DataOutputStream(fullBin));
                    net.minecraft.nbt.NbtIo.write(lean, new java.io.DataOutputStream(leanBin));
                } catch (final java.io.IOException ignored) {
                }
                final CompoundTag again = restored == null ? null : save(restored, level);
                if (again != null && again.equals(original)) {
                    identical++;
                } else if (again != null && EntitySaveFilter.filterEntity(again).equals(lean)) {
                    // same state: the only difference is attribute entries that hold the type's default value
                    equivalent++;
                } else {
                    failed++;
                    if (firstDiff == null) {
                        firstDiff = entity.getType().toShortString() + ": " + diff(original, again);
                        org.slf4j.LoggerFactory.getLogger("DreamServer").info("[lean-entities] original attributes: {}", original.get("attributes"));
                        org.slf4j.LoggerFactory.getLogger("DreamServer").info("[lean-entities] lean attributes:     {}", lean.get("attributes"));
                        org.slf4j.LoggerFactory.getLogger("DreamServer").info("[lean-entities] restored attributes: {}", again == null ? null : again.get("attributes"));
                    }
                }
            }
        }
        final Card card = Card.of(Card.STORAGE, "item/spyglass", "Lean entities check", "round trip of every loaded entity");
        card.section("Result")
            .stat("Entities checked", checked)
            .stat("Byte-identical", identical, Card.GOOD)
            .stat("Same state (default attrs)", equivalent, Card.GOOD)
            .stat("Different", failed, failed == 0 ? Card.GOOD : Card.BAD)
            .stat("NBT text size", fullBytes == 0 ? "-" : String.format(java.util.Locale.ROOT, "-%.0f%%", (1 - (double) leanBytes / fullBytes) * 100))
            .stat("Binary NBT", fullBin.size() == 0 ? "-" : String.format(java.util.Locale.ROOT, "-%.0f%%", (1 - (double) leanBin.size() / fullBin.size()) * 100))
            .stat("Compressed (zstd 3)", fullBin.size() == 0 ? "-" : String.format(java.util.Locale.ROOT, "-%.0f%%",
                (1 - (double) com.github.luben.zstd.Zstd.compress(leanBin.toByteArray(), 3).length / com.github.luben.zstd.Zstd.compress(fullBin.toByteArray(), 3).length) * 100));
        if (firstDiff != null) card.note(firstDiff.length() > 200 ? firstDiff.substring(0, 200) : firstDiff);
        card.send(sender);
    }

    private static CompoundTag save(final Entity entity, final ServerLevel level) {
        final TagValueOutput out = TagValueOutput.createWithContext(ProblemReporter.DISCARDING, level.registryAccess());
        return entity.save(out) ? out.buildResult() : null;
    }

    private static String diff(final CompoundTag a, final CompoundTag b) {
        if (b == null) return "could not be restored";
        final StringBuilder sb = new StringBuilder();
        for (final String key : a.keySet()) {
            if (!java.util.Objects.equals(a.get(key), b.get(key))) sb.append(key).append(' ');
        }
        for (final String key : b.keySet()) {
            if (!a.contains(key)) sb.append('+').append(key).append(' ');
        }
        return sb.toString();
    }
}
