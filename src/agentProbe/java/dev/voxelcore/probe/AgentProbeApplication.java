package dev.voxelcore.probe;

import dev.voxelcore.api.module.VoxelCoreModule;
import dev.voxelcore.api.transform.ClassTransformRule;
import dev.voxelcore.bootstrap.VoxelCoreAgent;

import java.lang.classfile.ClassFile;
import java.nio.file.Files;
import java.nio.file.Path;
import java.lang.classfile.ClassTransform;
import java.lang.classfile.instruction.ConstantInstruction;
import java.util.List;
import java.util.concurrent.atomic.AtomicBoolean;

public final class AgentProbeApplication {
    private static final String TARGET = "dev/voxelcore/probe/AgentProbeTarget";

    private AgentProbeApplication() {
    }

    public static void main(String[] args) throws Exception {
        require(VoxelCoreAgent.isActive(),
                "premain must complete before the application main method");

        int initialRuleCount = VoxelCoreAgent.transformations().ruleCount();
        VoxelCoreAgent.transformations().register(new MarkerReplacementRule());
        require(VoxelCoreAgent.transformations().ruleCount() == initialRuleCount + 1,
                "the test transformation rule must be registered");

        Class<?> target = Class.forName(
                "dev.voxelcore.probe.AgentProbeTarget",
                true,
                ClassLoader.getSystemClassLoader());
        String actual = (String) target.getMethod("marker").invoke(null);
        require("INJECTED".equals(actual),
                "expected transformed method result, got: " + actual);

        verifyVanillaMainHandoff();
        verifyServerMainHandoffIsIdempotent();
        verifyFabricKnotHandoff();
        verifyModuleDiscoveryAndTransformation();
        verifyJfrProfileDump();

        System.out.println("VOXELCORE_AGENT_SMOKE_OK");
    }

    private static void verifyVanillaMainHandoff() throws Exception {
        Class<?> mainType = Class.forName(
                "net.minecraft.client.main.Main",
                true,
                ClassLoader.getSystemClassLoader());
        mainType.getMethod("main", String[].class)
                .invoke(null, (Object) new String[0]);

        require(VoxelCoreAgent.isVanillaRuntimeReady(),
                "the transformed Minecraft Main.main head hook must initialize VoxelCore");
        require(VoxelCoreAgent.loadedModuleCount() == 1,
                "the probe module JAR must be discovered from the vanilla entry point");
        require(VoxelCoreAgent.gameClassLoader() == ClassLoader.getSystemClassLoader(),
                "vanilla entry must retain the system class loader");
    }

    private static void verifyServerMainHandoffIsIdempotent() throws Exception {
        Class<?> serverMain = Class.forName(
                "net.minecraft.server.Main",
                true,
                ClassLoader.getSystemClassLoader());
        serverMain.getMethod("main", String[].class)
                .invoke(null, (Object) new String[0]);

        require(VoxelCoreAgent.isVanillaRuntimeReady(),
                "the server entry hook must share the vanilla runtime flag");
        require(VoxelCoreAgent.loadedModuleCount() == 1,
                "module initialization must happen exactly once per JVM");
    }

    private static void verifyFabricKnotHandoff() throws Exception {
        Class<?> knotType = Class.forName(
                "net.fabricmc.loader.impl.launch.knot.Knot",
                true,
                ClassLoader.getSystemClassLoader());
        Object knot = knotType.getConstructor().newInstance();

        ClassLoader targetLoader = (ClassLoader) knotType
                .getMethod("init", String[].class)
                .invoke(knot, (Object) new String[0]);

        require(VoxelCoreAgent.isFabricRuntimeReady(),
                "the transformed Knot.init return hook must initialize VoxelCore");
        require(VoxelCoreAgent.gameClassLoader() == targetLoader,
                "VoxelCore must retain the target game class loader");
    }

    private static void verifyModuleDiscoveryAndTransformation() throws Exception {
        require(VoxelCoreAgent.loadedModuleCount() == 1,
                "the probe module JAR must be discovered and initialized");

        ClassLoader moduleLoader = VoxelCoreAgent.moduleClassLoader();
        require(moduleLoader != null, "the module class loader must be retained");
        require(moduleLoader.loadClass(VoxelCoreModule.class.getName()) == VoxelCoreModule.class,
                "module and agent must share one VoxelCore API class identity");

        Class<?> target = Class.forName(
                "dev.voxelcore.probe.ModuleTarget",
                true,
                ClassLoader.getSystemClassLoader());
        String actual = (String) target.getMethod("marker").invoke(null);
        require("AFTER".equals(actual),
                "the loaded module's transformation rule must change BEFORE to AFTER");
    }

    private static void verifyJfrProfileDump() throws Exception {
        String target = System.getProperty("voxelcore.jfr");
        require(target != null && !target.isBlank(),
                "the smoke test must configure -Dvoxelcore.jfr");
        Path output = Path.of(target).toAbsolutePath();
        VoxelCoreAgent.dumpProfile();
        require(Files.isRegularFile(output),
                "dumping the profile must create " + output);
        require(Files.size(output) > 0,
                "the dumped profile must not be empty");
    }

    private static void require(boolean condition, String message) {
        if (!condition) {
            throw new AssertionError(message);
        }
    }

    private static final class MarkerReplacementRule implements ClassTransformRule {
        @Override public String id() { return "probe.replace-marker"; }
        @Override public String targetClassInternalName() { return TARGET; }

        @Override
        public byte[] transform(byte[] originalClassBytes) {
            ClassFile classFile = ClassFile.of();
            AtomicBoolean changed = new AtomicBoolean();

            ClassTransform transform = ClassTransform.transformingMethodBodies(
                    method -> method.methodName().stringValue().equals("marker"),
                    (builder, element) -> {
                        if (element instanceof ConstantInstruction constant
                                && "ORIGINAL".equals(constant.constantValue())) {
                            builder.ldc("INJECTED");
                            changed.set(true);
                        } else {
                            builder.with(element);
                        }
                    });

            byte[] transformed = classFile.transformClass(
                    classFile.parse(originalClassBytes), transform);
            if (!changed.get()) {
                throw new IllegalStateException("probe string constant was not found");
            }

            List<VerifyError> errors = classFile.verify(transformed);
            if (!errors.isEmpty()) {
                throw new IllegalStateException(
                        "transformed probe class failed verification: " + errors);
            }
            return transformed;
        }
    }
}
