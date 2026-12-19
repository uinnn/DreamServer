package io.papermc.paper;

import java.util.List;
import joptsimple.OptionSet;
import net.minecraft.SharedConstants;
import net.minecraft.server.Main;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

public final class PaperBootstrap {
    private static final Logger LOGGER = LoggerFactory.getLogger("bootstrap");

    private PaperBootstrap() {
    }

    public static void boot(final OptionSet options) {
        SharedConstants.tryDetectVersion();
        // Paper start - Perf: Skip data fixer schema sanity check
        // This is a startup sanity check for entity and block entity types and forces Vanilla datafixer building
        SharedConstants.CHECK_DATA_FIXER_SCHEMA = Boolean.getBoolean("paper.updatingMinecraft");
        // Paper end - Perf: Skip data fixer schema sanity check

        getStartupVersionMessages().forEach(LOGGER::info);
        com.dreamserver.JvmFlagsCheck.run(LOGGER); // DreamServer - warn about untuned JVM flags
        // DreamServer start - load dream.yml
        try {
            com.dreamserver.config.DreamConfig.load();
        } catch (final IllegalStateException ex) { // never start with other settings than the owner's: the worlds could be converted
            LOGGER.error("The server did not start, to protect your worlds and settings. {}", ex.getMessage());
            LOGGER.error("Usually it is a line with the wrong spaces at its start, or a missing space after ':'. Fix it and start again.");
            System.exit(1);
        }
        // DreamServer end
        com.dreamserver.profiler.ProfilerWeb.start(); // DreamServer - profiler viewer

        Main.main(options);
    }

    private static List<String> getStartupVersionMessages() {
        final String javaSpecVersion = System.getProperty("java.specification.version");
        final String javaVmName = System.getProperty("java.vm.name");
        final String javaVmVersion = System.getProperty("java.vm.version");
        final String javaVendor = System.getProperty("java.vendor");
        final String javaVendorVersion = System.getProperty("java.vendor.version");
        final String osName = System.getProperty("os.name");
        final String osVersion = System.getProperty("os.version");
        final String osArch = System.getProperty("os.arch");

        final ServerBuildInfo bi = ServerBuildInfo.buildInfo();
        return List.of(
            String.format(
                "Running Java %s (%s %s; %s %s) on %s %s (%s)",
                javaSpecVersion,
                javaVmName,
                javaVmVersion,
                javaVendor,
                javaVendorVersion,
                osName,
                osVersion,
                osArch
            ),
            String.format(
                "Loading %s %s for Minecraft %s",
                bi.brandName(),
                bi.asString(ServerBuildInfo.StringRepresentation.VERSION_FULL),
                bi.minecraftVersionId()
            )
        );
    }
}
