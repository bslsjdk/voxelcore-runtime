package dev.voxelcore.harness;

import java.io.PrintWriter;
import java.lang.reflect.Constructor;
import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Properties;

/**
 * Server-side streaming load generator for VoxelCore benchmarks.
 *
 * <p>Because the agent runs inside the server JVM, a benchmark can push the
 * world forward without a headless Minecraft client. This harness drives the
 * vanilla chunk ticket API from the server thread: it walks a square spiral in
 * chunk coordinates and slides a window of forced tickets along it, which is
 * the same chunk generation and loading pressure a player running across new
 * terrain creates.</p>
 *
 * <p>Everything is reached through reflection over public vanilla API, so the
 * harness never links against game classes at compile time and stays valid
 * across 26.3 patch builds.</p>
 */
public final class ChunkRunner {
    private static final String PREFIX = "[VoxelCore][runner] ";

    private static boolean enabled;
    private static boolean started;
    private static boolean broken;
    private static boolean finished;

    private static int radius = 8;
    private static int step = 8;
    private static int keep = 12;
    private static int moveIntervalTicks = 20;
    private static int telemetryIntervalTicks = 100;
    private static int holdTicks = 0;
    private static int readyTarget = 0;
    private static int movesTarget = 0;
    private static int batchSize = 0;
    private static int batchTimeoutTicks = 1200;
    private static boolean batchStarted;
    private static long batchStartNanos;
    private static long batchDone;
    private static final List<long[]> batchPending = new ArrayList<>();
    private static final List<Long> batchLatencyNanos = new ArrayList<>();

    private static Object ticketType;
    private static Method addTicket;
    private static Method removeTicket;
    private static Method getLoadedChunks;
    private static Method getPendingTasks;
    private static Method getTickTimes;
    private static Method getTickCount;
    private static Method getChunkNow;
    private static Constructor<?> chunkPosCtor;

    private static Object cache;
    private static final ArrayDeque<long[]> active = new ArrayDeque<>();
    private static final ArrayDeque<long[]> pending = new ArrayDeque<>();
    private static final List<Long> readyNanos = new ArrayList<>();
    private static long readyChunks;
    private static long startedNanos;
    private static long lastReadyCount;
    private static long preloadedChunks;
    private static long lastLoadedChunks;
    private static long readySamples;
    private static long loadedDeltaTotal;
    private static long loadedWindowsNanos;
    private static long ticks;
    private static long moves;
    private static int spiralX;
    private static int spiralZ;
    private static int spiralLeg = 1;
    private static int spiralLegDone;
    private static int spiralDir;
    private static int stepDx;
    private static int stepDz;
    private static PrintWriter log;
    private static final List<Long> tickNanos = new ArrayList<>();

    private ChunkRunner() {
    }

    public static void onServerTick(Object server) {
        if (broken || finished || server == null) {
            return;
        }
        try {
            if (!enabled) {
                enabled = Boolean.parseBoolean(
                        property("voxelcore.runner.enable", "false"));
                if (!enabled) {
                    return;
                }
                loadConfig();
                openLog();
                double blocksPerTick = step * 16.0 / moveIntervalTicks;
                System.out.println(PREFIX + "enabled radius=" + radius
                        + " step=" + step + " keep=" + keep
                        + " moveIntervalTicks=" + moveIntervalTicks
                        + String.format(Locale.ROOT, " blocksPerTick=%.2f", blocksPerTick));
            }
            if (!started) {
                started = initialize(server);
                if (!started) {
                    return;
                }
            }
            if (startedNanos == 0) {
                startedNanos = System.nanoTime();
            }
            ticks++;
            if (batchSize > 0) {
                runBatch();
                if (ticks % telemetryIntervalTicks == 0) {
                    report(server);
                }
                return;
            }
            if (ticks % moveIntervalTicks == 0) {
                advance();
            }
            pollReady();
            if (readyTarget > 0 && readyChunks >= readyTarget && !finished) {
                System.out.println(PREFIX + "target reached ready=" + readyChunks
                        + " ticks=" + ticks + " moves=" + moves);
                printSummary();
                finished = true;
                return;
            }
            if (movesTarget > 0 && moves >= movesTarget && !finished) {
                System.out.println(PREFIX + "workload complete moves=" + moves
                        + " ticks=" + ticks + " ready=" + readyChunks
                        + " preloaded=" + preloadedChunks);
                printSummary();
                finished = true;
                return;
            }
            if (ticks % telemetryIntervalTicks == 0) {
                report(server);
            }
            if (holdTicks > 0 && ticks >= holdTicks) {
                System.out.println(PREFIX + "hold complete ticks=" + ticks
                        + " moves=" + moves + " active=" + active.size());
                printSummary();
                finished = true;
            }
        } catch (Throwable failure) {
            broken = true;
            System.out.println(PREFIX + "disabled after failure: " + failure);
            if (Boolean.getBoolean("voxelcore.debug.runner")) {
                failure.printStackTrace(System.err);
            }
        }
    }

