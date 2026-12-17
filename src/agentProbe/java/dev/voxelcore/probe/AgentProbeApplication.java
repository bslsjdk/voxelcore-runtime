package dev.voxelcore.probe;

import dev.voxelcore.bootstrap.VoxelCoreAgent;
import dev.voxelcore.transform.ClassTransformRule;

import java.lang.classfile.ClassFile;
import java.lang.classfile.ClassTransform;
import java.lang.classfile.instruction.ConstantInstruction;
import java.util.List;
import java.util.concurrent.atomic.AtomicBoolean;

/**
 * Runs in a child JVM started with the built VoxelCore agent JAR.
 */
public final class AgentProbeApplication {
    private static final String TARGET =
            "dev/voxelcore/probe/AgentProbeTarget";

    private AgentProbeApplication() {
    }

    public static void main(String[] args) throws Exception {
        require(VoxelCoreAgent.isActive(),
                "premain must complete before the application main method");

        VoxelCoreAgent.transformations().register(new MarkerReplacementRule());
        require(VoxelCoreAgent.transformations().ruleCount() == 1,
                "the probe transformation rule must be registered");

        // Do not reference AgentProbeTarget before this point: it must be
        // transformed before the JVM defines it.
        Class<?> target = Class.forName(
                "dev.voxelcore.probe.AgentProbeTarget",
                true,
                ClassLoader.getSystemClassLoader());

        String actual = (String) target.getMethod("marker").invoke(null);
        require("INJECTED".equals(actual),
                "expected transformed method result, got: " + actual);

        System.out.println("VOXELCORE_AGENT_SMOKE_OK");
    }

    private static void require(boolean condition, String message) {
        if (!condition) {
            throw new AssertionError(message);
        }
    }

    private static final class MarkerReplacementRule implements ClassTransformRule {
        @Override
        public String id() {
            return "probe.replace-marker";
        }

        @Override
        public String targetClassInternalName() {
            return TARGET;
        }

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
                throw new IllegalStateException(
                        "the probe method's expected string constant was not found");
            }

            List<VerifyError> verificationErrors = classFile.verify(transformed);
            if (!verificationErrors.isEmpty()) {
                throw new IllegalStateException(
                        "transformed class failed verification: " + verificationErrors);
            }

            return transformed;
        }
    }
}
