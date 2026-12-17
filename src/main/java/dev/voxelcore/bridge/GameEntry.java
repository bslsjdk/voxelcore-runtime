package dev.voxelcore.bridge;

/**
 * Minimal bootstrap-visible entry point for the injected game hook.
 *
 * <p>Minecraft's server bundler defines game classes in its own class loader,
 * which does not delegate to the application class loader that loaded the
 * agent. This bridge is appended to the bootstrap class loader search path, so
 * it is visible from every class loader. It depends only on java.base, and the
 * real work is registered as a plain Runnable by the agent.</p>
 */
public final class GameEntry {
    private static volatile Runnable hook;
    private static volatile java.util.function.Consumer<Object> serverTickHook;

    private GameEntry() {
    }

    public static void setHook(Runnable newHook) {
        if (newHook == null) {
            throw new IllegalArgumentException("hook must not be null");
        }
        if (hook != null) {
            throw new IllegalStateException("the VoxelCore entry hook was registered twice");
        }
        hook = newHook;
    }

    /**
     * Registers the hook that runs at the head of every server tick.
     *
     * <p>The tick hook receives the live {@code MinecraftServer} instance so
     * server-side harnesses can reach the running world without a client.</p>
     */
    public static void setServerTickHook(
            java.util.function.Consumer<Object> newHook) {
        if (newHook == null) {
            throw new IllegalArgumentException("server tick hook must not be null");
        }
        if (serverTickHook != null) {
            throw new IllegalStateException(
                    "the VoxelCore server tick hook was registered twice");
        }
        serverTickHook = newHook;
    }

    public static void onServerTick(Object server) {
        java.util.function.Consumer<Object> current = serverTickHook;
        if (current != null) {
            current.accept(server);
        }
    }

    public static void onGameMainEnter() {
        Runnable current = hook;
        if (current == null) {
            throw new IllegalStateException(
                    "the VoxelCore entry hook ran before the agent registered it");
        }
        current.run();
    }
}
