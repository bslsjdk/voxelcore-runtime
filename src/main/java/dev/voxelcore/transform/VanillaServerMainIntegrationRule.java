package dev.voxelcore.transform;

import java.lang.classfile.ClassHierarchyResolver;

/**
 * Dedicated server entry point rule for Minecraft 26.3:
 * {@code net.minecraft.server.Main#main}.
 */
public final class VanillaServerMainIntegrationRule extends EntryPointRule {
    public static final String TARGET = "net/minecraft/server/Main";

    public VanillaServerMainIntegrationRule() {
        super("voxelcore.vanilla.server-main", TARGET);
    }

    public VanillaServerMainIntegrationRule(
            String ruleId, String targetClass, ClassHierarchyResolver resolver) {
        super(ruleId, targetClass, resolver);
    }
}
