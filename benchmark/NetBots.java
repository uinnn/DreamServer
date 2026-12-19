import io.netty.buffer.ByteBuf;
import io.netty.buffer.Unpooled;
import java.io.BufferedReader;
import java.io.InputStreamReader;
import java.net.InetSocketAddress;
import java.net.StandardSocketOptions;
import java.nio.ByteBuffer;
import java.nio.channels.SelectionKey;
import java.nio.channels.Selector;
import java.nio.channels.SocketChannel;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ConcurrentLinkedQueue;
import java.util.zip.Inflater;
import net.minecraft.SharedConstants;
import net.minecraft.network.ProtocolInfo;
import net.minecraft.network.protocol.configuration.ConfigurationProtocols;
import net.minecraft.network.protocol.game.GameProtocols;
import net.minecraft.network.protocol.login.LoginProtocols;

/**
 * Fake players for netbench.py: log in, walk in circles, answer what the server needs answered and count what arrives. All of
 * them share one thread and only look at the number of most packets, so they cost little next to the server.
 *
 * Arguments: port, number of bots, view distance, milliseconds between joins, whether they stand still. Commands on stdin: reset, report, stall (nobody
 * reads any more), quit.
 */
public final class NetBots {

    static final Map<String, Integer> OUT = new HashMap<>(); // "play/move_player_pos_rot" -> number
    static final Map<Integer, String> PLAY = new HashMap<>();
    static final Map<Integer, String> CONFIG = new HashMap<>(), LOGIN = new HashMap<>();

    static final int LOGIN_STATE = 0, CONFIG_STATE = 1, PLAY_STATE = 2;

    static final java.io.PrintStream STDOUT = System.out, STDERR = System.err;
    static long packets, bytes, reads;
    static final long[] byType = new long[512], bytesByType = new long[512];
    static long[] pings = new long[1 << 20];
    static int pingCount, playing, lost;
    static boolean still;

    static void names(final ProtocolInfo.Details details, final String prefix, final Map<Integer, String> in) {
        details.listPackets((type, id) -> {
            if (in != null) in.put(id, type.id().getPath());
            else OUT.put(prefix + type.id().getPath(), id);
        });
    }

    static void varInt(final ByteBuf out, int value) {
        while ((value & -128) != 0) {
            out.writeByte(value & 127 | 128);
            value >>>= 7;
        }
        out.writeByte(value);
    }

    static int varInt(final ByteBuf in) {
        int value = 0, shift = 0, b;
        do {
            b = in.readByte();
            value |= (b & 127) << shift;
            shift += 7;
        } while ((b & 128) != 0);
        return value;
    }

    static void string(final ByteBuf out, final String s) {
        final byte[] raw = s.getBytes(StandardCharsets.UTF_8);
        varInt(out, raw.length);
        out.writeBytes(raw);
    }

    static final class Bot {
        final SocketChannel socket;
        final String name;
        final int index, view;
        final ByteBuf in = Unpooled.buffer(1 << 16);
        final ByteBuf out = Unpooled.buffer(1 << 10);
        final Inflater inflater = new Inflater();
        int state = LOGIN_STATE;
        boolean compressed, placed;
        double homeX, y, homeZ;
        int age;

        Bot(final int port, final int index, final int view) throws Exception {
            this.index = index;
            this.view = view;
            this.name = "Bot" + index;
            this.socket = SocketChannel.open(new InetSocketAddress("127.0.0.1", port));
            this.socket.setOption(StandardSocketOptions.TCP_NODELAY, true);
            this.socket.configureBlocking(false);
            final ByteBuf intention = packet("handshake/intention");
            varInt(intention, SharedConstants.getCurrentVersion().protocolVersion());
            string(intention, "localhost");
            intention.writeShort(port);
            varInt(intention, 2);
            this.send(intention);
            final ByteBuf hello = packet("login/hello");
            string(hello, this.name);
            final UUID id = UUID.nameUUIDFromBytes(("OfflinePlayer:" + this.name).getBytes(StandardCharsets.UTF_8));
            hello.writeLong(id.getMostSignificantBits()).writeLong(id.getLeastSignificantBits());
            this.send(hello);
        }

        static ByteBuf packet(final String name) {
            final Integer id = OUT.get(name);
            if (id == null) throw new IllegalStateException("no packet " + name + " in " + OUT.keySet());
            final ByteBuf body = Unpooled.buffer(64);
            varInt(body, id);
            return body;
        }

        void send(final ByteBuf body) throws Exception {
            varInt(this.out, body.readableBytes() + (this.compressed ? 1 : 0));
            if (this.compressed) this.out.writeByte(0); // always small, never compressed
            this.out.writeBytes(body);
            this.flush();
        }

        void flush() throws Exception {
            if (!this.out.isReadable()) return;
            final int written = this.socket.write(this.out.nioBuffer());
            this.out.skipBytes(written);
            this.out.discardReadBytes();
        }

