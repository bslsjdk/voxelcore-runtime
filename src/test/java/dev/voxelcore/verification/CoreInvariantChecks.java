package dev.voxelcore.verification;

import dev.voxelcore.transform.ClassTransformRule;
import dev.voxelcore.transform.TransformRegistry;
import dev.voxelcore.transform.VoxelCoreTransformer;

import java.util.List;
import java.util.Objects;

/**
 * Dependency-free invariant checks for the loader core.
 */
public final class CoreInvariantChecks {
    private CoreInvariantChecks() {
    }

    public static void main(String[] args) {
        preservesRuleRegistrationOrder();
        rejectsDuplicateRuleIdentifiers();
        rejectsDottedClassNames();
        runsTransformationRulesAsAnOrderedPipeline();
        skipsClassesWithoutRules();
        abortsTheEntirePipelineWhenOneRuleFails();

        System.out.println("VOXELCORE_CORE_CHECKS_OK");
    }

    private static void preservesRuleRegistrationOrder() {
        TransformRegistry registry = new TransformRegistry();
        ClassTransformRule first = rule("test.first", "sample/Target", bytes -> bytes);
        ClassTransformRule second = rule("test.second", "sample/Target", bytes -> bytes);

        registry.register(first);
        registry.register(second);

        List<ClassTransformRule> registered = registry.rulesFor("sample/Target");
        check(registered.size() == 2, "both rules must be registered");
        check(registered.get(0) == first, "first registered rule must run first");
        check(registered.get(1) == second, "second registered rule must run second");
    }

    private static void rejectsDuplicateRuleIdentifiers() {
        TransformRegistry registry = new TransformRegistry();
        registry.register(rule("test.unique", "sample/Target", bytes -> bytes));

        expectThrows(IllegalArgumentException.class,
                () -> registry.register(rule("test.unique", "sample/Other", bytes -> bytes)));
        check(registry.ruleCount() == 1, "a duplicate must not change registry state");
    }

    private static void rejectsDottedClassNames() {
        TransformRegistry registry = new TransformRegistry();
        expectThrows(IllegalArgumentException.class,
                () -> registry.register(rule("test.invalid", "sample.Target", bytes -> bytes)));
    }

    private static void runsTransformationRulesAsAnOrderedPipeline() {
        TransformRegistry registry = new TransformRegistry();
        registry.register(rule("test.a", "sample/Target",
                bytes -> new byte[]{(byte) (bytes[0] + 1)}));
        registry.register(rule("test.b", "sample/Target",
                bytes -> new byte[]{(byte) (bytes[0] + 1)}));

        VoxelCoreTransformer transformer = new VoxelCoreTransformer(registry);
        byte[] result = transformer.transform(
                null, null, "sample/Target", null, null, new byte[]{40});

        check(result != null && result.length == 1 && result[0] == 42,
                "rules must be applied in registration order");
    }

    private static void skipsClassesWithoutRules() {
        TransformRegistry registry = new TransformRegistry();
        registry.register(rule("test.only-target", "sample/Target", bytes -> new byte[]{1}));

        VoxelCoreTransformer transformer = new VoxelCoreTransformer(registry);
        byte[] result = transformer.transform(
                null, null, "sample/Unrelated", null, null, new byte[]{40});

        check(result == null, "unmatched classes must pass through untouched");
    }

    private static void abortsTheEntirePipelineWhenOneRuleFails() {
        TransformRegistry registry = new TransformRegistry();
        registry.register(rule("test.first", "sample/Target", bytes -> new byte[]{1}));
        registry.register(rule("test.failure", "sample/Target", bytes -> {
            throw new IllegalStateException("intentional test failure");
        }));

        VoxelCoreTransformer transformer = new VoxelCoreTransformer(registry);
        byte[] original = new byte[]{40};
        byte[] result = transformer.transform(
                null, null, "sample/Target", null, null, original);

        check(result == null,
                "a failed pipeline must return no transformation, not partial bytes");
        check(original[0] == 40, "the original input must remain unchanged");
    }

    private static ClassTransformRule rule(
            String id,
            String target,
            java.util.function.Function<byte[], byte[]> operation) {
        Objects.requireNonNull(operation, "operation");

        return new ClassTransformRule() {
            @Override
            public String id() {
                return id;
            }

            @Override
            public String targetClassInternalName() {
                return target;
            }

            @Override
            public byte[] transform(byte[] originalClassBytes) {
                return operation.apply(originalClassBytes);
            }
        };
    }

    private static void expectThrows(
            Class<? extends Throwable> expectedType,
            Runnable operation) {
        try {
            operation.run();
        } catch (Throwable actual) {
            if (expectedType.isInstance(actual)) {
                return;
            }
            throw new AssertionError(
                    "expected " + expectedType.getName() + " but got " + actual, actual);
        }

        throw new AssertionError("expected exception " + expectedType.getName());
    }

    private static void check(boolean condition, String message) {
        if (!condition) {
            throw new AssertionError(message);
        }
    }
}