    private static String property(String key, String fallback) {
        String value = System.getProperty(key);
        if (value != null && !value.isBlank()) {
            return value;
        }
        Path file = Path.of("voxelcore", "runner.properties");
        if (Files.isRegularFile(file)) {
            try {
                Properties properties = new Properties();
                try (var in = Files.newInputStream(file)) {
                    properties.load(in);
                }
                String fromFile = properties.getProperty(
                        key.substring("voxelcore.runner.".length()));
                if (fromFile != null && !fromFile.isBlank()) {
                    return fromFile;
                }
            } catch (Exception ignored) {
                // A malformed config falls back to defaults.
            }
        }
        return fallback;
    }

    private static int intProperty(String key, int fallback) {
        try {
            return Integer.parseInt(property(key, Integer.toString(fallback)).trim());
        } catch (NumberFormatException failure) {
            return fallback;
        }
    }

    private static void loadConfig() {
        // Speed modes. "player" mirrors a creative sprint-flying player:
        // vanilla creative flight is ~0.545 blocks/tick and sprint-flying
        // doubles it to ~1.09 blocks/tick, i.e. one chunk (16 blocks) every
        // ~15 ticks. "turbo" is the stress setting that jumps 8 chunks every
        // 10 ticks, roughly 12.8 blocks/tick - about 12x a sprint-flying
        // player - and is only used to expose worst-case behaviour.
        String speed = property("voxelcore.runner.speed", "player");
        boolean playerSpeed = !"turbo".equalsIgnoreCase(speed);
        radius = intProperty("voxelcore.runner.radius", playerSpeed ? 4 : 8);
        step = Math.max(1, intProperty("voxelcore.runner.step", playerSpeed ? 1 : 8));
        keep = Math.max(1, intProperty("voxelcore.runner.keep", playerSpeed ? 8 : 12));
        moveIntervalTicks = Math.max(1, intProperty("voxelcore.runner.moveIntervalTicks",
                playerSpeed ? 15 : 10));
        telemetryIntervalTicks = Math.max(1,
                intProperty("voxelcore.runner.telemetryIntervalTicks", 100));
        holdTicks = intProperty("voxelcore.runner.holdTicks", 0);
        readyTarget = intProperty("voxelcore.runner.readyTarget", 0);
        movesTarget = intProperty("voxelcore.runner.movesTarget", 0);
        batchSize = intProperty("voxelcore.runner.batch", 0);
        batchTimeoutTicks = intProperty("voxelcore.runner.batchTimeoutTicks", 1200);
    }

    private static void openLog() {
        String target = System.getProperty("voxelcore.runner.log");
        if (target == null || target.isBlank()) {
            return;
        }
        try {
            Path file = Path.of(target).toAbsolutePath();
            if (file.getParent() != null) {
                Files.createDirectories(file.getParent());
            }
            log = new PrintWriter(Files.newBufferedWriter(file,
                    StandardCharsets.UTF_8, StandardOpenOption.CREATE,
                    StandardOpenOption.TRUNCATE_EXISTING), true);
        } catch (Exception failure) {
            System.out.println(PREFIX + "telemetry log unavailable: " + failure);
        }
    }

