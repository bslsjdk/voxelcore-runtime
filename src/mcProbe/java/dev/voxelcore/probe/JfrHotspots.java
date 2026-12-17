package dev.voxelcore.probe;

import jdk.jfr.consumer.RecordedEvent;
import jdk.jfr.consumer.RecordedFrame;
import jdk.jfr.consumer.RecordedStackTrace;
import jdk.jfr.consumer.RecordedThread;
import jdk.jfr.consumer.RecordingFile;

import java.nio.file.Path;
import java.time.Instant;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * Prints the hottest Java methods, the per-thread split, the chunk-generation
 * stage split and the lock/CPU picture from a JFR profile.
 *
 * <p>Sampling is the only evidence for which paths are worth touching, so the
 * profile has to be readable from the build log rather than hidden inside an
 * artifact. This sums {@code jdk.ExecutionSample} events by top frame, by the
 * first frame that belongs to the game, by thread and by chunk-generation
 * stage (terrain, surface, carvers, features, light, ...). When the profile
 * carries {@code voxelcore.Marker} events from the batch harness, the stage
 * report is restricted to the batch window so startup noise does not dilute
 * the shares.</p>
 */
public final class JfrHotspots {
    private static final String GAME_PACKAGE = "net.minecraft.";
    private static final String MARKER_EVENT = "voxelcore.Marker";

    /** Ordered by specificity: first matching frame in the stack wins. */
    private static final String[][] STAGE_RULES = {
            {"serialization", "SerializableChunkData", "ChunkSerializer", "RegionFile", "ChunkStorage", "RegionFileStorage", "ChunkDataSerializer"},
            {"structures", "ChunkStatusTasks.generateStructureStarts", "ChunkStatusTasks.generateStructureReferences", "ChunkStatusTasks.createStructures", "ChunkStatusTasks.tryGenerateStructure", "ChunkStatusTasks.fetchReferences", "ChunkStatusTasks.createReferences", "StructureStart", "StructureCheck", "JigsawPlacement", "StructureTemplate", "StructurePoolElement"},
            {"biomes", "ChunkStatusTasks.generateBiomes", "ChunkStatusTasks.createBiomes", "ChunkStatusTasks.doCreateBiomes", "BiomeManager", "MultiNoiseBiomeSource", "Climate"},
            // 26.3 has no separate SURFACE / CARVERS chunk status: surface rules
            // and carvers run inside the terrain step, so their frames have to
            // be checked before the generic terrain rule or they never win.
            {"surface", "ChunkStatusTasks.buildSurface", "SurfaceSystem", "SurfaceRules", "NoiseBasedChunkGenerator.buildSurface"},
            {"carvers", "ChunkStatusTasks.generateCarvers", "ChunkStatusTasks.applyCarvingMask", "CarvingContext", "CaveWorldCarver", "CanyonWorldCarver", "WorldCarver"},
            {"terrain", "NoiseBasedChunkGenerator.buildTerrain", "NoiseBasedChunkGenerator.doFill", "NoiseChunk", "DensityFunctions", "DensityFunction", "Aquifer", "NoiseRouter", "Blender", "ChunkNoiseSampler"},
            {"features", "ChunkStatusTasks.generateFeatures", "ChunkGenerator.applyBiomeDecoration", "PlacementModifier", "FeaturePlacementContext", "Feature.", "OreConfiguration", "TreeFeature"},
            {"light", "ChunkStatusTasks.initializeLight", "ChunkStatusTasks.light", "LightEngine", "SkyLightEngine", "BlockLightEngine", "LayerLightEngine", "ChunkSkyLightSources"},
            {"spawn", "ChunkStatusTasks.generateSpawn", "NaturalSpawner"},
            {"heightmap", "Heightmap", "ChunkStatusTasks.full"},
            // Lowest priority: the generation scheduler frames appear in the
            // outer loop of almost every stack, so they only win when no real
            // generation stage was found.
            {"scheduling", "ChunkGenerationTask", "GenerationChunkHolder",
                    "ChunkMap.acquireGeneration", "ChunkMap.schedule",
                    "ChunkHolder", "ChunkTaskDispatcher", "ChunkQueue",
                    "ChunkMap.generation", "ChunkGenerationTask$ChunkGenerationTask",
                    "ServerChunkCache", "ChunkMap.tick"},
    };

