package dev.voxelcore.probe;

/**
 * This class is intentionally loaded only after the probe rule is registered.
 */
public final class AgentProbeTarget {
    private AgentProbeTarget() {
    }

    public static String marker() {
        return "ORIGINAL";
    }
}
