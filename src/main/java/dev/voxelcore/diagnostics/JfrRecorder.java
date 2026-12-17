package dev.voxelcore.diagnostics;

import jdk.jfr.Recording;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Objects;

/**
 * Records a JFR profile for the game process.
 *
 * <p>Sampling is the only source of truth for which paths are hot. The
 * recording starts when the game entry point is reached and is dumped to the
 * configured file on shutdown, or on demand through {@link #dump()}.</p>
 */
public final class JfrRecorder {
    private final Path output;
    private Recording recording;
    private boolean dumped;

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
        recording.setToDisk(false);
        recording.start();
        return new JfrRecorder(normalized, recording);
    }

    public Path output() {
        return output;
    }

    public synchronized void dump() {
        if (dumped || recording == null) {
            return;
        }
        dumped = true;
        try {
            // An in-memory recording must be dumped before it is stopped;
            // stopping it first discards the recorded data.
            recording.dump(output);
            recording.stop();
        } catch (Exception failure) {
            throw new IllegalStateException(
                    "failed to dump JFR profile to " + output, failure);
        } finally {
            try {
                recording.close();
            } catch (Exception ignored) {
                // Closing a stopped recording has no effect on the dump.
            }
            recording = null;
        }
    }
}