    private static boolean initialize(Object server) throws Exception {
        ClassLoader loader = server.getClass().getClassLoader();
        Class<?> ticketTypeClass = Class.forName(
                "net.minecraft.server.level.TicketType", false, loader);
        Field forced = ticketTypeClass.getField("FORCED");
        ticketType = forced.get(null);
        Class<?> chunkPosClass = Class.forName(
                "net.minecraft.world.level.ChunkPos", false, loader);
        chunkPosCtor = chunkPosClass.getConstructor(int.class, int.class);

        Object level = server.getClass().getMethod("overworld").invoke(server);
        if (level == null) {
            return false;
        }
        cache = level.getClass().getMethod("getChunkSource").invoke(level);
        if (cache == null) {
            return false;
        }
        Class<?> cacheClass = cache.getClass();
        addTicket = cacheClass.getMethod("addTicketWithRadius",
                ticketTypeClass, chunkPosClass, int.class);
        removeTicket = cacheClass.getMethod("removeTicketWithRadius",
                ticketTypeClass, chunkPosClass, int.class);
        getLoadedChunks = cacheClass.getMethod("getLoadedChunksCount");
        getPendingTasks = cacheClass.getMethod("getPendingTasksCount");
        getTickTimes = server.getClass().getMethod("getTickTimesNanos");
        getTickCount = server.getClass().getMethod("getTickCount");
        getChunkNow = cacheClass.getMethod("getChunkNow", int.class, int.class);
        System.out.println(PREFIX + "attached cache=" + cacheClass.getSimpleName());
        return true;
    }

    private static void advance() throws Exception {
        long[] chunk = nextSpiral();
        // The centre chunk is always already loaded: at radius 8 and step 1 the
        // previous tickets cover it, and even the next few centres are covered.
        // Probing the centre therefore reports a fake sub-millisecond "ready"
        // and hides whether generation keeps up. The probe is the chunk at the
        // leading edge of the ticket (centre + radius along the travel
        // direction): that is the chunk this move actually asks the generator
        // to produce.
        long probeX = chunk[0] + (long) stepDx * radius;
        long probeZ = chunk[1] + (long) stepDz * radius;
        boolean alreadyLoaded = getChunkNow.invoke(
                cache, (int) probeX, (int) probeZ) != null;
        addTicket.invoke(cache, ticketType,
                chunkPosCtor.newInstance((int) chunk[0], (int) chunk[1]), radius);
        active.addLast(chunk);
        if (alreadyLoaded) {
            preloadedChunks++;
        } else if (!isPending(probeX, probeZ)) {
            pending.addLast(new long[]{probeX, probeZ, System.nanoTime(), 0});
        }
        moves++;
        while (active.size() > keep) {
            long[] old = active.removeFirst();
            removeTicket.invoke(cache, ticketType,
                    chunkPosCtor.newInstance((int) old[0], (int) old[1]), radius);
            // Pending entries are frontier probes; they are tracked by their
            // own coordinates and do not need to be re-mapped when a ticket
            // behind the frontier is released.
        }
    }

    /**
     * Records when a ticket's centre chunk reaches FULL status.
     *
     * <p>Server tick time only covers work done on the main thread. Chunk
     * generation and loading run on worker threads, so tick percentiles alone
     * cannot tell whether a change made chunk loading faster. This polls the
     * vanilla {@code getChunkNow} (main thread only) for every ticket still in
     * flight and stores the wall-clock latency from ticket to FULL chunk.</p>
     */
    private static void pollReady() throws Exception {
        if (pending.isEmpty()) {
            return;
        }
        java.util.Iterator<long[]> it = pending.iterator();
        while (it.hasNext()) {
            long[] trace = it.next();
            Object chunk = getChunkNow.invoke(cache, (int) trace[0], (int) trace[1]);
            if (chunk != null) {
                readyNanos.add(System.nanoTime() - trace[2]);
                readyChunks++;
                readySamples++;
                it.remove();
            }
        }
    }