    private JfrHotspots() {
    }

    /**
     * Which chunk generator produced the chunks inside the batch window.
     *
     * <p>A leftover world directory keeps its old level.dat generator, so a
     * level-type change silently does nothing. Counting generator frames in
     * the measured window is the only proof of what actually generated.
     */
    public static String windowGenerator(Path profile) throws Exception {
        Instant windowStart = null;
        Instant windowEnd = null;
        try (RecordingFile file = new RecordingFile(profile)) {
            while (file.hasMoreEvents()) {
                RecordedEvent event = file.readEvent();
                if (!MARKER_EVENT.equals(event.getEventType().getName())) {
                    continue;
                }
                String label = event.getString("label");
                if ("batch-start".equals(label)) {
                    windowStart = event.getStartTime();
                } else if ("batch-end".equals(label)) {
                    windowEnd = event.getStartTime();
                }
            }
        }
        int noise = 0;
        int flat = 0;
        try (RecordingFile file = new RecordingFile(profile)) {
            while (file.hasMoreEvents()) {
                RecordedEvent event = file.readEvent();
                if (!"jdk.ExecutionSample".equals(event.getEventType().getName())) {
                    continue;
                }
                if (windowStart != null && windowEnd != null
                        && (event.getStartTime().isBefore(windowStart)
                                || event.getStartTime().isAfter(windowEnd))) {
                    continue;
                }
                RecordedStackTrace trace = event.getStackTrace();
                if (trace == null) {
                    continue;
                }
                boolean sawNoise = false;
                boolean sawFlat = false;
                for (RecordedFrame frame : trace.getFrames()) {
                    String name = frameName(frame);
                    if (name.contains("NoiseBasedChunkGenerator")) {
                        sawNoise = true;
                    } else if (name.contains("FlatLevelSource")) {
                        sawFlat = true;
                    }
                }
                if (sawNoise) {
                    noise++;
                } else if (sawFlat) {
                    flat++;
                }
            }
        }
        return "noise=" + noise + " flat=" + flat
                + (noise > 0 ? " generator=noise" : flat > 0 ? " generator=flat" : " generator=unknown");
    }

