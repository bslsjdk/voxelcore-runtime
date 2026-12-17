package dev.voxelcore.transform;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.regex.Pattern;

/**
 * Thread-safe registration and lookup for class transformation rules.
 *
 * <p>Registration order is preserved for rules targeting the same class.</p>
 */
public final class TransformRegistry {
    private static final Pattern RULE_ID = Pattern.compile("[a-z][a-z0-9._-]{1,95}");

    private final Map<String, List<ClassTransformRule>> rulesByTarget = new HashMap<>();
    private final Map<String, ClassTransformRule> rulesById = new HashMap<>();

    public synchronized void register(ClassTransformRule rule) {
        Objects.requireNonNull(rule, "rule");

        String id = Objects.requireNonNull(rule.id(), "rule.id");
        if (!RULE_ID.matcher(id).matches()) {
            throw new IllegalArgumentException("invalid transformation rule id: " + id);
        }

        String target = validateInternalName(rule.targetClassInternalName());
        if (rulesById.containsKey(id)) {
            throw new IllegalArgumentException("duplicate transformation rule id: " + id);
        }

        List<ClassTransformRule> current = rulesByTarget.getOrDefault(target, List.of());
        List<ClassTransformRule> updated = new ArrayList<>(current);
        updated.add(rule);

        rulesByTarget.put(target, List.copyOf(updated));
        rulesById.put(id, rule);
    }

    public synchronized List<ClassTransformRule> rulesFor(String internalClassName) {
        Objects.requireNonNull(internalClassName, "internalClassName");
        return rulesByTarget.getOrDefault(internalClassName, List.of());
    }

    public synchronized int ruleCount() {
        return rulesById.size();
    }

    private static String validateInternalName(String name) {
        Objects.requireNonNull(name, "targetClassInternalName");

        if (name.isBlank()
                || name.startsWith("/")
                || name.endsWith("/")
                || name.indexOf('.') >= 0
                || name.indexOf(';') >= 0
                || name.indexOf('[') >= 0) {
            throw new IllegalArgumentException(
                    "target class must be a JVM internal name using '/' separators: " + name);
        }

        return name;
    }
}
