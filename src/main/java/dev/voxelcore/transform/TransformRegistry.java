package dev.voxelcore.transform;

import dev.voxelcore.api.transform.ClassTransformRule;

import java.util.ArrayList;
import java.util.Collection;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.regex.Pattern;

/**
 * Thread-safe registry with atomic batch registration.
 *
 * <p>Registration order is preserved for rules targeting the same class.
 * A failed batch leaves both indexes untouched.</p>
 */
public final class TransformRegistry {
    private static final Pattern RULE_ID = Pattern.compile("[a-z][a-z0-9._-]{1,95}");

    private Map<String, List<ClassTransformRule>> rulesByTarget = new HashMap<>();
    private Map<String, ClassTransformRule> rulesById = new HashMap<>();

    public synchronized void register(ClassTransformRule rule) {
        registerAll(List.of(Objects.requireNonNull(rule, "rule")));
    }

    /**
     * Atomically registers a collection of rules. Either every rule is added
     * or the registry remains exactly as it was before the call.
     */
    public synchronized void registerAll(Collection<? extends ClassTransformRule> rules) {
        Objects.requireNonNull(rules, "rules");

        Map<String, List<ClassTransformRule>> nextByTarget = new HashMap<>(rulesByTarget);
        Map<String, ClassTransformRule> nextById = new HashMap<>(rulesById);

        for (ClassTransformRule rule : rules) {
            Objects.requireNonNull(rule, "rule");

            String id = Objects.requireNonNull(rule.id(), "rule.id");
            if (!RULE_ID.matcher(id).matches()) {
                throw new IllegalArgumentException("invalid transformation rule id: " + id);
            }

            String target = validateInternalName(rule.targetClassInternalName());
            if (nextById.putIfAbsent(id, rule) != null) {
                throw new IllegalArgumentException("duplicate transformation rule id: " + id);
            }

            List<ClassTransformRule> updated =
                    new ArrayList<>(nextByTarget.getOrDefault(target, List.of()));
            updated.add(rule);
            nextByTarget.put(target, List.copyOf(updated));
        }

        rulesByTarget = nextByTarget;
        rulesById = nextById;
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
