package dev.voxelcore.diagnostics;

import jdk.jfr.Event;
import jdk.jfr.Name;

/**
 * Custom JFR event used to delimit a measured workload inside the profile.
 *
 * <p>The batch harness starts its work at an arbitrary moment after server
 * startup. Without a marker, samples from startup (registry loading, class
 * loading, config parsing) are mixed into the batch report and dilute the
 * stage shares. The marker event carries a name and a timestamp so the report
 * can restrict its analysis to the exact window.</p>
 */
@Name("voxelcore.Marker")
public final class BatchMarker extends Event {
    public String label;
    public long epochNanos;

    public static void emit(String label) {
        BatchMarker event = new BatchMarker();
        event.label = label;
        event.epochNanos = System.nanoTime();
        event.begin();
        event.commit();
    }

    public static void emit(String label, long epochNanos) {
        BatchMarker event = new BatchMarker();
        event.label = label;
        event.epochNanos = epochNanos;
        event.begin();
        event.commit();
    }
}
