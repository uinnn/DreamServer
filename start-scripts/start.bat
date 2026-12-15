@echo off
rem DreamServer start script with tuned JVM flags.
rem Usage: start.bat                (defaults below)
rem        set MEMORY=8G & set GC=zgc & start.bat
rem MEMORY : heap size in G, used for both -Xms and -Xmx (default 4G)
rem GC     : g1 (default, best for heaps up to ~16G) or zgc (large heaps, lowest pauses)
rem JAR    : server jar (default dreamserver.jar)
setlocal
if "%MEMORY%"=="" set MEMORY=4G
if "%GC%"=="" set GC=g1
if "%JAR%"=="" set JAR=dreamserver.jar

rem Compact object headers (JDK 25+) shrink every object header from 12 to 8 bytes: less heap, better cache use.
set COMMON=-Xms%MEMORY% -Xmx%MEMORY% -XX:+AlwaysPreTouch -XX:+DisableExplicitGC -XX:+PerfDisableSharedMem -XX:+UseCompactObjectHeaders -XX:+UseStringDeduplication

if /I "%GC%"=="zgc" (
  set GC_FLAGS=-XX:+UseZGC
  goto run
)

rem Aikar's G1 flags, with the large-heap variant above 12G.
set MEM_GB=%MEMORY:G=%
set MEM_GB=%MEM_GB:g=%
set SIZING=-XX:G1NewSizePercent=30 -XX:G1MaxNewSizePercent=40 -XX:G1HeapRegionSize=8M -XX:G1ReservePercent=20 -XX:InitiatingHeapOccupancyPercent=15
if %MEM_GB% GTR 12 set SIZING=-XX:G1NewSizePercent=40 -XX:G1MaxNewSizePercent=50 -XX:G1HeapRegionSize=16M -XX:G1ReservePercent=15 -XX:InitiatingHeapOccupancyPercent=20
set GC_FLAGS=-XX:+UseG1GC -XX:+ParallelRefProcEnabled -XX:MaxGCPauseMillis=200 -XX:+UnlockExperimentalVMOptions %SIZING% -XX:G1HeapWastePercent=5 -XX:G1MixedGCCountTarget=4 -XX:G1MixedGCLiveThresholdPercent=90 -XX:G1RSetUpdatingPauseTimePercent=5 -XX:SurvivorRatio=32 -XX:MaxTenuringThreshold=1

:run
java %COMMON% %GC_FLAGS% -Ddreamserver.flags=tuned -jar "%JAR%" --nogui %*
endlocal