    public static void main(String[] args) throws Exception {
        if (args.length != 1) {
            throw new IllegalArgumentException("usage: JfrHotspots <profile.jfr>");
        }
        Path profile = Path.of(args[0]).toAbsolutePath();
        if (!java.nio.file.Files.isRegularFile(profile)) {
            throw new IllegalArgumentException("profile not found: " + profile);
        }

        // Pass 1: find the measured window from the batch markers, if present.
        Instant windowStart = null;
        Instant windowEnd = null;
        try (RecordingFile file = new RecordingFile(profile)) {
            while (file.hasMoreEvents()) {
                RecordedEvent event = file.readEvent();
                if (!MARKER_EVENT.equals(event.getEventType().getName())) {
                    continue;
                }
                String label = event.getString("label");
                if ("batch-start".equals(label)) {
                    windowStart = event.getStartTime();
                } else if ("batch-end".equals(label)) {
                    windowEnd = event.getStartTime();
                }
            }
        }

        Map<String, Integer> byTopFrame = new HashMap<>();
        Map<String, Integer> byGameFrame = new HashMap<>();
        Map<String, Long> allocationByClass = new HashMap<>();
        Map<String, Long> allocationByFrame = new HashMap<>();
        Map<String, Integer> samplesByThread = new HashMap<>();
        Map<String, Integer> samplesByStage = new HashMap<>();
        // Window-scoped views: the all-samples maps include world startup
        // (resource loading, registry parsing), which is not chunk generation.
        Map<String, Integer> windowTopFrame = new HashMap<>();
        Map<String, Integer> windowGameFrame = new HashMap<>();
        Map<String, Integer> otherByFrame = new HashMap<>();
        Map<String, long[]> parkByThread = new HashMap<>();
        Set<String> distinctThreads = new HashSet<>();
        int samples = 0;
        int windowSamples = 0;
        int workerSamples = 0;
        int serverThreadSamples = 0;
        long allocationBytes = 0;
        long parkEvents = 0;
        long parkNanos = 0;
        long monitorEvents = 0;
        long monitorNanos = 0;
        double cpuMachineTotalMax = 0;
        double cpuMachineTotalSum = 0;
        double cpuJvmSum = 0;
        int cpuSamples = 0;
        Map<String, Double> threadCpuSeconds = new HashMap<>();
        Map<String, Integer> topStacks = new HashMap<>();

        try (RecordingFile file = new RecordingFile(profile)) {
            while (file.hasMoreEvents()) {
                RecordedEvent event = file.readEvent();
                String eventName = event.getEventType().getName();
                boolean inWindow = windowStart == null || windowEnd == null
                        || (!event.getStartTime().isBefore(windowStart)
                                && !event.getStartTime().isAfter(windowEnd));
                if ("jdk.CPULoad".equals(eventName)) {
                    if (!inWindow) {
                        continue;
                    }
                    try {
                        double machine = event.getFloat("machineTotal");
                        double jvm = event.getFloat("jvmUser") + event.getFloat("jvmSystem");
                        cpuSamples++;
                        cpuMachineTotalSum += machine;
                        cpuJvmSum += jvm;
                        if (machine > cpuMachineTotalMax) {
                            cpuMachineTotalMax = machine;
                        }
                    } catch (RuntimeException ignored) {
                        // Old or truncated event.
                    }
                    continue;
                }
                if ("jdk.ThreadCPULoad".equals(eventName)) {
                    if (!inWindow) {
                        continue;
                    }
                    try {
                        String cpuThread = threadName(event);
                        double used = event.getFloat("user") + event.getFloat("system");
                        threadCpuSeconds.merge(cpuThread, used, Double::sum);
                    } catch (RuntimeException ignored) {
                        // Optional event.
                    }
                    continue;
                }
                if ("jdk.ThreadPark".equals(eventName)) {
                    if (!inWindow) {
                        continue;
                    }
                    parkEvents++;
                    long parkDuration = 0L;
                    try {
                        parkDuration = event.getDuration().toNanos();
                        parkNanos += parkDuration;
                    } catch (RuntimeException ignored) {
                        // Duration missing on a truncated event.
                    }
                    try {
                        String parkedBy = threadName(event);
                        long[] slot = parkByThread.computeIfAbsent(
                                parkedBy, key -> new long[2]);
                        slot[0]++;
                        slot[1] += parkDuration;
                    } catch (RuntimeException ignored) {
                        // Thread lookup is best effort.
                    }
                    continue;
                }
                if ("jdk.JavaMonitorEnter".equals(eventName)) {
                    if (!inWindow) {
                        continue;
                    }
                    monitorEvents++;
                    try {
                        monitorNanos += event.getDuration().toNanos();
                    } catch (RuntimeException ignored) {
                        // Duration missing on a truncated event.
                    }
                    continue;
                }
                if ("jdk.ObjectAllocationSample".equals(eventName)) {
                    try {
                        long weight = event.getLong("weight");
                        String className = event.getClass("objectClass").getName();
                        allocationByClass.merge(className, weight, Long::sum);
                        allocationBytes += weight;
                        RecordedStackTrace allocTrace = event.getStackTrace();
                        if (allocTrace != null && !allocTrace.getFrames().isEmpty()) {
                            // Walk to the first game frame: that is the code
                            // actually responsible for the allocation, not the
                            // JVM plumbing that triggered the sample.
                            String responsible = frameName(allocTrace.getFrames().get(0));
                            for (RecordedFrame frame : allocTrace.getFrames()) {
                                String name = frameName(frame);
                                if (name.contains(GAME_PACKAGE)) {
                                    responsible = name;
                                    break;
                                }
                            }
                            allocationByFrame.merge(responsible, weight, Long::sum);
                        }
                    } catch (RuntimeException ignored) {
                        // A truncated or old event must not break the report.
                    }
                    continue;
                }
                if (!"jdk.ExecutionSample".equals(eventName)) {
                    continue;
                }
                samples++;
                RecordedStackTrace trace = event.getStackTrace();
                if (trace == null) {
                    continue;
                }
                List<RecordedFrame> frames = trace.getFrames();
                if (frames.isEmpty()) {
                    continue;
                }
                String threadName = threadName(event);
                distinctThreads.add(threadName);
                byTopFrame.merge(frameName(frames.get(0)), 1, Integer::sum);
                String gameFrame = null;
                for (RecordedFrame frame : frames) {
                    String name = frameName(frame);
                    if (name.contains(GAME_PACKAGE)) {
                        gameFrame = name;
                        break;
                    }
                }
                if (gameFrame != null) {
                    byGameFrame.merge(gameFrame, 1, Integer::sum);
                }
                if (!inWindow) {
                    continue;
                }
                windowSamples++;
                samplesByThread.merge(threadName, 1, Integer::sum);
                if (threadName.startsWith("Worker-Main")) {
                    workerSamples++;
                } else if (threadName.startsWith("Server thread")) {
                    serverThreadSamples++;
                }
                windowTopFrame.merge(frameName(frames.get(0)), 1, Integer::sum);
                if (gameFrame != null) {
                    windowGameFrame.merge(gameFrame, 1, Integer::sum);
                }
                String stage = stageOf(frames);
                samplesByStage.merge(stage, 1, Integer::sum);
                // Innermost 4 game frames: shows what a bucket like
                // "scheduling" or "terrain" actually is, so a stage share can
                // be trusted instead of guessed from the bucket name.
                StringBuilder key = new StringBuilder(stage).append(" | ");
                int seen = 0;
                for (RecordedFrame frame : frames) {
                    String name = frameName(frame);
                    if (!name.contains(GAME_PACKAGE)) {
                        continue;
                    }
                    if (seen++ > 0) {
                        key.append(" <- ");
                    }
                    key.append(shortName(name));
                    if (seen >= 4) {
                        break;
                    }
                }
                topStacks.merge(key.toString(), 1, Integer::sum);
                if ("other".equals(stage) && gameFrame != null) {
                    otherByFrame.merge(gameFrame, 1, Integer::sum);
                }
            }
        }

        System.out.println("VOXELCORE_JFR_SAMPLES count=" + samples
                + " window=" + windowSamples
                + " threads=" + distinctThreads.size()
                + " profile=" + profile.getFileName());
        printTop("top frames", byTopFrame, samples, 15);
        printTop("game frames", byGameFrame, samples, 15);
        printTop("window top frames", windowTopFrame, windowSamples, 15);
        printTop("window game frames", windowGameFrame, windowSamples, 15);
        printThreads(samplesByThread, windowSamples);
        printStages(samplesByStage, windowSamples);
        printTop("stage=other breakdown", otherByFrame, windowSamples, 12);
        printParkThreads(parkByThread);
        printThreadCpu(threadCpuSeconds);
        printTop("window stacks (stage | innermost 4 game frames)",
                topStacks, windowSamples, 20);
        int workerThreads = 0;
        for (String name : distinctThreads) {
            if (name.startsWith("Worker-Main")) {
                workerThreads++;
            }
        }
        System.out.printf("VOXELCORE_JFR_THREADS server=%d worker=%d window=%d "
                        + "distinct=%d workerThreads=%d cpus=%d%n",
                serverThreadSamples, workerSamples, windowSamples,
                distinctThreads.size(), workerThreads,
                Runtime.getRuntime().availableProcessors());
        System.out.printf("VOXELCORE_JFR_LOCKS parkEvents=%d parkMs=%.1f monitorEvents=%d monitorMs=%.1f%n",
                parkEvents, parkNanos / 1e6, monitorEvents, monitorNanos / 1e6);
        System.out.printf("VOXELCORE_JFR_CPU samples=%d avgMachineTotal=%.3f maxMachineTotal=%.3f avgJvm=%.3f%n",
                cpuSamples,
                cpuSamples == 0 ? 0 : cpuMachineTotalSum / cpuSamples,
                cpuMachineTotalMax,
                cpuSamples == 0 ? 0 : cpuJvmSum / cpuSamples);
        printAllocations(allocationByClass, allocationBytes);
        printAllocationFrames(allocationByFrame, allocationBytes);
    }

