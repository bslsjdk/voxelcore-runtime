package dev.voxelcore.probe.module;

import dev.voxelcore.api.module.ModuleDescriptor;
import dev.voxelcore.api.module.VoxelCoreContext;
import dev.voxelcore.api.module.VoxelCoreModule;
import dev.voxelcore.transform.ClassTransformRule;

import java.lang.classfile.ClassFile;
import java.lang.classfile.ClassTransform;
import java.lang.classfile.instruction.ConstantInstruction;
import java.util.concurrent.atomic.AtomicBoolean;

/**
 * Test module packaged separately from the agent and loaded through the
 * VoxelCore module class loader.
 */
public final class ProbeVoxelCoreModule implements VoxelCoreModule {
    @Override
    public ModuleDescriptor descriptor() {
        return new ModuleDescriptor("probe-module", "0.1.0");
    }

    @Override
    public void onInitialize(VoxelCoreContext context) {
        if (!context.gameClassLoader().getClass().getName().equals(
                "net.fabricmc.loader.impl.launch.knot.Knot$FakeGameClassLoader")) {
            throw new IllegalStateException("module did not receive the target loader");
        }

        context.transformations().register(new ModuleTargetRule());
    }

    private static final class ModuleTargetRule implements ClassTransformRule {
        @Override
        public String id() {
            return "probe-module.replace-marker";
        }

        @Override
        public String targetClassInternalName() {
            return "dev/voxelcore/probe/ModuleTarget";
        }

        @Override
        public byte[] transform(byte[] originalClassBytes) {
            ClassFile classFile = ClassFile.of();
            AtomicBoolean changed = new AtomicBoolean();

            ClassTransform transform = ClassTransform.transformingMethodBodies(
                    method -> method.methodName().stringValue().equals("marker"),
                    (builder, element) -> {
                        if (element instanceof ConstantInstruction constant
                                && "BEFORE".equals(constant.constantValue())) {
                            builder.ldc("AFTER");
                            changed.set(true);
                        } else {
                            builder.with(element);
                        }
                    });

            byte[] transformed = classFile.transformClass(
                    classFile.parse(originalClassBytes), transform);
            if (!changed.get()) {
                throw new IllegalStateException("module target marker was not found");
            }
            return transformed;
        }
    }
}