        void read(final ByteBuffer shared) throws Exception {
            shared.clear();
            final int n = this.socket.read(shared);
            if (n < 0) throw new java.io.EOFException("closed by the server");
            reads++;
            bytes += n;
            shared.flip();
            this.in.writeBytes(shared);
            while (true) {
                this.in.markReaderIndex();
                int length = 0, shift = 0, b = 128;
                while ((b & 128) != 0 && this.in.isReadable()) {
                    b = this.in.readByte();
                    length |= (b & 127) << shift;
                    shift += 7;
                }
                if ((b & 128) != 0 || this.in.readableBytes() < length) {
                    this.in.resetReaderIndex();
                    break;
                }
                this.frame(this.in.readSlice(length), length);
            }
            this.in.discardReadBytes();
        }

        void frame(ByteBuf body, final int length) throws Exception {
            packets++;
            if (this.compressed) {
                final int size = varInt(body);
                if (size != 0) { // only the number of the packet, what bots react to is never this big
                    final byte[] raw = new byte[body.readableBytes()], start = new byte[5];
                    body.readBytes(raw);
                    this.inflater.reset();
                    this.inflater.setInput(raw);
                    this.inflater.inflate(start);
                    body = Unpooled.wrappedBuffer(start);
                }
            }
            final int id = varInt(body);
            if (this.state == PLAY_STATE) {
                byType[id]++;
                bytesByType[id] += length;
                this.play(PLAY.get(id), body);
            } else if (this.state == CONFIG_STATE) {
                this.config(CONFIG.get(id), body);
            } else {
                this.login(LOGIN.get(id), body);
            }
        }

        void login(final String type, final ByteBuf body) throws Exception {
            switch (type) {
                case "login_compression" -> this.compressed = true; // up to 26.3, before login_finished
                case "login_finished" -> {
                    this.send(packet("login/login_acknowledged"));
                    this.compressed = true;
                    this.state = CONFIG_STATE;
                    final ByteBuf info = packet("configuration/client_information");
                    string(info, "en_us");
                    info.writeByte(this.view);
                    varInt(info, 0);
                    info.writeBoolean(true).writeByte(127);
                    varInt(info, 1);
                    info.writeBoolean(false).writeBoolean(true);
                    varInt(info, 0);
                    this.send(info);
                }
                case "login_disconnect", "hello" -> throw new IllegalStateException("refused: " + type + " " + body.toString(StandardCharsets.UTF_8));
                default -> { }
            }
        }

        void config(final String type, final ByteBuf body) throws Exception {
            switch (type) {
                case "select_known_packs" -> {
                    final ByteBuf packs = packet("configuration/select_known_packs");
                    varInt(packs, 0);
                    this.send(packs);
                }
                case "keep_alive" -> this.send(packet("configuration/keep_alive").writeLong(body.readLong()));
                case "finish_configuration" -> {
                    this.send(packet("configuration/finish_configuration"));
                    this.state = PLAY_STATE;
                }
                case "disconnect" -> throw new IllegalStateException("kicked: " + body.toString(StandardCharsets.UTF_8));
                default -> { }
            }
        }

        void play(final String type, final ByteBuf body) throws Exception {
            switch (type) {
                case "keep_alive" -> this.send(packet("play/keep_alive").writeLong(body.readLong()));
                case "chunk_batch_finished" -> this.send(packet("play/chunk_batch_received").writeFloat(20F));
                case "player_position" -> {
                    final int id = varInt(body);
                    this.homeX = body.readDouble();
                    this.y = body.readDouble();
                    this.homeZ = body.readDouble();
                    final ByteBuf accept = packet("play/accept_teleportation");
                    varInt(accept, id);
                    accept.writeDouble(this.homeX).writeDouble(this.y).writeDouble(this.homeZ).writeFloat(0F).writeFloat(0F);
                    this.send(accept);
                    this.age = 0;
                    if (!this.placed) {
                        this.placed = true;
                        playing++;
                        this.send(packet("play/player_loaded"));
                    }
                }
                case "pong_response" -> {
                    if (pingCount < pings.length) pings[pingCount++] = System.nanoTime() - body.readLong();
                }
                case "disconnect" -> throw new IllegalStateException("kicked: " + body.toString(StandardCharsets.UTF_8));
                default -> { }
            }
        }

        void tick() throws Exception {
            if (!this.placed) return;
            if (still) {
                this.age++;
                this.send(packet("play/client_tick_end"));
                this.ping();
                return;
            }
            final double angle = this.age++ * 0.05, radius = Math.min(3.0, this.age * 0.05);
            final ByteBuf move = packet("play/move_player_pos_rot");
            move.writeDouble(this.homeX + Math.sin(angle) * radius).writeDouble(this.y).writeDouble(this.homeZ + Math.cos(angle) * radius);
            move.writeFloat((float) (this.age * 3 % 360)).writeFloat(0F).writeByte(1);
            this.send(move);
            this.send(packet("play/client_tick_end"));
            this.ping();
        }