    private static String threadName(RecordedEvent event) {
        // ExecutionSample carries the thread in "sampledThread"; park/monitor
        // and ThreadCPULoad events use "eventThread". The field is resolved
        // per event type and the lookup throws when the field is unknown, so
        // each candidate needs its own try instead of one shared block.
        RecordedThread thread = null;
        for (String field : new String[]{"sampledThread", "eventThread"}) {
            try {
                thread = event.getThread(field);
            } catch (RuntimeException ignored) {
                thread = null;
            }
            if (thread != null) {
                break;
            }
        }
        if (thread == null) {
            return "?";
        }
        try {
            String javaName = thread.getJavaName();
            if (javaName != null && !javaName.isBlank()) {
                return javaName;
            }
            String name = thread.getOSName();
            return name == null ? "?" : name;
        } catch (RuntimeException failure) {
            if (threadLookupFailures++ < 1) {
                System.out.println("VOXELCORE_JFR_THREAD_LOOKUP_FAILED "
                        + failure.getClass().getSimpleName() + ": "
                        + failure.getMessage());
            }
            return "?";
        }
    }

    private static int threadLookupFailures;

    private static String stageOf(List<RecordedFrame> frames) {
        // Match against every frame, not just the top game frame: a terrain
        // write is still terrain even though its top frame is PalettedContainer.
        // Rule order is the priority when several stages appear in one stack.
        for (String[] rule : STAGE_RULES) {
            for (RecordedFrame frame : frames) {
                String name = frameName(frame);
                if (!name.contains(GAME_PACKAGE)) {
                    continue;
                }
                for (int i = 1; i < rule.length; i++) {
                    if (name.contains(rule[i])) {
                        return rule[0];
                    }
                }
            }
        }
        return "other";
    }

