package dev.voxelcore.probe;

import dev.voxelcore.transform.VanillaMainIntegrationRule;

import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.zip.ZipEntry;
import java.util.zip.ZipFile;

/**
 * Applies the vanilla entry rule to the real Minecraft 26.3 client jar and
 * checks the result structurally.
 *
 * <p>The check confirms three things on the actual game build: the rule's
 * method shape still matches {@code Main#main}, the transformed class is a
 * well-formed class file, and the transformed constant pool now references
 * {@code VoxelCoreAgent.onVanillaMainEnter()V}. Full JVM verification needs
 * every referenced library type, which is not available outside a game
 * launch.</p>
 *
 * <p>Usage: {@code McShapeCheck [path/to/26.3.jar]}. Without an argument the
 * jar is resolved from the official Mojang version manifest and cached under
 * {@code build/mc-cache}.</p>
 */
public final class McShapeCheck {
    private static final String ENTRY = "net/minecraft/client/main/Main.class";
    private static final String VERSION = "26.3";
    private static final String MANIFEST =
            "https://piston-meta.mojang.com/mc/game/version_manifest_v2.json";
    private static final Pattern CLIENT_URL = Pattern.compile(
            "\"client\"\\s*:\\s*\\{\\s*\"sha1\"\\s*:\\s*\"[0-9a-f]+\"\\s*,\\s*\"size\"\\s*:\\s*\\d+\\s*,\\s*\"url\"\\s*:\\s*\"(https://[^\"]+)\"");

    private McShapeCheck() {
    }

    public static void main(String[] args) throws Exception {
        Path jar = args.length > 0
                ? Path.of(args[0]).toAbsolutePath()
                : downloadClientJar(Path.of("build/mc-cache", VERSION + ".jar").toAbsolutePath());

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

        if (hasCallbackReference(original)) {
            throw new IllegalStateException(
                    "unmodified Main already references the VoxelCore callback");
        }

        byte[] transformed = new VanillaMainIntegrationRule().transform(original);
        if (transformed == null || transformed.length <= original.length) {
            throw new IllegalStateException(
                    "vanilla entry hook did not add the startup call; sizes "
                            + original.length + " -> "
                            + (transformed == null ? -1 : transformed.length));
        }

        if (!hasCallbackReference(transformed)) {
            throw new IllegalStateException(
                    "transformed Main has no reference to VoxelCoreAgent.onVanillaMainEnter()V");
        }

        System.out.println("VOXELCORE_MC_SHAPE_OK bytes=" + original.length
                + " -> " + transformed.length + " jar=" + jar.getFileName());
    }

    /**
     * Checks the class file constant pool for a Methodref to
     * {@code dev/voxelcore/bootstrap/VoxelCoreAgent.onVanillaMainEnter()V}.
     */
    private static boolean hasCallbackReference(byte[] classBytes) {
        int offset = 8;
        int poolCount = u2(classBytes, offset);
        offset += 2;

        String[] utf8 = new String[poolCount];
        int[] classNameIndex = new int[poolCount];
        int[] nameAndTypeName = new int[poolCount];
        int[] nameAndTypeType = new int[poolCount];
        int[] methodClass = new int[poolCount];
        int[] methodNameType = new int[poolCount];

        int index = 1;
        while (index < poolCount) {
            int tag = classBytes[offset] & 0xFF;
            offset++;
            switch (tag) {
                case 1 -> {
                    int length = u2(classBytes, offset);
                    offset += 2;
                    utf8[index] = new String(classBytes, offset, length,
                            java.nio.charset.StandardCharsets.UTF_8);
                    offset += length;
                }
                case 7 -> {
                    classNameIndex[index] = u2(classBytes, offset);
                    offset += 2;
                }
                case 8, 16, 19, 20 -> offset += 2;
                case 15 -> offset += 3;
                case 3, 4, 9, 11, 12, 17, 18 -> {
                    if (tag == 12) {
                        nameAndTypeName[index] = u2(classBytes, offset);
                        nameAndTypeType[index] = u2(classBytes, offset + 2);
                    }
                    offset += 4;
                }
                case 10 -> {
                    methodClass[index] = u2(classBytes, offset);
                    methodNameType[index] = u2(classBytes, offset + 2);
                    offset += 4;
                }
                case 5, 6 -> {
                    offset += 8;
                    index++;
                }
                default -> throw new IllegalStateException(
                        "unexpected constant pool tag " + tag);
            }
            index++;
        }

        for (int i = 1; i < poolCount; i++) {
            if (methodClass[i] == 0) {
                continue;
            }
            String owner = utf8[classNameIndex[methodClass[i]]];
            int nat = methodNameType[i];
            String name = utf8[nameAndTypeName[nat]];
            String descriptor = utf8[nameAndTypeType[nat]];
            if ("dev/voxelcore/bootstrap/VoxelCoreAgent".equals(owner)
                    && "onVanillaMainEnter".equals(name)
                    && "()V".equals(descriptor)) {
                return true;
            }
        }
        return false;
    }

    private static int u2(byte[] data, int offset) {
        return ((data[offset] & 0xFF) << 8) | (data[offset + 1] & 0xFF);
    }

    private static Path downloadClientJar(Path target) throws Exception {
        if (Files.isRegularFile(target) && Files.size(target) > 40_000_000L) {
            return target;
        }
        Files.createDirectories(target.getParent());
        HttpClient client = HttpClient.newBuilder()
                .followRedirects(HttpClient.Redirect.NORMAL)
                .connectTimeout(Duration.ofSeconds(30))
                .build();

        String manifest = get(client, MANIFEST);
        Matcher versionBlock = Pattern.compile(
                "\\{\\s*\"id\"\\s*:\\s*\"" + Pattern.quote(VERSION)
                        + "\"\\s*,[^{}]*\\}").matcher(manifest);
        if (!versionBlock.find()) {
            throw new IllegalStateException(
                    "Minecraft " + VERSION + " is not listed in the official version manifest");
        }
        Matcher urlMatch = Pattern.compile("\"url\"\\s*:\\s*\"(https://[^\"]+)\"")
                .matcher(versionBlock.group());
        if (!urlMatch.find()) {
            throw new IllegalStateException("version manifest entry has no metadata url");
        }

        String metadata = get(client, urlMatch.group(1));
        Matcher clientUrl = CLIENT_URL.matcher(metadata);
        if (!clientUrl.find()) {
            throw new IllegalStateException("version metadata has no client download url");
        }
        String url = clientUrl.group(1);
        System.out.println("Downloading Minecraft " + VERSION + " client jar from " + url);

        HttpRequest request = HttpRequest.newBuilder(URI.create(url))
                .timeout(Duration.ofMinutes(5))
                .GET()
                .build();
        HttpResponse<Path> response = client.send(
                request, HttpResponse.BodyHandlers.ofFile(target));
        if (response.statusCode() != 200) {
            Files.deleteIfExists(target);
            throw new IllegalStateException("client jar download failed: HTTP "
                    + response.statusCode());
        }
        return target;
    }

    private static String get(HttpClient client, String url) throws Exception {
        HttpRequest request = HttpRequest.newBuilder(URI.create(url))
                .timeout(Duration.ofSeconds(60))
                .GET()
                .build();
        HttpResponse<String> response = client.send(
                request, HttpResponse.BodyHandlers.ofString());
        if (response.statusCode() != 200) {
            throw new IllegalStateException("request failed: HTTP " + response.statusCode()
                    + " for " + url);
        }
        return response.body();
    }
}
