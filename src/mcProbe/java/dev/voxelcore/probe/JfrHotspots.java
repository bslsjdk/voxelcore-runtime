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
            {"terrain", "NoiseBasedChunkGenerator.buildTerrain", "NoiseBasedChunkGenerator.doFill", "NoiseChunk", "DensityFunctions", "DensityFunction", "Aquifer", "NoiseRouter", "Blender", "ChunkNoiseSampler"},
            {"surface", "ChunkStatusTasks.buildSurface", "SurfaceSystem", "SurfaceRules", "NoiseBasedChunkGenerator.buildSurface"},
            {"carvers", "ChunkStatusTasks.generateCarvers", "ChunkStatusTasks.applyCarvingMask", "CarvingContext", "CaveWorldCarver", "CanyonWorldCarver", "WorldCarver"},
            {"features", "ChunkStatusTasks.generateFeatures", "ChunkGenerator.applyBiomeDecoration", "PlacementModifier", "FeaturePlacementContext", "Feature.", "OreConfiguration", "TreeFeature"},
            {"light", "ChunkStatusTasks.initializeLight", "ChunkStatusTasks.light", "LightEngine", "SkyLightEngine", "BlockLightEngine", "LayerLightEngine", "ChunkSkyLightSources"},
            {"spawn", "ChunkStatusTasks.generateSpawn", "NaturalSpawner"},
            {"heightmap", "Heightmap", "ChunkStatusTasks.full"},
    };

    private JfrHotspots() {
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
                if ("jdk.ThreadPark".equals(eventName)) {
                    if (!inWindow) {
                        continue;
                    }
                    parkEvents++;
                    try {
                        parkNanos += event.getDuration().toNanos();
                    } catch (RuntimeException ignored) {
                        // Duration missing on a truncated event.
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
                samplesByStage.merge(stageOf(frames), 1, Integer::sum);
            }
        }

        System.out.println("VOXELCORE_JFR_SAMPLES count=" + samples
                + " window=" + windowSamples
                + " threads=" + distinctThreads.size()
                + " profile=" + profile.getFileName());
        printTop("top frames", byTopFrame, samples, 15);
        printTop("game frames", byGameFrame, samples, 15);
        printThreads(samplesByThread, windowSamples);
        printStages(samplesByStage, windowSamples);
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
        try {
            // ExecutionSample carries the thread in "sampledThread"; lock and
            // park events use "eventThread".
            RecordedThread thread = event.getThread("sampledThread");
            if (thread == null) {
                thread = event.getThread("eventThread");
            }
            if (thread == null) {
                return "?";
            }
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

    private static String frameName(RecordedFrame frame) {
        String type = frame.getMethod().getType().getName();
        return type + "." + frame.getMethod().getName();
    }
}
