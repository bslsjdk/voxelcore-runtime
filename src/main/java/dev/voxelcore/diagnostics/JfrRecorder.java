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
 * <p>Sampling is the only source of truth for which paths are hot. The
 * recording is kept in memory and snapshotted to the destination file at
 * shutdown: disk-streamed recordings intermittently failed to finalise in CI
 * ("Missing chunkfile"), producing zero-byte profiles.</p>
 */
public final class JfrRecorder {
    private final Path output;
    private Recording recording;
    private boolean stopped;
    private Thread snapshotThread;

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
        // Keep the recording in memory and write it once with dump(path).
        // Streaming to disk (setDestination / setToDisk) intermittently fails
        // in CI with "Missing chunkfile ... is missing" when JFR finalises the
        // file, which leaves a zero-byte profile. A short benchmark profile is
        // only a few MB, so in-memory is the reliable option here; the
        // snapshot is taken at shutdown, which the harness triggers with a
        // clean "stop" command.
        recording.setToDisk(false);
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
        JfrRecorder started = new JfrRecorder(normalized, recording);
        started.startSnapshotThread();
        return started;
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
     * Writes a snapshot of everything recorded so far without stopping the
     * recording. Used by the periodic snapshotter and before the final stop.
     */
    public synchronized void snapshot() {
        if (stopped || recording == null) {
            return;
        }
        try {
            recording.dump(output);
        } catch (Exception failure) {
            System.err.println("[VoxelCore] JFR snapshot failed for " + output
                    + ": " + failure);
        }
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
            active.dump(output);
            System.err.println("[VoxelCore] JFR snapshot written: " + output
                    + " bytes=" + (Files.exists(output) ? Files.size(output) : -1));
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

    /**
     * Keeps a recent snapshot on disk while the JVM runs. The shutdown hook
     * races with JFR's own shutdown and can lose the final write, so a profile
     * that is only written at shutdown can end up empty; a periodic snapshot
     * means the file always has usable data.
     */
    private void startSnapshotThread() {
        Thread thread = new Thread(() -> {
            while (!stopped) {
                try {
                    Thread.sleep(2000L);
                } catch (InterruptedException interrupted) {
                    return;
                }
                snapshot();
            }
        }, "VoxelCore-JFR-Snapshot");
        thread.setDaemon(true);
        snapshotThread = thread;
        thread.start();
    }
}
