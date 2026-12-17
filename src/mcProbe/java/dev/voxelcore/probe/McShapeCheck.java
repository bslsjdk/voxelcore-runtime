package dev.voxelcore.probe;

import dev.voxelcore.transform.VanillaMainIntegrationRule;

import java.lang.classfile.ClassFile;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.zip.ZipEntry;
import java.util.zip.ZipFile;

/**
 * Applies the vanilla entry rule to the real Minecraft client jar and verifies
 * the transformed class. This proves the rule shape still matches the exact
 * game build instead of only a synthetic fixture.
 */
public final class McShapeCheck {
    private static final String ENTRY = "net/minecraft/client/main/Main.class";

    private McShapeCheck() {
    }

    public static void main(String[] args) throws Exception {
        if (args.length != 1) {
            throw new IllegalArgumentException("usage: McShapeCheck <minecraft-client.jar>");
        }
        Path jar = Path.of(args[0]).toAbsolutePath();
        if (!Files.isRegularFile(jar)) {
            throw new IllegalArgumentException("client jar not found: " + jar);
        }

        byte[] original;
        try (ZipFile zip = new ZipFile(jar.toFile())) {
            ZipEntry entry = zip.getEntry(ENTRY);
            if (entry == null) {
                throw new IllegalStateException("client jar has no " + ENTRY);
            }
            original = zip.getInputStream(entry).readAllBytes();
        }

        byte[] transformed = new VanillaMainIntegrationRule().transform(original);
        if (transformed == null || transformed.length <= original.length) {
            throw new IllegalStateException(
                    "vanilla entry hook did not add the startup call; sizes "
                            + original.length + " -> "
                            + (transformed == null ? -1 : transformed.length));
        }

        var errors = ClassFile.of().verify(transformed);
        if (!errors.isEmpty()) {
            throw new IllegalStateException("transformed Main failed verification: " + errors);
        }

        System.out.println("VOXELCORE_MC_SHAPE_OK bytes=" + original.length
                + " -> " + transformed.length + " jar=" + jar.getFileName());
    }
}