    /**
     * Batch mode: request a large block of never-generated chunks at once and
     * measure how long until every one of them is FULL.
     *
     * <p>Spiral mode advances on a fixed tick schedule, so the demand on the
     * chunk pipeline is capped by the schedule rather than by machine speed:
     * both an optimised and an unoptimised build finish the same number of
     * moves in the same wall time. Batch mode instead queues {@code batchSize}
     * chunks (radius 0 tickets) in one go and lets the server work flat out,
     * so the total time and the per-chunk completion latency show the real
     * effect of a change.</p>
     */
    private static void runBatch() throws Exception {
        if (!batchStarted) {
            batchStarted = true;
            batchStartNanos = System.nanoTime();
            dev.voxelcore.diagnostics.BatchMarker.emit("batch-start");
            // Pick an origin where none of the batch is already loaded. A
            // previous run of the same JVM (or a warm world) can leave chunks
            // behind, and a batch that hits loaded chunks reports a fake
            // sub-millisecond completion time.
            int originX = 256;
            int originZ = 256;
            int alreadyLoaded = 0;
            for (int attempt = 0; attempt < 64; attempt++) {
                alreadyLoaded = 0;
                for (int i = 0; i < batchSize; i++) {
                    int cx = originX + i % 64;
                    int cz = originZ + i / 64;
                    if (getChunkNow.invoke(cache, cx, cz) != null) {
                        alreadyLoaded++;
                    }
                }
                if (alreadyLoaded == 0) {
                    break;
                }
                originX += 64;
            }
            for (int i = 0; i < batchSize; i++) {
                int cx = originX + i % 64;
                int cz = originZ + i / 64;
                addTicket.invoke(cache, ticketType,
                        chunkPosCtor.newInstance(cx, cz), 0);
                batchPending.add(new long[]{cx, cz});
            }
            System.out.println(PREFIX + "batch queued=" + batchSize
                    + " origin=" + originX + "," + originZ
                    + " shape=64-wide strip radius=0 preloadedAtStart="
                    + alreadyLoaded);
        }
        java.util.Iterator<long[]> it = batchPending.iterator();
        while (it.hasNext()) {
            long[] pos = it.next();
            if (getChunkNow.invoke(cache, (int) pos[0], (int) pos[1]) != null) {
                batchLatencyNanos.add(System.nanoTime() - batchStartNanos);
                batchDone++;
                it.remove();
            }
        }
        if (batchPending.isEmpty() || ticks >= batchTimeoutTicks) {
            double wall = (System.nanoTime() - batchStartNanos) / 1e9;
            dev.voxelcore.diagnostics.BatchMarker.emit("batch-end");
            List<Long> lat = new ArrayList<>(batchLatencyNanos);
            java.util.Collections.sort(lat);
            double latP50 = lat.isEmpty() ? 0 : percentile(lat, 50) / 1e6;
            double latP95 = lat.isEmpty() ? 0 : percentile(lat, 95) / 1e6;
            String line = String.format(Locale.ROOT,
                    PREFIX + "VOXELCORE_BATCH_SUMMARY queued=%d done=%d "
                            + "timedOut=%s wallSeconds=%.2f chunksPerSec=%.1f "
                            + "latencyP50ms=%.1f latencyP95ms=%.1f ticks=%d cpus=%d",
                    batchSize, batchDone, batchPending.isEmpty() ? "false" : "true",
                    wall, wall == 0 ? 0 : batchDone / wall,
                    latP50, latP95, ticks,
                    Runtime.getRuntime().availableProcessors());
            System.out.println(line);
            if (log != null) {
                log.println(line);
                log.flush();
            }
            // Snapshot the profile right here, while the JVM is still fully
            // alive: dumping from a shutdown hook races with JFR's own
            // shutdown and intermittently produced empty profiles.
            dev.voxelcore.bootstrap.VoxelCoreAgent.dumpProfile();
            finished = true;
        }
    }

    private static boolean isPending(long x, long z) {
        for (long[] trace : pending) {
            if (trace[0] == x && trace[1] == z) {
                return true;
            }
        }
        return false;
    }

    /** Square spiral in chunk space: new terrain every step, no repeats. */
    private static long[] nextSpiral() {
        long cx = spiralX;
        long cz = spiralZ;
        stepDx = 0;
        stepDz = 0;
        switch (spiralDir) {
            case 0 -> { spiralX += step; stepDx = step; }
            case 1 -> { spiralZ += step; stepDz = step; }
            case 2 -> { spiralX -= step; stepDx = -step; }
            default -> { spiralZ -= step; stepDz = -step; }
        }
        spiralLegDone++;
        if (spiralLegDone >= spiralLeg) {
            spiralLegDone = 0;
            spiralDir = (spiralDir + 1) & 3;
            if (spiralDir == 0 || spiralDir == 2) {
                spiralLeg++;
            }
        }
        return new long[]{cx, cz};
    }

