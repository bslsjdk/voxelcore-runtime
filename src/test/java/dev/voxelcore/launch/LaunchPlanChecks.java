package dev.voxelcore.launch;

import java.io.File;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;

/**
 * Dependency-free executable checks for the launch-plan invariants.
 */
public final class LaunchPlanChecks {
    private LaunchPlanChecks() {
    }

    public static void main(String[] args) {
        preservesOptimizedArtifactAndArgumentOrder();
        snapshotsMutableInputs();
        rejectsInvalidRequiredValues();
        System.out.println("VoxelCore launch-plan checks passed");
    }

    private static void preservesOptimizedArtifactAndArgumentOrder() {
        Path root = Path.of("build", "test-distribution").toAbsolutePath().normalize();
        LaunchPlan plan = new LaunchPlan(
                "java",
                List.of("-Xmx2G", "-Dexample=value"),
                Path.of("game", "voxelcore-client.jar"),
                List.of(Path.of("libraries", "first.jar"), Path.of("libraries", "second.jar")),
                "example.minecraft.ClientMain",
                List.of("--username", "Player With Spaces", "--width", "1280"),
                root);

        List<String> command = plan.command();
        String expectedClasspath = String.join(
                File.pathSeparator,
                root.resolve("game/voxelcore-client.jar").toString(),
                root.resolve("libraries/first.jar").toString(),
                root.resolve("libraries/second.jar").toString());

        equal("java", command.get(0), "Java executable");
        equal("-Xmx2G", command.get(1), "first JVM argument");
        equal("-Dexample=value", command.get(2), "second JVM argument");
        equal("-cp", command.get(3), "classpath option");
        equal(expectedClasspath, command.get(4), "ordered classpath");
        equal("example.minecraft.ClientMain", command.get(5), "main class");
        equal("--username", command.get(6), "first game argument");
        equal("Player With Spaces", command.get(7), "argument with spaces");
        equal("--width", command.get(8), "third game argument");
        equal("1280", command.get(9), "fourth game argument");
        equal(10, command.size(), "argument count");
    }

    private static void snapshotsMutableInputs() {
        List<String> jvmArguments = new ArrayList<>(List.of("-Xmx1G"));
        List<Path> libraries = new ArrayList<>(List.of(Path.of("libraries/a.jar")));
        List<String> gameArguments = new ArrayList<>(List.of("--demo"));

        LaunchPlan plan = new LaunchPlan(
                "java", jvmArguments, Path.of("game/optimized.jar"), libraries,
                "example.Main", gameArguments, Path.of("run"));

        jvmArguments.add("-Xmx99G");
        libraries.add(Path.of("libraries/unexpected.jar"));
        gameArguments.add("--unexpected");

        List<String> command = plan.command();
        check(!command.contains("-Xmx99G"), "JVM argument input must be snapshotted");
        check(!command.get(4).contains("unexpected.jar"), "library input must be snapshotted");
        check(!command.contains("--unexpected"), "game argument input must be snapshotted");
    }

    private static void rejectsInvalidRequiredValues() {
        expect(NullPointerException.class, () -> new LaunchPlan(
                "java", List.of(), Path.of("game.jar"), List.of(), "example.Main",
                List.of(), null));
        expect(IllegalArgumentException.class, () -> new LaunchPlan(
                "java", List.of(), Path.of("game.jar"), List.of(), " ",
                List.of(), Path.of(".")));
        expect(IllegalArgumentException.class, () -> new LaunchPlan(
                " ", List.of(), Path.of("game.jar"), List.of(), "example.Main",
                List.of(), Path.of(".")));
    }

    private static void expect(Class<? extends Throwable> expected, Runnable action) {
        try {
            action.run();
        } catch (Throwable actual) {
            if (expected.isInstance(actual)) {
                return;
            }
            throw new AssertionError(
                    "Expected " + expected.getSimpleName() + " but got " + actual, actual);
        }
        throw new AssertionError("Expected " + expected.getSimpleName());
    }

    private static void check(boolean condition, String message) {
        if (!condition) {
            throw new AssertionError(message);
        }
    }

    private static void equal(Object expected, Object actual, String message) {
        if (!expected.equals(actual)) {
            throw new AssertionError(
                    message + ": expected <" + expected + "> but was <" + actual + ">");
        }
    }
}
