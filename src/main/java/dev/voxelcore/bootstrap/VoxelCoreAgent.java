package dev.voxelcore.bootstrap;

import dev.voxelcore.bridge.GameEntry;
import dev.voxelcore.diagnostics.JfrRecorder;
import dev.voxelcore.harness.ChunkRunner;
import dev.voxelcore.optimize.HashMapPaletteFastIdRule;
import dev.voxelcore.runtime.module.ModuleRuntime;
import dev.voxelcore.transform.FabricKnotIntegrationRule;
import dev.voxelcore.transform.ServerTickHookRule;
import dev.voxelcore.transform.TransformRegistry;
import dev.voxelcore.transform.VanillaMainIntegrationRule;
import dev.voxelcore.transform.VanillaServerMainIntegrationRule;
import dev.voxelcore.transform.VoxelCoreTransformer;

import java.lang.instrument.Instrumentation;
import java.nio.file.Path;
import java.util.Objects;
import java.util.concurrent.atomic.AtomicBoolean;

/**
 * JVM startup entrypoint for VoxelCore.
 *
 * <p>The agent installs an explicit class transformation pipeline before the
 * launcher main method runs. Two hand-off points are supported:</p>
 *
 * <ul>
 *   <li>Vanilla: the head of {@code net.minecraft.client.main.Main#main}.</li>
 *   <li>Fabric: the return path of Fabric Loader 0.20.1 {@code Knot.init}.</li>
 * </ul>
 */
public final class VoxelCoreAgent {
    private static final AtomicBoolean STARTED = new AtomicBoolean();
    private static final AtomicBoolean FABRIC_INITIALIZING = new AtomicBoolean();
    private static final AtomicBoolean FABRIC_READY = new AtomicBoolean();
    private static final AtomicBoolean VANILLA_READY = new AtomicBoolean();
    private static final AtomicBoolean MODULES_INITIALIZED = new AtomicBoolean();
    private static final TransformRegistry TRANSFORMS = new TransformRegistry();

    private static volatile Instrumentation instrumentation;
    private static volatile boolean active;
    private static volatile ClassLoader gameClassLoader;
    private static volatile ModuleRuntime moduleRuntime;
    private static volatile JfrRecorder jfrRecorder;
    private static final String BRIDGE_RESOURCE =
            "dev/voxelcore/bridge/GameEntry.class";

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
            appendBridgeToBootstrap(suppliedInstrumentation);
            GameEntry.setHook(VoxelCoreAgent::onGameMainEnter);
            GameEntry.setServerTickHook(ChunkRunner::onServerTick);
            TRANSFORMS.register(new VanillaMainIntegrationRule());
            TRANSFORMS.register(new VanillaServerMainIntegrationRule());
            TRANSFORMS.register(new ServerTickHookRule());
            if (Boolean.parseBoolean(
                    System.getProperty("voxelcore.optimize.palette", "true"))) {
                TRANSFORMS.register(new HashMapPaletteFastIdRule());
            }
            TRANSFORMS.register(new FabricKnotIntegrationRule());
            suppliedInstrumentation.addTransformer(
                    new VoxelCoreTransformer(TRANSFORMS),
                    false);

