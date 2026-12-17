package dev.voxelcore.runtime.module;

import dev.voxelcore.api.module.ModuleDescriptor;
import dev.voxelcore.api.module.ModuleTransformRegistrar;
import dev.voxelcore.api.module.VoxelCoreContext;
import dev.voxelcore.api.module.VoxelCoreModule;
import dev.voxelcore.api.transform.ClassTransformRule;
import dev.voxelcore.transform.TransformRegistry;

import java.io.IOException;
import java.net.URL;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.ServiceLoader;
import java.util.TreeMap;
import java.util.stream.Stream;

/**
 * Discovers, dependency-orders, and initializes modules from a directory.
 *
 * <p>All modules currently share one child loader. VoxelCore API types are
 * delegated explicitly to the agent's system loader, while Minecraft and host
 * classes are resolved through the game loader. Per-module isolation and
 * metadata-only discovery are future work.</p>
 *
 * <p>Module rules are staged while modules initialize and committed atomically
 * only after every module initializes successfully.</p>
 */
public final class ModuleRuntime implements AutoCloseable {
    private final ModuleClassLoader moduleClassLoader;
    private final List<VoxelCoreModule> initializedModules;
    private final int discoveredModuleCount;
    private boolean closed;

    private ModuleRuntime(
            ModuleClassLoader moduleClassLoader,
            List<VoxelCoreModule> initializedModules,
            int discoveredModuleCount) {
        this.moduleClassLoader = moduleClassLoader;
        this.initializedModules = List.copyOf(initializedModules);
        this.discoveredModuleCount = discoveredModuleCount;
    }

    public static ModuleRuntime initialize(
            Path modulesDirectory,
            ClassLoader gameClassLoader,
            TransformRegistry transformations) throws Exception {
        Objects.requireNonNull(modulesDirectory, "modulesDirectory");
        Objects.requireNonNull(gameClassLoader, "gameClassLoader");
        Objects.requireNonNull(transformations, "transformations");

        Path normalizedDirectory = modulesDirectory.toAbsolutePath().normalize();
        if (!Files.isDirectory(normalizedDirectory)) {
            return new ModuleRuntime(null, List.of(), 0);
        }

        List<URL> moduleUrls;
        try (Stream<Path> entries = Files.list(normalizedDirectory)) {
            moduleUrls = entries
                    .filter(Files::isRegularFile)
                    .filter(path -> path.getFileName().toString().toLowerCase().endsWith(".jar"))
                    .sorted(Comparator.comparing(path ->
                            path.getFileName().toString().toLowerCase()))
                    .map(path -> {
                        try {
                            return path.toUri().toURL();
                        } catch (java.net.MalformedURLException e) {
                            throw new IllegalArgumentException("Invalid module path: " + path, e);
                        }
                    })
                    .toList();
        }

        if (moduleUrls.isEmpty()) {
            return new ModuleRuntime(null, List.of(), 0);
        }

        ModuleClassLoader moduleLoader =
                new ModuleClassLoader(moduleUrls.toArray(URL[]::new), gameClassLoader);
        List<VoxelCoreModule> initialized = new ArrayList<>();

        try {
            List<VoxelCoreModule> discovered = new ArrayList<>();
            ServiceLoader.load(VoxelCoreModule.class, moduleLoader).forEach(discovered::add);

            Map<String, VoxelCoreModule> modulesById = new TreeMap<>();
            List<ModuleDescriptor> descriptors = new ArrayList<>(discovered.size());
            for (VoxelCoreModule module : discovered) {
                Objects.requireNonNull(module, "module provider");
                ModuleDescriptor descriptor =
                        Objects.requireNonNull(module.descriptor(), "module descriptor");
                if (modulesById.putIfAbsent(descriptor.id(), module) != null) {
                    throw new IllegalArgumentException(
                            "duplicate module id: " + descriptor.id());
                }
                descriptors.add(descriptor);
            }

            List<ModuleDescriptor> order = ModuleGraph.resolve(descriptors);
            List<ClassTransformRule> pendingRules = new ArrayList<>();

            for (ModuleDescriptor descriptor : order) {
                VoxelCoreModule module = modulesById.get(descriptor.id());
                StagingRegistrar registrar = new StagingRegistrar();
                VoxelCoreContext context = new VoxelCoreContext(
                        gameClassLoader, registrar, normalizedDirectory);

                // Include the current module in rollback even if initialization fails partway.
                initialized.add(module);
                try {
                    module.onInitialize(context);
                } finally {
                    pendingRules.addAll(registrar.seal());
                }

                System.err.println("[VoxelCore] initialized module "
                        + descriptor.id() + "@" + descriptor.version());
            }

            // A duplicate rule or any invalid rule leaves the global registry unchanged.
            transformations.registerAll(pendingRules);
            return new ModuleRuntime(moduleLoader, initialized, discovered.size());
        } catch (Throwable failure) {
            shutdownReverse(initialized, failure);
            try {
                moduleLoader.close();
            } catch (IOException closeFailure) {
                failure.addSuppressed(closeFailure);
            }

            if (failure instanceof Exception exception) {
                throw exception;
            }
            if (failure instanceof Error error) {
                throw error;
            }
            throw new IllegalStateException("Module initialization failed", failure);
        }
    }

    public int discoveredModuleCount() {
        return discoveredModuleCount;
    }

    public ClassLoader moduleClassLoader() {
        return moduleClassLoader;
    }

    @Override
    public synchronized void close() throws Exception {
        if (closed) {
            return;
        }
        closed = true;

        Exception failure = null;
        for (int i = initializedModules.size() - 1; i >= 0; i--) {
            try {
                initializedModules.get(i).onShutdown();
            } catch (Exception shutdownFailure) {
                if (failure == null) {
                    failure = new Exception("One or more VoxelCore modules failed to shut down");
                }
                failure.addSuppressed(shutdownFailure);
            }
        }

        if (moduleClassLoader != null) {
            try {
                moduleClassLoader.close();
            } catch (IOException closeFailure) {
                if (failure == null) {
                    failure = new Exception("Failed to close the module class loader");
                }
                failure.addSuppressed(closeFailure);
            }
        }

        if (failure != null) {
            throw failure;
        }
    }

    private static void shutdownReverse(
            List<VoxelCoreModule> initialized,
            Throwable originalFailure) {
        for (int i = initialized.size() - 1; i >= 0; i--) {
            try {
                initialized.get(i).onShutdown();
            } catch (Throwable shutdownFailure) {
                originalFailure.addSuppressed(shutdownFailure);
            }
        }
    }

    private static final class StagingRegistrar implements ModuleTransformRegistrar {
        private final List<ClassTransformRule> rules = new ArrayList<>();
        private boolean sealed;

        @Override
        public synchronized void register(ClassTransformRule rule) {
            if (sealed) {
                throw new IllegalStateException(
                        "module transformation registrar is closed");
            }
            rules.add(Objects.requireNonNull(rule, "rule"));
        }

        synchronized List<ClassTransformRule> seal() {
            sealed = true;
            return List.copyOf(rules);
        }
    }
}
