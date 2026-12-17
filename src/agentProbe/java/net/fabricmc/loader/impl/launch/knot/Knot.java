package net.fabricmc.loader.impl.launch.knot;

/**
 * Shape-compatible fixture for the Fabric Loader 0.20.1 Knot.init return hook.
 * This is a test fixture, not copied from Fabric Loader.
 */
public final class Knot {
    public ClassLoader init(String[] arguments) {
        return new FakeGameClassLoader(getClass().getClassLoader());
    }

    public static final class FakeGameClassLoader extends ClassLoader {
        public FakeGameClassLoader(ClassLoader parent) {
            super(parent);
        }

        @Override
        protected Class<?> loadClass(String name, boolean resolve) throws ClassNotFoundException {
            if (name.startsWith("dev.voxelcore.api.")) {
                throw new ClassNotFoundException(
                        "test fixture deliberately blocks parent API lookup: " + name);
            }
            return super.loadClass(name, resolve);
        }
    }
}
