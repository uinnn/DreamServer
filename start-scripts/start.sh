#!/usr/bin/env sh
# DreamServer start script with tuned JVM flags.
# Usage: ./start.sh            (defaults below)
#        MEMORY=8G GC=zgc ./start.sh
# MEMORY : heap size, used for both -Xms and -Xmx (default 4G)
# GC     : g1 (default, best for heaps up to ~16G) or zgc (large heaps, lowest pauses)
# JAR    : server jar (default dreamserver.jar)

MEMORY="${MEMORY:-4G}"
GC="${GC:-g1}"
JAR="${JAR:-dreamserver.jar}"

# Compact object headers (JDK 25+) shrink every object header from 12 to 8 bytes: less heap, better cache use.
COMMON="-Xms$MEMORY -Xmx$MEMORY -XX:+AlwaysPreTouch -XX:+DisableExplicitGC -XX:+PerfDisableSharedMem -XX:+UseCompactObjectHeaders -XX:+UseStringDeduplication"

if [ "$GC" = "zgc" ]; then
  GC_FLAGS="-XX:+UseZGC"
else
  # Aikar's G1 flags, with the large-heap variant above 12G.
  MEM_GB=$(echo "$MEMORY" | sed -E 's/[gG]$//; s/[mM]$/\/1024/' | awk '{ printf "%d", $0 + 0 }')
  if [ "${MEM_GB:-0}" -gt 12 ]; then
    SIZING="-XX:G1NewSizePercent=40 -XX:G1MaxNewSizePercent=50 -XX:G1HeapRegionSize=16M -XX:G1ReservePercent=15 -XX:InitiatingHeapOccupancyPercent=20"
  else
    SIZING="-XX:G1NewSizePercent=30 -XX:G1MaxNewSizePercent=40 -XX:G1HeapRegionSize=8M -XX:G1ReservePercent=20 -XX:InitiatingHeapOccupancyPercent=15"
  fi
  GC_FLAGS="-XX:+UseG1GC -XX:+ParallelRefProcEnabled -XX:MaxGCPauseMillis=200 -XX:+UnlockExperimentalVMOptions $SIZING -XX:G1HeapWastePercent=5 -XX:G1MixedGCCountTarget=4 -XX:G1MixedGCLiveThresholdPercent=90 -XX:G1RSetUpdatingPauseTimePercent=5 -XX:SurvivorRatio=32 -XX:MaxTenuringThreshold=1"
fi

# shellcheck disable=SC2086
exec java $COMMON $GC_FLAGS -Ddreamserver.flags=tuned -jar "$JAR" --nogui "$@"