    private static void printThreads(Map<String, Integer> byThread, int samples) {
        List<Map.Entry<String, Integer>> entries = new ArrayList<>(byThread.entrySet());
        entries.sort((a, b) -> Integer.compare(b.getValue(), a.getValue()));
        System.out.println("--- samples by thread ---");
        for (int i = 0; i < Math.min(12, entries.size()); i++) {
            Map.Entry<String, Integer> entry = entries.get(i);
            double share = samples == 0 ? 0 : entry.getValue() * 100.0 / samples;
            System.out.printf("#%02d %5.1f%% (%d) %s%n",
                    i + 1, share, entry.getValue(), entry.getKey());
        }
    }

    private static void printParkThreads(Map<String, long[]> byThread) {
        List<Map.Entry<String, long[]>> entries = new ArrayList<>(byThread.entrySet());
        entries.sort((a, b) -> Long.compare(b.getValue()[1], a.getValue()[1]));
        System.out.println("--- park by thread (window) ---");
        for (int i = 0; i < Math.min(8, entries.size()); i++) {
            Map.Entry<String, long[]> entry = entries.get(i);
            System.out.printf("#%02d events=%d parkMs=%.1f %s%n",
                    i + 1, entry.getValue()[0], entry.getValue()[1] / 1e6,
                    entry.getKey());
        }
    }