    private static void printSummary() {
        // Every termination path funnels through here, so this is the one spot
        // where the profile is snapshotted while the JVM is still alive. Doing
        // it from a shutdown hook raced with JFR shutdown and sometimes wrote
        // nothing at all.
        dev.voxelcore.bootstrap.VoxelCoreAgent.dumpProfile();
        if (tickNanos.isEmpty()) {
            return;
        }
        List<Long> sorted = new ArrayList<>(tickNanos);
        java.util.Collections.sort(sorted);
        double p50 = percentile(sorted, 50) / 1e6;
        double p95 = percentile(sorted, 95) / 1e6;
        double p99 = percentile(sorted, 99) / 1e6;
        double max = sorted.get(sorted.size() - 1) / 1e6;
        List<Long> ready = new ArrayList<>(readyNanos);
        java.util.Collections.sort(ready);
        double readyP50 = ready.isEmpty() ? 0 : percentile(ready, 50) / 1e6;
        double readyP95 = ready.isEmpty() ? 0 : percentile(ready, 95) / 1e6;
        double wall = startedNanos == 0 ? 0 : (System.nanoTime() - startedNanos) / 1e9;
        long loadedNow = 0;
        try {
            loadedNow = ((Integer) getLoadedChunks.invoke(cache)).longValue();
        } catch (Exception ignored) {
            // Summary stays usable even if the counter is unavailable.
        }
        // Loaded-chunk count is not monotonic: releasing a ticket unloads its
        // chunks. Sum only the positive telemetry windows so the throughput
        // number reflects loads, not the net difference of two snapshots.
        double loadedPerSec = loadedWindowsNanos == 0 ? 0
                : loadedDeltaTotal / (loadedWindowsNanos / 1e9);
        String line = String.format(Locale.ROOT,
                PREFIX + "VOXELCORE_RUNNER_SUMMARY ticks=%d moves=%d samples=%d "
                        + "p50=%.2f p95=%.2f p99=%.2f max=%.2f "
                        + "chunksReady=%d preloaded=%d readySamples=%d "
                        + "readyP50ms=%.1f readyP95ms=%.1f loadedChunks=%d "
                        + "loadedPerSec=%.2f wallSeconds=%.1f",
                ticks, moves, sorted.size(), p50, p95, p99, max,
                readyChunks, preloadedChunks, readySamples,
                readyP50, readyP95, loadedNow, loadedPerSec, wall);
        System.out.println(line);
        if (log != null) {
            log.println(line);
            log.flush();
        }
    }

    private static double percentile(List<Long> sorted, int percent) {
        int index = (int) Math.ceil(sorted.size() * percent / 100.0) - 1;
        index = Math.max(0, Math.min(index, sorted.size() - 1));
        return sorted.get(index);
    }

    private static void report(Object server) throws Exception {
        long[] times = (long[]) getTickTimes.invoke(server);
        // The tick-time ring is a rolling window of recent ticks; every entry
        // is a completed tick duration. Take the non-zero entries as the sample
        // set instead of trying to index the ring by tickCount, which is not
        // guaranteed to advance in lockstep with the ring position.
        for (long value : times) {
            if (value > 0) {
                tickNanos.add(value);
            }
        }
        long max = 0;
        long sum = 0;
        int count = 0;
        for (long t : times) {
            if (t <= 0) {
                continue;
            }
            sum += t;
            count++;
            if (t > max) {
                max = t;
            }
        }
        double avgMs = count == 0 ? 0 : (sum / (double) count) / 1e6;
        double maxMs = max / 1e6;
        int chunks = (Integer) getLoadedChunks.invoke(cache);
        int pending = (Integer) getPendingTasks.invoke(cache);
        Runtime rt = Runtime.getRuntime();
        long usedMb = (rt.totalMemory() - rt.freeMemory()) / (1024 * 1024);
        long maxMb = rt.maxMemory() / (1024 * 1024);
        long readyDelta = readyChunks - lastReadyCount;
        lastReadyCount = readyChunks;
        long loadedDelta = chunks - lastLoadedChunks;
        lastLoadedChunks = chunks;
        if (loadedDelta > 0) {
            loadedDeltaTotal += loadedDelta;
            loadedWindowsNanos += telemetryIntervalTicks * 50_000_000L;
        }
        double readyPerSec = readyDelta / (telemetryIntervalTicks / 20.0);
        double loadedPerSec = loadedDelta / (telemetryIntervalTicks / 20.0);
        String line = String.format(Locale.ROOT,
                "ticks=%d moves=%d chunks=%d pending=%d avgTickMs=%.2f "
                        + "maxTickMs=%.2f usedMb=%d maxMb=%d ready=%d "
                        + "readyPerSec=%.2f loadedPerSec=%.2f preloaded=%d",
                ticks, moves, chunks, pending, avgMs, maxMs, usedMb, maxMb,
                readyChunks, readyPerSec, loadedPerSec, preloadedChunks);
        System.out.println(PREFIX + line);
        if (log != null) {
            log.println(line);
            log.flush();
        }
    }
}
