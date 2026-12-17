package dev.voxelcore.bootstrap;

import dev.voxelcore.runtime.module.ModuleRuntime;
import dev.voxelcore.transform.FabricKnotIntegrationRule;
import dev.voxelcore.transform.TransformRegistry;
import dev.voxelcore.transform.VoxelCoreTransformer;

import java.lang.instrument.Instrumentation;
import java.nio.file.Path;
import java.util.Objects;
import java.util.concurrent.atomic.AtomicBoolean;

/**
 * JVM startup entrypoint for VoxelCore.
 *
 * <p>The agent installs an explicit class transformation pipeline before the
 * launcher main method runs. The Fabric adapter later hands the prepared Knot
 * class loader to the module runtime.</p>
 */
public final class VoxelCoreAgent {
    private static final AtomicBoolean STARTED = new AtomicBoolean();
    private static final AtomicBoolean FABRIC_INITIALIZING = new AtomicBoolean();
    private static final AtomicBoolean FABRIC_READY = new AtomicBoolean();
    private static final TransformRegistry TRANSFORMS = new TransformRegistry();

    private static volatile Instrumentation instrumentation;
    private static volatile boolean active;
    private static volatile ClassLoader gameClassLoader;
    private static volatile ModuleRuntime moduleRuntime;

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
            TRANSFORMS.register(new FabricKnotIntegrationRule());
            suppliedInstrumentation.addTransformer(
                    new VoxelCoreTransformer(TRANSFORMS),
                    false);

            instrumentation = suppliedInstrumentation;
            active = true;
            System.err.println(
                    "[VoxelCore] startup injection active; Fabric bridge armed; retransformation=false");
        } catch (RuntimeException | Error failure) {
            STARTED.set(false);
            throw failure;
        }
    }

    /**
     * Called from the transformed Fabric 0.20.1 Knot.init() return path.
     * The supplied loader owns Minecraft classes and becomes the parent for
     * VoxelCore module classes.
     */
    public static void onFabricClassLoaderReady(ClassLoader targetClassLoader) {
        Objects.requireNonNull(targetClassLoader, "targetClassLoader");

        if (FABRIC_READY.get()) {
            if (gameClassLoader != targetClassLoader) {
                throw new IllegalStateException(
                        "VoxelCore received multiple, different Fabric game class loaders");
            }
            return;
        }

        if (!FABRIC_INITIALIZING.compareAndSet(false, true)) {
            throw new IllegalStateException("reentrant Fabric loader initialization");
        }

        try {
            Path modulesDirectory = Path.of(
                            System.getProperty("voxelcore.modsDir", "voxelcore/mods"))
                    .toAbsolutePath()
                    .normalize();

            ModuleRuntime runtime = ModuleRuntime.initialize(
                    modulesDirectory, targetClassLoader, TRANSFORMS);

            gameClassLoader = targetClassLoader;
            moduleRuntime = runtime;
            FABRIC_READY.set(true);
            registerShutdownHook(runtime);

            System.err.println("[VoxelCore] Fabric target class loader attached; modules="
                    + runtime.discoveredModuleCount()
                    + "; directory=" + modulesDirectory);
        } catch (Throwable failure) {
            if (failure instanceof RuntimeException runtimeException) {
                throw runtimeException;
            }
            if (failure instanceof Error error) {
                throw error;
            }
            throw new IllegalStateException(
                    "VoxelCore module initialization failed", failure);
        } finally {
            FABRIC_INITIALIZING.set(false);
        }
    }

    private static void registerShutdownHook(ModuleRuntime runtime) {
        Thread hook = new Thread(() -> {
            try {
                runtime.close();
            } catch (Exception failure) {
                System.err.println("[VoxelCore] module shutdown reported an error: " + failure);
                if (Boolean.getBoolean("voxelcore.debug.shutdown")) {
                    failure.printStackTrace(System.err);
                }
            }
        }, "VoxelCore-Module-Shutdown");

        try {
            Runtime.getRuntime().addShutdownHook(hook);
        } catch (IllegalStateException | SecurityException failure) {
            System.err.println("[VoxelCore] could not register module shutdown hook: "
                    + failure.getClass().getSimpleName());
        }
    }

    public static boolean isActive() {
        return active;
    }

    public static TransformRegistry transformations() {
        if (!active) {
            throw new IllegalStateException("VoxelCore agent is not active");
        }
        return TRANSFORMS;
    }

    public static boolean isFabricRuntimeReady() {
        return FABRIC_READY.get();
    }

    public static ClassLoader gameClassLoader() {
        return gameClassLoader;
    }

    public static ClassLoader moduleClassLoader() {
        ModuleRuntime runtime = moduleRuntime;
        return runtime == null ? null : runtime.moduleClassLoader();
    }

    public static int loadedModuleCount() {
        ModuleRuntime runtime = moduleRuntime;
        return runtime == null ? 0 : runtime.discoveredModuleCount();
    }

    /**
     * Exposes capability diagnostics, not the mutable Instrumentation handle.
     */
    public static boolean isRedefinitionSupported() {
        Instrumentation current = instrumentation;
        return active && current != null && current.isRedefineClassesSupported();
    }
}
