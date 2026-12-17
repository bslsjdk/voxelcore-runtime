package dev.voxelcore.diagnostics;

import jdk.jfr.Recording;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.Objects;

/**
 * Records a JFR profile for the game process into a file.
 *
 * <p>Sampling is the only source of truth for which paths are hot, so the
 * recording is streamed to disk as it runs rather than kept in memory. A
 * disk-backed recording survives an abrupt JVM exit: JFR finalizes the file
 * itself during shutdown, so the profile is not lost if the game is killed
 * before a shutdown hook runs.</p>
 */
public final class JfrRecorder {
    private final Path output;
    private Recording recording;
    private boolean stopped;

    private JfrRecorder(Path output, Recording recording) {
        this.output = output;
        this.recording = recording;
    }

    public static JfrRecorder start(Path output) {
        Objects.requireNonNull(output, "output");
        Path normalized = output.toAbsolutePath().normalize();
        try {
            if (normalized.getParent() != null) {
                Files.createDirectories(normalized.getParent());
            }
        } catch (IOException failure) {
            throw new IllegalStateException(
                    "cannot create profile directory for " + normalized, failure);
        }

        Recording recording = new Recording();
        recording.setName("voxelcore");
        // No setDestination here: with a destination JFR streams completed
        // chunks straight into the file and drops them from its repository, and
        // the final write at stop() can then fail with "Missing chunkfile"
        // (seen intermittently in CI, leaving a zero-byte profile). Instead the
        // profile is snapshotted with dump(path) at a deterministic point and
        // stop() just closes the recording.
        recording.setToDisk(true);
        // The default JFR configuration does not guarantee a CPU or allocation
        // sampler on this JDK, so the events the hotspot report reads are
        // enabled explicitly instead of relying on the defaults.
        enable(recording, "jdk.ExecutionSample", Duration.ofMillis(10));
        enable(recording, "jdk.NativeMethodSample", Duration.ofMillis(10));
        enable(recording, "jdk.ObjectAllocationSample", null);
        enable(recording, "jdk.GarbageCollection", null);
        enable(recording, "jdk.GCPhasePause", null);
        // CPU load and lock/park events answer two questions that sampling
        // alone cannot: is the machine actually saturated during a batch, and
        // are workers idling in queues or monitors instead of computing.
        enable(recording, "jdk.CPULoad", Duration.ofSeconds(1));
        enable(recording, "jdk.ThreadCPULoad", Duration.ofSeconds(1));
        enable(recording, "jdk.ThreadPark", Duration.ofMillis(10));
        enable(recording, "jdk.JavaMonitorEnter", Duration.ofMillis(10));
        recording.start();
        return new JfrRecorder(normalized, recording);
    }

    private static void enable(Recording recording, String event, Duration period) {
        try {
            var settings = recording.enable(event);
            if (period != null) {
                settings.withPeriod(period);
            }
        } catch (RuntimeException failure) {
            System.err.println("[VoxelCore] JFR event " + event
                    + " is unavailable: " + failure);
        }
    }

    public Path output() {
        return output;
    }

    /**
     * Flushes the recording to its destination file. Safe to call more than
     * once, and safe to call when the JVM is already shutting down.
     */
    public synchronized void dump() {
        if (stopped || recording == null) {
            return;
        }
        stopped = true;
        Recording active = recording;
        recording = null;
        try {
            // Snapshot first: this serialises everything collected so far into
            // the file even if the later stop() runs into a JFR repository
            // problem.
            active.dump(output);
        } catch (Exception failure) {
            System.err.println("[VoxelCore] JFR snapshot failed for " + output
                    + ": " + failure);
        }
        try {
            active.stop();
        } catch (Exception failure) {
            System.err.println("[VoxelCore] JFR stop reported an error: " + failure);
        } finally {
            try {
                active.close();
            } catch (Exception ignored) {
                // The snapshot file is already on disk.
            }
        }
    }
}
