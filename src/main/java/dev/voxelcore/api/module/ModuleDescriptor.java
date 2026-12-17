package dev.voxelcore.api.module;

import java.util.List;
import java.util.Objects;
import java.util.TreeSet;
import java.util.regex.Pattern;

/**
 * Immutable metadata for a VoxelCore module.
 */
public record ModuleDescriptor(String id, String version, List<String> dependencies) {
    private static final Pattern IDENTIFIER = Pattern.compile("[a-z][a-z0-9_-]{1,63}");

    public ModuleDescriptor {
        id = validateIdentifier(id, "id");

        version = Objects.requireNonNull(version, "version").strip();
        if (version.isEmpty()) {
            throw new IllegalArgumentException("version must not be blank");
        }

        Objects.requireNonNull(dependencies, "dependencies");
        TreeSet<String> normalized = new TreeSet<>();
        for (String dependency : dependencies) {
            String validated = validateIdentifier(dependency, "dependency");
            if (validated.equals(id)) {
                throw new IllegalArgumentException("module '" + id + "' cannot depend on itself");
            }
            normalized.add(validated);
        }
        dependencies = List.copyOf(normalized);
    }

    public ModuleDescriptor(String id, String version) {
        this(id, version, List.of());
    }

    private static String validateIdentifier(String value, String field) {
        Objects.requireNonNull(value, field);
        if (!IDENTIFIER.matcher(value).matches()) {
            throw new IllegalArgumentException(
                    field + " must match [a-z][a-z0-9_-]{1,63}: " + value);
        }
        return value;
    }
}
