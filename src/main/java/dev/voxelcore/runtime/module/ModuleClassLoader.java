package dev.voxelcore.runtime.module;

import java.net.URL;
import java.net.URLClassLoader;

/**
 * Loads VoxelCore module classes while respecting the host game's class loader.
 *
 * <p>Fabric Knot can restrict classes visible from its parent. VoxelCore's own
 * public API must nevertheless retain a single class identity, so API classes
 * are resolved directly through the system loader that loaded the agent.
 * Minecraft and other host classes continue through the Knot parent.</p>
 */
final class ModuleClassLoader extends URLClassLoader {
    private static final String VOXELCORE_API_PREFIX = "dev.voxelcore.api.";

    ModuleClassLoader(URL[] moduleJars, ClassLoader gameClassLoader) {
        super(moduleJars, gameClassLoader);
    }

    @Override
    protected Class<?> loadClass(String name, boolean resolve) throws ClassNotFoundException {
        if (!name.startsWith(VOXELCORE_API_PREFIX)) {
            return super.loadClass(name, resolve);
        }

        synchronized (getClassLoadingLock(name)) {
            Class<?> loaded = findLoadedClass(name);
            if (loaded == null) {
                ClassLoader systemLoader = ClassLoader.getSystemClassLoader();
                if (systemLoader == null) {
                    throw new ClassNotFoundException(
                            "system class loader is unavailable for VoxelCore API type " + name);
                }
                try {
                    loaded = systemLoader.loadClass(name);
                } catch (ClassNotFoundException failure) {
                    throw new ClassNotFoundException(
                            "VoxelCore API type is not visible to the system class loader: " + name,
                            failure);
                }
            }

            if (resolve) {
                resolveClass(loaded);
            }
            return loaded;
        }
    }
}
