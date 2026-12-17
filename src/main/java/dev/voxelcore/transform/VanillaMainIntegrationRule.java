package dev.voxelcore.transform;

import java.lang.classfile.ClassHierarchyResolver;

/**
 * Client entry point rule for Minecraft 26.3:
 * {@code net.minecraft.client.main.Main#main}.
 */
public final class VanillaMainIntegrationRule extends EntryPointRule {
    public static final String TARGET = "net/minecraft/client/main/Main";

    public VanillaMainIntegrationRule() {
        super("voxelcore.vanilla.client-main", TARGET);
    }

    public VanillaMainIntegrationRule(ClassHierarchyResolver resolver) {
        super("voxelcore.vanilla.client-main", TARGET, resolver);
    }
}
