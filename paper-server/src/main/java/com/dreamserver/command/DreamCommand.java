package com.dreamserver.command;

import com.dreamserver.block.DecorativeBlocks;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import net.minecraft.core.BlockPos;
import net.minecraft.core.component.DataComponents;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.nbt.ByteTag;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.resources.Identifier;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.item.BlockItem;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.component.TypedEntityData;
import net.minecraft.world.level.block.EntityBlock;
import net.minecraft.world.level.block.entity.BlockEntity;
import net.minecraft.world.level.chunk.LevelChunk;
import org.bukkit.Bukkit;
import org.bukkit.World;
import org.bukkit.block.Block;
import org.bukkit.command.Command;
import org.bukkit.command.CommandSender;
import org.bukkit.craftbukkit.CraftWorld;
import org.bukkit.craftbukkit.entity.CraftPlayer;
import org.bukkit.entity.Player;
import org.jspecify.annotations.Nullable;
import com.dreamserver.ui.Card;

/**
 * /dream decorate|undecorate x1 y1 z1 x2 y2 z2 [world] [force]
 * /dream check
 * /dream give block [amount]
 */
public final class DreamCommand extends Command {

    private static final int MAX_CHUNKS = 16_384;

    public DreamCommand(final String name) {
        super(name);
        this.description = "DreamServer commands";
        this.usageMessage = "/dream <decorate|undecorate> x1 y1 z1 x2 y2 z2 [world] [force] | /dream check | /dream give <block> [amount] | /dream template <list|info|use|reload|settings|world|set|unset>";
        this.setPermission("dreamserver.command.dream");
    }

    @Override
    public boolean execute(final CommandSender sender, final String label, final String[] args) {
        if (!this.testPermission(sender)) {
            return true;
        }
        if (args.length == 0) {
            help(sender);
            return true;
        }
        switch (args[0].toLowerCase(Locale.ROOT)) {
            case "decorate" -> this.region(sender, args, true);
            case "undecorate" -> this.region(sender, args, false);
            case "check" -> this.check(sender);
            case "give" -> this.give(sender, args);
            case "template" -> TemplateSubcommand.execute(sender, args);
            case "region" -> RegionSubcommand.execute(sender, args);
            case "disk" -> DiskSubcommand.execute(sender, args);
            case "profiler" -> ProfilerSubcommand.execute(sender, args);
            case "pregen" -> PregenSubcommand.execute(sender, args);
            case "chunk" -> ChunkSubcommand.execute(sender, args);
            case "model" -> ModelSubcommand.execute(sender, args);
            case "instance" -> InstanceSubcommand.execute(sender, args);
            case "network" -> NetworkSubcommand.execute(sender, args);
            case "debug" -> DebugSubcommand.execute(sender, args);
            default -> help(sender);
        }
        return true;
    }

    private void region(final CommandSender sender, final String[] args, final boolean decorative) {
        if (args.length < 7) {
            Card.error(sender, "Usage: /dream " + args[0] + " x1 y1 z1 x2 y2 z2 [world] [force]");
            return;
        }
        final int[] c = new int[6];
        for (int i = 0; i < 6; i++) {
            try {
                c[i] = Integer.parseInt(args[i + 1]);
            } catch (final NumberFormatException ex) {
                Card.error(sender, "Invalid coordinate: " + args[i + 1]);
                return;
            }
        }
        boolean force = false;
        World world = sender instanceof Player player ? player.getWorld() : null;
        for (int i = 7; i < args.length; i++) {
            if (args[i].equalsIgnoreCase("force")) {
                force = true;
            } else {
                world = Bukkit.getWorld(args[i]);
            }
        }
        if (world == null) {
            Card.error(sender, "Unknown world; from the console pass the world name.");
            return;
        }
        final int minX = Math.min(c[0], c[3]), maxX = Math.max(c[0], c[3]);
        final int minY = Math.min(c[1], c[4]), maxY = Math.max(c[1], c[4]);
        final int minZ = Math.min(c[2], c[5]), maxZ = Math.max(c[2], c[5]);
        final long chunks = (long) ((maxX >> 4) - (minX >> 4) + 1) * ((maxZ >> 4) - (minZ >> 4) + 1);
        if (chunks > MAX_CHUNKS) {
            Card.error(sender, "Region too large: " + chunks + " chunks (max " + MAX_CHUNKS + ").");
            return;
        }

        final ServerLevel level = ((CraftWorld) world).getHandle();
        int changed = 0, skippedWithItems = 0, unchanged = 0;
        for (int cx = minX >> 4; cx <= maxX >> 4; cx++) {
            for (int cz = minZ >> 4; cz <= maxZ >> 4; cz++) {
                final LevelChunk chunk = level.getChunk(cx, cz);
                for (final BlockEntity blockEntity : new ArrayList<>(chunk.getBlockEntities().values())) {
                    final BlockPos pos = blockEntity.getBlockPos();
                    if (pos.getX() < minX || pos.getX() > maxX || pos.getY() < minY || pos.getY() > maxY || pos.getZ() < minZ || pos.getZ() > maxZ) {
                        continue;
                    }
                    if (blockEntity.dreamDecorative == decorative) {
                        unchanged++;
                    } else if (DecorativeBlocks.setDecorative(blockEntity, decorative, force)) {
                        changed++;
                    } else {
                        skippedWithItems++;
                    }
                }
            }
        }
        final Card card = Card.of(Card.BLOCKS, decorative ? "item/hopper" : "item/chest_minecart",
            decorative ? "Decorated region" : "Restored region", "decorative block entities")
            .section("Result")
            .stat(decorative ? "Now decorative" : "Now normal", changed, Card.GOOD)
            .stat("Already " + (decorative ? "decorative" : "normal"), unchanged);
        if (skippedWithItems > 0) {
            card.stat("Skipped (have items)", skippedWithItems, Card.WARN)
                .note("Add 'force' to mark them anyway; items stay stored.");
        }
        card.send(sender);
    }