    private static void printThreadCpu(Map<String, Double> secondsByThread) {
        List<Map.Entry<String, Double>> entries =
                new ArrayList<>(secondsByThread.entrySet());
        entries.sort((a, b) -> Double.compare(b.getValue(), a.getValue()));
        System.out.println("--- cpu seconds by thread (window) ---");
        double total = 0;
        for (Map.Entry<String, Double> entry : entries) {
            total += entry.getValue();
        }
        for (int i = 0; i < Math.min(10, entries.size()); i++) {
            Map.Entry<String, Double> entry = entries.get(i);
            System.out.printf("#%02d %.2fs (%.1f%%) %s%n",
                    i + 1, entry.getValue(),
                    total == 0 ? 0 : entry.getValue() * 100.0 / total,
                    entry.getKey());
        }
    }

    private static void printStages(Map<String, Integer> byStage, int samples) {
        List<Map.Entry<String, Integer>> entries = new ArrayList<>(byStage.entrySet());
        entries.sort((a, b) -> Integer.compare(b.getValue(), a.getValue()));
        System.out.println("--- samples by chunk stage ---");
        for (int i = 0; i < Math.min(12, entries.size()); i++) {
            Map.Entry<String, Integer> entry = entries.get(i);
            double share = samples == 0 ? 0 : entry.getValue() * 100.0 / samples;
            System.out.printf("#%02d %5.1f%% (%d) %s%n",
                    i + 1, share, entry.getValue(), entry.getKey());
        }
    }

    private static void printTop(
            String label, Map<String, Integer> counts, int samples, int limit) {
        List<Map.Entry<String, Integer>> entries = new ArrayList<>(counts.entrySet());
        entries.sort((a, b) -> Integer.compare(b.getValue(), a.getValue()));

        System.out.println("--- " + label + " ---");
        for (int i = 0; i < Math.min(limit, entries.size()); i++) {
            Map.Entry<String, Integer> entry = entries.get(i);
            double share = samples == 0 ? 0 : entry.getValue() * 100.0 / samples;
            System.out.printf("#%02d %5.1f%% (%d) %s%n",
                    i + 1, share, entry.getValue(), entry.getKey());
        }
    }

    private static void printAllocations(Map<String, Long> byClass, long totalBytes) {
        List<Map.Entry<String, Long>> entries = new ArrayList<>(byClass.entrySet());
        entries.sort((a, b) -> Long.compare(b.getValue(), a.getValue()));
        System.out.println("--- allocation samples ---");
        System.out.println("VOXELCORE_JFR_ALLOC totalBytes=" + totalBytes);
        for (int i = 0; i < Math.min(15, entries.size()); i++) {
            Map.Entry<String, Long> entry = entries.get(i);
            double share = totalBytes == 0 ? 0 : entry.getValue() * 100.0 / totalBytes;
            System.out.printf("#%02d %5.1f%% (%d bytes) %s%n",
                    i + 1, share, entry.getValue(), entry.getKey());
        }
    }

    private static void printAllocationFrames(Map<String, Long> byFrame, long totalBytes) {
        List<Map.Entry<String, Long>> entries = new ArrayList<>(byFrame.entrySet());
        entries.sort((a, b) -> Long.compare(b.getValue(), a.getValue()));
        System.out.println("--- allocation sites (first game frame) ---");
        for (int i = 0; i < Math.min(15, entries.size()); i++) {
            Map.Entry<String, Long> entry = entries.get(i);
            double share = totalBytes == 0 ? 0 : entry.getValue() * 100.0 / totalBytes;
            System.out.printf("#%02d %5.1f%% (%d bytes) %s%n",
                    i + 1, share, entry.getValue(), entry.getKey());
        }
    }

    private static String shortName(String frame) {
        String trimmed = frame.replace("net.minecraft.", "");
        int at = trimmed.lastIndexOf('.');
        return at < 0 ? trimmed : trimmed.substring(0, at + 1)
                + trimmed.substring(at + 1);
    }

    private static String frameName(RecordedFrame frame) {
        String type = frame.getMethod().getType().getName();
        return type + "." + frame.getMethod().getName();
    }
}
