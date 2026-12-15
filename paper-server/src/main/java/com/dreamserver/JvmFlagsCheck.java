package com.dreamserver;

import java.lang.management.GarbageCollectorMXBean;
import java.lang.management.ManagementFactory;
import java.util.ArrayList;
import java.util.List;
import org.slf4j.Logger;

/**
 * Warns at boot when the JVM is started without the flags recommended for DreamServer
 * (see start-scripts/). Disable with -Ddreamserver.skipFlagsCheck=true.
 */
public final class JvmFlagsCheck {

    private static final long MIN_RECOMMENDED_HEAP = 2L * 1024 * 1024 * 1024;

    private JvmFlagsCheck() {
    }

    public static void run(final Logger logger) {
        if (Boolean.getBoolean("dreamserver.skipFlagsCheck")) {
            return;
        }
        final List<String> args = ManagementFactory.getRuntimeMXBean().getInputArguments();
        final List<String> problems = new ArrayList<>();

        boolean g1 = false;
        boolean zgc = false;
        for (final GarbageCollectorMXBean gc : ManagementFactory.getGarbageCollectorMXBeans()) {
            g1 |= gc.getName().startsWith("G1");
            zgc |= gc.getName().startsWith("ZGC");
        }
        if (!g1 && !zgc) {
            problems.add("garbage collector is neither G1 nor ZGC; use -XX:+UseG1GC or -XX:+UseZGC");
        }

        final String xms = value(args, "-Xms");
        final String xmx = value(args, "-Xmx");
        if (xmx == null) {
            problems.add("no -Xmx set; the JVM picks a heap from system memory");
        } else if (!xmx.equals(xms)) {
            problems.add("-Xms (" + xms + ") differs from -Xmx (" + xmx + "); set both to the same value to avoid heap resizing");
        }
        if (Runtime.getRuntime().maxMemory() < MIN_RECOMMENDED_HEAP) {
            problems.add("max heap is below 2G");
        }
        if (g1 && !args.contains("-XX:+ParallelRefProcEnabled")) {
            problems.add("G1 is not tuned (missing Aikar's flags)");
        }
        if (Runtime.version().feature() >= 25 && !args.contains("-XX:+UseCompactObjectHeaders")) {
            problems.add("-XX:+UseCompactObjectHeaders is off; it saves heap on Java 25+");
        }

        if (problems.isEmpty()) {
            logger.info("JVM flags look good ({}).", zgc ? "ZGC" : "G1");
            return;
        }
        logger.warn("*************************************************************");
        logger.warn("DreamServer is running without its recommended JVM flags:");
        for (final String problem : problems) {
            logger.warn(" - {}", problem);
        }
        logger.warn("Use start.sh / start.bat from start-scripts/ for tuned flags.");
        logger.warn("Silence this with -Ddreamserver.skipFlagsCheck=true");
        logger.warn("*************************************************************");
    }

    private static String value(final List<String> args, final String prefix) {
        String found = null;
        for (final String arg : args) {
            if (arg.startsWith(prefix)) {
                found = arg.substring(prefix.length());
            }
        }
        return found;
    }
}