        void ping() throws Exception {
            if ((this.age + this.index) % 10 == 0) this.send(packet("play/ping_request").writeLong(System.nanoTime()));
        }
    }

    static void reset() {
        packets = bytes = reads = 0;
        pingCount = 0;
        Arrays.fill(byType, 0);
        Arrays.fill(bytesByType, 0);
    }

    static void report() {
        final long[] sorted = Arrays.copyOf(pings, pingCount);
        Arrays.sort(sorted);
        final StringBuilder types = new StringBuilder();
        for (int i = 0; i < byType.length; i++) {
            if (byType[i] > 0) types.append(types.isEmpty() ? "" : ",").append("\"").append(PLAY.get(i)).append("\":[").append(byType[i]).append(",").append(bytesByType[i]).append("]");
        }
        STDOUT.println("{\"playing\":" + playing + ",\"lost\":" + lost + ",\"packets\":" + packets + ",\"bytes\":" + bytes + ",\"reads\":" + reads
            + ",\"ping_p50_us\":" + at(sorted, 0.50) + ",\"ping_p99_us\":" + at(sorted, 0.99) + ",\"types\":{" + types + "}}");
        STDOUT.flush();
    }

    static long at(final long[] sorted, final double part) {
        return sorted.length == 0 ? -1 : sorted[(int) (part * (sorted.length - 1))] / 1000;
    }

    public static void main(final String[] args) throws Exception {
        SharedConstants.tryDetectVersion();
        net.minecraft.server.Bootstrap.bootStrap(); // takes System.out for the log
        final int port = Integer.parseInt(args[0]), count = Integer.parseInt(args[1]), view = Integer.parseInt(args[2]), pause = Integer.parseInt(args[3]);
        still = Boolean.parseBoolean(args[4].toLowerCase());
        names(net.minecraft.network.protocol.handshake.HandshakeProtocols.SERVERBOUND_TEMPLATE.details(), "handshake/", null);
        names(LoginProtocols.SERVERBOUND_TEMPLATE.details(), "login/", null);
        names(LoginProtocols.CLIENTBOUND_TEMPLATE.details(), "", LOGIN);
        names(ConfigurationProtocols.SERVERBOUND_TEMPLATE.details(), "configuration/", null);
        names(ConfigurationProtocols.CLIENTBOUND_TEMPLATE.details(), "", CONFIG);
        names(GameProtocols.SERVERBOUND_TEMPLATE.details(), "play/", null);
        names(GameProtocols.CLIENTBOUND_TEMPLATE.details(), "", PLAY);

        final ConcurrentLinkedQueue<String> commands = new ConcurrentLinkedQueue<>();
        final Selector selector = Selector.open();
        final Thread console = new Thread(() -> {
            try (BufferedReader reader = new BufferedReader(new InputStreamReader(System.in))) {
                for (String line; (line = reader.readLine()) != null; ) commands.add(line.trim());
            } catch (final java.io.IOException ignored) {
            }
            commands.add("quit");
        });
        console.setDaemon(true);
        console.start();

        final List<Bot> bots = new ArrayList<>();
        final ByteBuffer shared = ByteBuffer.allocateDirect(1 << 18);
        long nextTick = System.nanoTime(), nextJoin = nextTick;
        int joined = 0;
        while (true) {
            final long now = System.nanoTime();
            if (joined < count && now >= nextJoin) {
                final Bot bot = new Bot(port, joined++, view);
                bot.socket.register(selector, SelectionKey.OP_READ, bot);
                bots.add(bot);
                nextJoin = now + pause * 1_000_000L;
            }
            if (now >= nextTick) {
                nextTick = Math.max(nextTick + 50_000_000L, now - 200_000_000L);
                for (final Bot bot : List.copyOf(bots)) run(bots, bot, bot::tick);
            }
            for (String command; (command = commands.poll()) != null; ) {
                switch (command) {
                    case "reset" -> reset();
                    case "report" -> report();
                    case "stall" -> bots.forEach(bot -> bot.socket.keyFor(selector).interestOps(0));
                    case "quit" -> System.exit(0);
                    default -> { }
                }
            }
            selector.select(Math.max(1, (nextTick - System.nanoTime()) / 1_000_000L));
            for (final SelectionKey key : selector.selectedKeys()) {
                final Bot bot = (Bot) key.attachment();
                if (key.isValid() && key.isReadable()) run(bots, bot, () -> bot.read(shared));
            }
            selector.selectedKeys().clear();
        }
    }

    interface Action {
        void run() throws Exception;
    }

    static void run(final List<Bot> bots, final Bot bot, final Action action) {
        try {
            action.run();
        } catch (final Exception e) {
            STDERR.println(bot.name + " lost: " + e);
            if (bot.placed) playing--;
            lost++;
            bots.remove(bot);
            try {
                bot.socket.close();
            } catch (final java.io.IOException ignored) {
            }
        }
    }
}
