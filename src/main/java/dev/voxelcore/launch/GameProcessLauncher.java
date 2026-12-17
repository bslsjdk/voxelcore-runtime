package dev.voxelcore.launch;

import java.io.IOException;
import java.util.Objects;

/**
 * Starts the optimized game described by a validated launch plan.
 *
 * <p>Distribution validation and Minecraft metadata resolution happen before
 * this boundary. This class deliberately performs no shell interpolation.</p>
 */
public final class GameProcessLauncher {
    public Process start(LaunchPlan plan) throws IOException {
        Objects.requireNonNull(plan, "plan");

        ProcessBuilder builder = new ProcessBuilder(plan.command());
        builder.directory(plan.workingDirectory().toFile());
        builder.inheritIO();
        return builder.start();
    }
}