    private void help(final CommandSender sender) {
        Card.of(Card.DREAM, "item/nether_star", "DreamServer", "commands")
            .description("Performance fork of Paper. Click a line to fill in the command.")
            .controls(
                "/dream template", "Server templates (what runs)", "/dream template ",
                "/dream region", "World compression and codecs", "/dream region ",
                "/dream disk", "Where the disk space goes", "/dream disk",
                "/dream pregen", "Generate terrain ahead", "/dream pregen ",
                "/dream network", "Compression and what is sent", "/dream network",
                "/dream chunk", "Look at, regenerate or fix chunks", "/dream chunk ",
                "/dream model", "Areas that go back to a model", "/dream model",
                "/dream instance", "Worlds in memory from a model", "/dream instance",
                "/dream decorate <area>", "Freeze block entities", "/dream decorate ",
                "/dream undecorate <area>", "Restore block entities", "/dream undecorate ",
                "/dream check", "Inspect the block you look at", "/dream check",
                "/dream give <block>", "Decorative block item", "/dream give ")
            .send(sender);
    }

    private void check(final CommandSender sender) {
        if (!(sender instanceof Player player)) {
            Card.error(sender, "Only players can use /dream check.");
            return;
        }
        final Block target = player.getTargetBlockExact(8);
        if (target == null) {
            Card.error(sender, "Look at a block within 8 blocks.");
            return;
        }
        final ServerLevel level = ((CraftWorld) target.getWorld()).getHandle();
        final BlockEntity blockEntity = level.getBlockEntity(new BlockPos(target.getX(), target.getY(), target.getZ()));
        final java.util.Map<String, String> data = com.dreamserver.world.BlockStore.describe(level, new BlockPos(target.getX(), target.getY(), target.getZ()));
        if (!data.isEmpty()) {
            final Card card = Card.of(Card.BLOCKS, "item/name_tag", target.getType().getKey().toString(), "data of plugins").section("Values");
            data.forEach((key, value) -> card.stat(key, value.length() > 60 ? value.substring(0, 60) + "..." : value));
            card.send(sender);
        }
        if (blockEntity == null) {
            Card.of(Card.BLOCKS, "item/spyglass", target.getType().getKey().toString(), "block check")
                .section("State").stat("Block entity", "none", Card.DIM)
                .note("Only blocks with a block entity can be decorative.")
                .send(sender);
        } else {
            final org.bukkit.Location l = target.getLocation();
            final String pos = l.getBlockX() + " " + l.getBlockY() + " " + l.getBlockZ();
            Card.of(Card.BLOCKS, "item/spyglass", target.getType().getKey().toString(), "block check")
                .section("State")
                .statRaw("Mode", blockEntity.dreamDecorative ? Card.color(Card.BLOCKS, "decorative") : Card.color(Card.GOOD, "normal"))
                .stat("Ticks", blockEntity.dreamDecorative ? "no" : "yes", blockEntity.dreamDecorative ? Card.BAD : Card.GOOD)
                .stat("Container", blockEntity.dreamDecorative ? "no" : (blockEntity instanceof net.minecraft.world.Container ? "yes" : "-"))
                .action(blockEntity.dreamDecorative ? "Click to make it normal" : "Click to make it decorative",
                    "/dream " + (blockEntity.dreamDecorative ? "undecorate " : "decorate ") + pos + " " + pos + " " + target.getWorld().getName(),
                    blockEntity.dreamDecorative ? "It will tick and work as a container again" : "Stops ticking and container logic; looks the same")
                .send(sender);
        }
    }

