package dev.voxelcore.probe;

import jdk.jfr.consumer.RecordedEvent;
import jdk.jfr.consumer.RecordedFrame;
import jdk.jfr.consumer.RecordedStackTrace;
import jdk.jfr.consumer.RecordingFile;

import java.nio.file.Path;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

/**
 * Prints the hottest Java methods from a JFR profile.
 *
 * <p>Sampling is the only evidence for which paths are worth touching, so the
 * profile has to be readable from the build log rather than hidden inside an
 * artifact. This sums {@code jdk.ExecutionSample} events by top frame and by
 * the first frame that belongs to the game.</p>
 */
public final class JfrHotspots {
    private static final String GAME_PACKAGE = "net.minecraft.";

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

        Map<String, Integer> byTopFrame = new HashMap<>();
        Map<String, Integer> byGameFrame = new HashMap<>();
        Map<String, Long> allocationByClass = new HashMap<>();
        Map<String, Long> allocationByFrame = new HashMap<>();
        int samples = 0;
        long allocationBytes = 0;

        try (RecordingFile file = new RecordingFile(profile)) {
            while (file.hasMoreEvents()) {
                RecordedEvent event = file.readEvent();
                String eventName = event.getEventType().getName();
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
                byTopFrame.merge(frameName(frames.get(0)), 1, Integer::sum);
                for (RecordedFrame frame : frames) {
                    String name = frameName(frame);
                    if (name.contains(GAME_PACKAGE)) {
                        byGameFrame.merge(name, 1, Integer::sum);
                        break;
                    }
                }
            }
        }

        System.out.println("VOXELCORE_JFR_SAMPLES count=" + samples
                + " profile=" + profile.getFileName());
        printTop("top frames", byTopFrame, samples, 15);
        printTop("game frames", byGameFrame, samples, 15);
        printAllocations(allocationByClass, allocationBytes);
        printAllocationFrames(allocationByFrame, allocationBytes);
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
