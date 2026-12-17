package dev.voxelcore.verification;

import dev.voxelcore.api.module.ModuleDescriptor;
import dev.voxelcore.api.transform.ClassTransformRule;
import dev.voxelcore.runtime.module.ModuleGraph;
import dev.voxelcore.transform.TransformRegistry;
import dev.voxelcore.transform.VoxelCoreTransformer;

import java.util.List;
import java.util.Objects;
import java.util.function.Function;

public final class CoreInvariantChecks {
    private CoreInvariantChecks() {
    }

    public static void main(String[] args) {
        preservesRuleRegistrationOrder();
        rejectsDuplicateRuleIdentifiers();
        rejectsDottedClassNames();
        rejectsBatchRegistrationAtomically();
        runsTransformationRulesAsAnOrderedPipeline();
        skipsClassesWithoutRules();
        abortsTheEntirePipelineWhenOneRuleFails();

        ordersModulesDependencyFirst();
        producesStableModuleOrder();
        rejectsDuplicateModuleIds();
        rejectsMissingModuleDependencies();
        rejectsModuleDependencyCycles();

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

    private static void rejectsBatchRegistrationAtomically() {
        TransformRegistry registry = new TransformRegistry();
        registry.register(rule("test.existing", "sample/Existing", bytes -> bytes));

        expectThrows(IllegalArgumentException.class, () -> registry.registerAll(List.of(
                rule("test.new", "sample/New", bytes -> bytes),
                rule("test.existing", "sample/Other", bytes -> bytes))));

        check(registry.ruleCount() == 1, "a failed batch must not commit any rule");
        check(registry.rulesFor("sample/New").isEmpty(),
                "rules preceding a failed batch entry must also be rolled back");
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

        check(result == null, "failed pipelines must not return partial bytes");
        check(original[0] == 40, "the original input must remain unchanged");
    }

    private static void ordersModulesDependencyFirst() {
        List<ModuleDescriptor> result = ModuleGraph.resolve(List.of(
                new ModuleDescriptor("renderer", "0.1.0", List.of("base", "lighting")),
                new ModuleDescriptor("lighting", "0.1.0", List.of("base")),
                new ModuleDescriptor("base", "0.1.0")));

        check(result.stream().map(ModuleDescriptor::id).toList()
                        .equals(List.of("base", "lighting", "renderer")),
                "dependencies must initialize before dependents");
    }

    private static void producesStableModuleOrder() {
        ModuleDescriptor base = new ModuleDescriptor("base", "0.1.0");
        ModuleDescriptor input = new ModuleDescriptor("input", "0.1.0");
        ModuleDescriptor renderer =
                new ModuleDescriptor("renderer", "0.1.0", List.of("base"));

        List<String> first = ModuleGraph.resolve(List.of(renderer, input, base))
                .stream().map(ModuleDescriptor::id).toList();
        List<String> second = ModuleGraph.resolve(List.of(base, renderer, input))
                .stream().map(ModuleDescriptor::id).toList();

        check(first.equals(second), "input order must not affect independent modules");
    }

    private static void rejectsDuplicateModuleIds() {
        expectThrows(IllegalArgumentException.class, () -> ModuleGraph.resolve(List.of(
                new ModuleDescriptor("renderer", "0.1.0"),
                new ModuleDescriptor("renderer", "0.2.0"))));
    }

    private static void rejectsMissingModuleDependencies() {
        expectThrows(IllegalArgumentException.class, () -> ModuleGraph.resolve(List.of(
                new ModuleDescriptor("renderer", "0.1.0", List.of("missing")))));
    }

    private static void rejectsModuleDependencyCycles() {
        expectThrows(IllegalArgumentException.class, () -> ModuleGraph.resolve(List.of(
                new ModuleDescriptor("alpha", "0.1.0", List.of("beta")),
                new ModuleDescriptor("beta", "0.1.0", List.of("gamma")),
                new ModuleDescriptor("gamma", "0.1.0", List.of("alpha")))));
    }

    private static ClassTransformRule rule(
            String id,
            String target,
            Function<byte[], byte[]> operation) {
        Objects.requireNonNull(operation, "operation");
        return new ClassTransformRule() {
            @Override public String id() { return id; }
            @Override public String targetClassInternalName() { return target; }
            @Override public byte[] transform(byte[] bytes) { return operation.apply(bytes); }
        };
    }

    private static void expectThrows(Class<? extends Throwable> expected, Runnable operation) {
        try {
            operation.run();
        } catch (Throwable actual) {
            if (expected.isInstance(actual)) {
                return;
            }
            throw new AssertionError("expected " + expected.getName() + " but got " + actual, actual);
        }
        throw new AssertionError("expected exception " + expected.getName());
    }

    private static void check(boolean condition, String message) {
        if (!condition) {
            throw new AssertionError(message);
        }
    }
}