    private void give(final CommandSender sender, final String[] args) {
        if (!(sender instanceof Player player)) {
            Card.error(sender, "Only players can use /dream give.");
            return;
        }
        if (args.length < 2) {
            Card.error(sender, "Usage: /dream give <block> [amount]");
            return;
        }
        final ItemStack stack = decorativeItem(args[1], args.length > 2 ? parseAmount(args[2]) : 1);
        if (stack == null) {
            Card.error(sender, args[1] + " is not a block with a block entity.");
            return;
        }
        ((CraftPlayer) player).getHandle().getInventory().add(stack);
        Card.line(sender, Card.BLOCKS, "item/hopper", "Gave a decorative " + args[1] + ". It places without ticking.");
    }

    private static int parseAmount(final String value) {
        try {
            return Math.max(1, Math.min(64, Integer.parseInt(value)));
        } catch (final NumberFormatException ex) {
            return 1;
        }
    }

    /** An item that places a decorative block entity, or null if the block has no block entity. */
    public static @Nullable ItemStack decorativeItem(final String blockId, final int amount) {
        final Identifier id = Identifier.tryParse(blockId.contains(":") ? blockId : "minecraft:" + blockId);
        if (id == null) {
            return null;
        }
        final Item item = BuiltInRegistries.ITEM.getValue(id);
        if (!(item instanceof BlockItem blockItem) || !(blockItem.getBlock() instanceof EntityBlock entityBlock)) {
            return null;
        }
        final BlockEntity sample = entityBlock.newBlockEntity(BlockPos.ZERO, blockItem.getBlock().defaultBlockState());
        if (sample == null) {
            return null;
        }
        final CompoundTag bukkitValues = new CompoundTag();
        bukkitValues.put(DecorativeBlocks.KEY.toString(), ByteTag.valueOf((byte) 1));
        final CompoundTag data = new CompoundTag();
        data.put("PublicBukkitValues", bukkitValues);
        final ItemStack stack = new ItemStack(item, amount);
        stack.set(DataComponents.BLOCK_ENTITY_DATA, TypedEntityData.of(sample.getType(), data));
        return stack;
    }

    @Override
    public List<String> tabComplete(final CommandSender sender, final String alias, final String[] args) {
        if (args.length == 1) {
            return List.of("decorate", "undecorate", "check", "give", "template", "region", "disk", "pregen", "chunk", "model", "instance", "network", "profiler").stream().filter(s -> s.startsWith(args[0].toLowerCase(Locale.ROOT))).toList();
        }
        if (args.length >= 2 && args[0].equalsIgnoreCase("disk")) {
            return DiskSubcommand.complete(args);
        }
        if (args.length >= 2 && args[0].equalsIgnoreCase("pregen")) {
            return PregenSubcommand.complete(args);
        }
        if (args.length >= 2 && args[0].equalsIgnoreCase("chunk")) {
            return ChunkSubcommand.complete(args);
        }
        if (args.length >= 2 && args[0].equalsIgnoreCase("instance")) {
            return InstanceSubcommand.complete(args);
        }
        if (args.length >= 2 && args[0].equalsIgnoreCase("model")) {
            return ModelSubcommand.complete(args);
        }
        if (args.length == 2 && args[0].equalsIgnoreCase("network")) {
            return NetworkSubcommand.ACTIONS;
        }
        if (args.length == 2 && args[0].equalsIgnoreCase("profiler")) {
            return ProfilerSubcommand.ACTIONS;
        }
        if (args.length == 2 && args[0].equalsIgnoreCase("region")) {
            return RegionSubcommand.ACTIONS;
        }
        if (args.length == 3 && args[0].equalsIgnoreCase("region") && args[1].equalsIgnoreCase("convert")) {
            return java.util.List.of("lucid", "nbt");
        }
        if (args.length >= 2 && args[0].equalsIgnoreCase("template")) {
            return TemplateSubcommand.complete(args);
        }
        if (args.length == 2 && args[0].equalsIgnoreCase("give")) {
            return List.of("hopper", "chest", "barrel", "furnace", "blast_furnace", "smoker", "dropper", "dispenser", "brewing_stand", "campfire");
        }
        return List.of();
    }
}