            instrumentation = suppliedInstrumentation;
            active = true;
            System.err.println(
                    "[VoxelCore] startup injection active; client+server entry armed; Fabric bridge armed; retransformation=false");
        } catch (RuntimeException | Error failure) {
            STARTED.set(false);
            throw failure;
        }
    }

    /**
     * Makes only the bridge class visible from every class loader.
     *
     * <p>The injected game hook runs inside the game's own class loader, which
     * in the dedicated server bundler does not delegate to the application
     * class loader that owns the agent classes. A tiny jar containing just
     * {@code dev/voxelcore/bridge/GameEntry.class} is appended to the bootstrap
     * search path. Only the bridge becomes bootstrap-visible, so the agent's
     * own classes keep their single identity in the application loader.</p>
     */
    private static void appendBridgeToBootstrap(Instrumentation supplied) {
        try {
            java.net.URL location = VoxelCoreAgent.class
                    .getProtectionDomain()
                    .getCodeSource()
                    .getLocation();
            if (location == null) {
                throw new IllegalStateException(
                        "agent code source has no location");
            }
            java.io.File source = new java.io.File(location.toURI());
            if (source.isDirectory()) {
                // Running from an exploded classpath (tests): the bridge is
                // already visible to the system loader that owns the agent.
                return;
            }

            byte[] bridgeBytes;
            try (java.io.InputStream in = VoxelCoreAgent.class.getClassLoader()
                    .getResourceAsStream(BRIDGE_RESOURCE)) {
                if (in == null) {
                    throw new IllegalStateException(
                            "bridge class bytes are missing from the agent jar");
                }
                bridgeBytes = in.readAllBytes();
            }

            java.nio.file.Path bridgeJar = java.nio.file.Files.createTempFile(
                    "voxelcore-bridge", ".jar");
            bridgeJar.toFile().deleteOnExit();
            try (java.util.jar.JarOutputStream out =
                         new java.util.jar.JarOutputStream(
                                 java.nio.file.Files.newOutputStream(bridgeJar))) {
                out.putNextEntry(new java.util.jar.JarEntry(BRIDGE_RESOURCE));
                out.write(bridgeBytes);
                out.closeEntry();
            }

            supplied.appendToBootstrapClassLoaderSearch(
                    new java.util.jar.JarFile(bridgeJar.toFile()));
        } catch (Exception failure) {
            throw new IllegalStateException(
                    "cannot expose the VoxelCore bridge to the bootstrap class loader",
                    failure);
        }
    }

    /**
     * Called from the transformed head of Minecraft's client or dedicated
     * server main method.
     *
     * <p>At this point no Minecraft class has been initialized, so every rule
     * registered here still sees the class bytes of every game class. The
     * client and server entry points are mutually exclusive in one JVM, and
     * module initialization is guarded to happen exactly once.</p>
     */
    public static void onGameMainEnter() {
        if (FABRIC_READY.get()) {
            return;
        }
        if (VANILLA_READY.compareAndSet(false, true)) {
            startProfileIfConfigured();
            ClassLoader loader = ClassLoader.getSystemClassLoader();
            initializeModules(loader);
            gameClassLoader = loader;
            System.err.println("[VoxelCore] game entry reached; game loader="
                    + loader + "; modules=" + loadedModuleCount());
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
            initializeModules(targetClassLoader);
            gameClassLoader = targetClassLoader;
            FABRIC_READY.set(true);

            System.err.println("[VoxelCore] Fabric target class loader attached; modules="
                    + loadedModuleCount());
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

    /**
     * Starts a JFR recording when {@code -Dvoxelcore.jfr=<file>} is set.
     */
    private static void startProfileIfConfigured() {
        String target = System.getProperty("voxelcore.jfr");
        if (target == null || target.isBlank()) {
            return;
        }
        try {
            jfrRecorder = JfrRecorder.start(Path.of(target));
            System.err.println("[VoxelCore] JFR recording started; output="
                    + jfrRecorder.output());
        } catch (RuntimeException | Error failure) {
            System.err.println("[VoxelCore] JFR recording could not start: " + failure);
            if (Boolean.getBoolean("voxelcore.debug.jfr")) {
                failure.printStackTrace(System.err);
            }
        }
    }

    /**
     * Writes the active JFR profile to disk. Safe to call more than once.
     */
    public static void dumpProfile() {
        JfrRecorder recorder = jfrRecorder;
        if (recorder != null) {
            recorder.dump();
        }
    }

    private static void initializeModules(ClassLoader loader) {
        if (!MODULES_INITIALIZED.compareAndSet(false, true)) {
            return;
        }

        Path modulesDirectory = Path.of(
                        System.getProperty("voxelcore.modsDir", "voxelcore/mods"))
                .toAbsolutePath()
                .normalize();

        try {
            ModuleRuntime runtime = ModuleRuntime.initialize(
                    modulesDirectory, loader, TRANSFORMS);
            moduleRuntime = runtime;
            registerShutdownHook(runtime);
            System.err.println("[VoxelCore] modules=" + runtime.discoveredModuleCount()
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
        }
    }

    private static void registerShutdownHook(ModuleRuntime runtime) {
        Thread hook = new Thread(() -> {
            dumpProfile();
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

    public static boolean isVanillaRuntimeReady() {
        return VANILLA_READY.get();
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
