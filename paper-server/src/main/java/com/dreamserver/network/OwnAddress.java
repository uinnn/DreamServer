package com.dreamserver.network;

import java.net.Inet4Address;
import java.net.InetAddress;
import java.net.NetworkInterface;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.time.Duration;
import java.util.Collections;
import java.util.List;
import java.util.regex.Pattern;
import org.jspecify.annotations.Nullable;

/**
 * The numeric address this server is reached at from the internet. Players may come through a proxy, so what they typed says
 * nothing about it. Hosting panels tell it (SERVER_IP), a machine of its own has it on a network card; behind NAT or in a
 * container only somebody outside can tell, so then a public service that answers with the caller's address is asked.
 */
public final class OwnAddress {

    private static final Pattern IPV4 = Pattern.compile("(?:(?:25[0-5]|2[0-4]\\d|1?\\d?\\d)(?:\\.(?!$)|$)){4}");
    private static final List<String> SERVICES = List.of("https://checkip.amazonaws.com", "https://api.ipify.org");

    private static volatile @Nullable String address;

    private OwnAddress() {
    }

    /** Null until it is known. */
    public static @Nullable String get() {
        return address;
    }

    /** Looks for it in the background when this machine does not know it. */
    public static void find() {
        if (address != null) return;
        final String local = local(System.getenv("SERVER_IP"));
        if (local != null) {
            address = local;
            return;
        }
        Thread.ofPlatform().name("DreamProfiler-address").daemon(true).start(() -> {
            try (HttpClient client = HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(5)).build()) {
                for (final String service : SERVICES) {
                    try {
                        final String answer = client.send(HttpRequest.newBuilder(URI.create(service)).timeout(Duration.ofSeconds(5)).build(), HttpResponse.BodyHandlers.ofString()).body().trim();
                        if (isPublic(answer)) {
                            address = answer;
                            return;
                        }
                    } catch (final java.io.IOException ignored) { // the next one
                    }
                }
            } catch (final InterruptedException ignored) {
            }
        });
    }

    private static @Nullable String local(final @Nullable String panel) {
        if (isPublic(panel)) return panel;
        try {
            for (final NetworkInterface card : Collections.list(NetworkInterface.getNetworkInterfaces())) {
                for (final InetAddress found : Collections.list(card.getInetAddresses())) {
                    if (found instanceof Inet4Address && isPublic(found.getHostAddress())) return found.getHostAddress();
                }
            }
        } catch (final java.net.SocketException ignored) {
        }
        return null;
    }

    /** A numeric IPv4 address others can reach: not of this machine, a local network, a container or a provider's NAT. */
    public static boolean isPublic(final @Nullable String text) {
        if (text == null || !IPV4.matcher(text).matches()) return false;
        final String[] parts = text.split("\\.");
        final int a = Integer.parseInt(parts[0]), b = Integer.parseInt(parts[1]);
        return !(a == 0 || a == 10 || a == 127 || a >= 224 || (a == 100 && b >= 64 && b < 128) || (a == 169 && b == 254)
            || (a == 172 && b >= 16 && b < 32) || (a == 192 && b == 168) || (a == 198 && (b == 18 || b == 19)));
    }
}
