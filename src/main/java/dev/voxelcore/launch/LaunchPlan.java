package dev.voxelcore.launch;

import java.io.File;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Objects;
import java.util.stream.Collectors;

/**
 * An immutable, argument-safe JVM launch plan for a locally built optimized
 * Minecraft artifact.
 *
 * <p>The optimized game JAR is always the first classpath entry. Library order
 * is preserved exactly as supplied by the distribution resolver.</p>
 */
public record LaunchPlan(
        String javaExecutable,
        List<String> jvmArguments,
        Path optimizedGameJar,
        List<Path> libraries,
        String mainClass,
        List<String> gameArguments,
        Path workingDirectory) {

    public LaunchPlan {
        javaExecutable = requireText(javaExecutable, "javaExecutable");
        mainClass = requireText(mainClass, "mainClass");
        Objects.requireNonNull(workingDirectory, "workingDirectory");
        workingDirectory = workingDirectory.toAbsolutePath().normalize();

        jvmArguments = immutableTextList(jvmArguments, "jvmArguments");
        gameArguments = immutableTextList(gameArguments, "gameArguments");
        optimizedGameJar = resolve(workingDirectory, optimizedGameJar, "optimizedGameJar");
        libraries = resolveAll(workingDirectory, libraries, "libraries");
    }

    /**
     * Builds the exact process argument vector. No shell parsing is involved.
     */
    public List<String> command() {
        List<Path> classpath = new ArrayList<>(1 + libraries.size());
        classpath.add(optimizedGameJar);
        classpath.addAll(libraries);

        String joinedClasspath = classpath.stream()
                .map(Path::toString)
                .collect(Collectors.joining(File.pathSeparator));

        List<String> command = new ArrayList<>(
                1 + jvmArguments.size() + 3 + gameArguments.size());
        command.add(javaExecutable);
        command.addAll(jvmArguments);
        command.add("-cp");
        command.add(joinedClasspath);
        command.add(mainClass);
        command.addAll(gameArguments);
        return List.copyOf(command);
    }

    private static String requireText(String value, String name) {
        Objects.requireNonNull(value, name);
        if (value.isBlank()) {
            throw new IllegalArgumentException(name + " must not be blank");
        }
        return value;
    }

    private static List<String> immutableTextList(List<String> values, String name) {
        Objects.requireNonNull(values, name);
        List<String> copy = List.copyOf(values);
        for (String value : copy) {
            if (value.isBlank()) {
                throw new IllegalArgumentException(name + " must not contain blank values");
            }
        }
        return copy;
    }

    private static Path resolve(Path root, Path value, String name) {
        Objects.requireNonNull(value, name);
        return (value.isAbsolute() ? value : root.resolve(value)).normalize();
    }

    private static List<Path> resolveAll(Path root, List<Path> values, String name) {
        Objects.requireNonNull(values, name);
        return values.stream()
                .map(value -> resolve(root, value, name))
                .toList();
    }
}
