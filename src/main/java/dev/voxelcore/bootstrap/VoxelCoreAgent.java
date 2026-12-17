package dev.voxelcore.bootstrap;

import dev.voxelcore.transform.TransformRegistry;
import dev.voxelcore.transform.VoxelCoreTransformer;

import java.lang.instrument.Instrumentation;
import java.util.Objects;
import java.util.concurrent.atomic.AtomicBoolean;

/**
 * JVM startup entrypoint for VoxelCore.
 *
 * <p>This is an instrumentation agent, not a Fabric mod entrypoint. It installs
 * the transformation pipeline before the application's main method runs.</p>
 */
public final class VoxelCoreAgent {
    private static final AtomicBoolean STARTED = new AtomicBoolean();
    private static final TransformRegistry TRANSFORMS = new TransformRegistry();

    private static volatile Instrumentation instrumentation;
    private static volatile boolean active;

    private VoxelCoreAgent() {
    }

    /**
     * Called by the JVM when launched with {@code -javaagent:...}.
     */
    public static void premain(String agentArguments, Instrumentation suppliedInstrumentation) {
        Objects.requireNonNull(suppliedInstrumentation, "instrumentation");

        if (!STARTED.compareAndSet(false, true)) {
            throw new IllegalStateException("VoxelCore agent was started more than once");
        }

        try {
            suppliedInstrumentation.addTransformer(
                    new VoxelCoreTransformer(TRANSFORMS),
                    false
            );
            instrumentation = suppliedInstrumentation;
            active = true;

            System.err.println(
                    "[VoxelCore] startup injection active; retransformation disabled; rules=0");
        } catch (RuntimeException | Error failure) {
            STARTED.set(false);
            throw failure;
        }
    }

    public static boolean isActive() {
        return active;
    }

    /**
     * Returns the registry after premain has completed.
     */
    public static TransformRegistry transformations() {
        if (!active) {
            throw new IllegalStateException("VoxelCore agent is not active");
        }
        return TRANSFORMS;
    }

    /**
     * Exposes only capability diagnostics, not the mutable Instrumentation handle.
     */
    public static boolean isRedefinitionSupported() {
        Instrumentation current = instrumentation;
        return active && current != null && current.isRedefineClassesSupported();
    }
}
