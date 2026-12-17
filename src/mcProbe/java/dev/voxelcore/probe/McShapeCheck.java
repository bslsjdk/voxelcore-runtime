package dev.voxelcore.probe;

import dev.voxelcore.api.transform.ClassTransformRule;
import dev.voxelcore.transform.VanillaMainIntegrationRule;
import dev.voxelcore.transform.VanillaServerMainIntegrationRule;

import java.io.InputStream;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.zip.ZipEntry;
import java.util.zip.ZipFile;

/**
 * Applies the entry point rules to the real Minecraft 26.3 client and server
 * jars and checks the results structurally.
 *
 * <p>The check confirms three things on the actual game build: the rule's
 * method shape still matches the game's {@code main}, the transformed class is
 * larger (a call was inserted), and the transformed constant pool now
 * references {@code VoxelCoreAgent.onGameMainEnter()V}. Full JVM verification
 * needs every referenced library type, which is not available outside a game
 * launch.</p>
 *
 * <p>Usage: {@code McShapeCheck [path/to/26.3.jar]}. Without an argument the
 * client and server jars are resolved from the official Mojang version
 * manifest and cached under {@code build/mc-cache}.</p>
 */
public final class McShapeCheck {
    private static final String VERSION = "26.3";
    private static final String MANIFEST =
            "https://piston-meta.mojang.com/mc/game/version_manifest_v2.json";
    private static final Pattern CLIENT_URL = Pattern.compile(
            "\"client\"\\s*:\\s*\\{\\s*\"sha1\"\\s*:\\s*\"[0-9a-f]+\"\\s*,\\s*\"size\"\\s*:\\s*\\d+\\s*,\\s*\"url\"\\s*:\\s*\"(https://[^\"]+)\"");
    private static final Pattern SERVER_URL = Pattern.compile(
            "\"server\"\\s*:\\s*\\{\\s*\"sha1\"\\s*:\\s*\"[0-9a-f]+\"\\s*,\\s*\"size\"\\s*:\\s*\\d+\\s*,\\s*\"url\"\\s*:\\s*\"(https://[^\"]+)\"");

    private McShapeCheck() {
    }

    public static void main(String[] args) throws Exception {
        if (args.length >= 2) {
            checkClientJar(Path.of(args[0]).toAbsolutePath());
            checkServerJar(Path.of(args[1]).toAbsolutePath());
        } else {
            Path cache = Path.of("build/mc-cache").toAbsolutePath();
            checkClientJar(downloadClientJar(cache.resolve(VERSION + "-client.jar")));
            checkServerJar(downloadServerJar(cache.resolve(VERSION + "-server.jar")));
        }
        System.out.println("VOXELCORE_MC_SHAPE_OK version=" + VERSION);
    }

    private static void checkClientJar(Path jar) throws Exception {
        checkEntry(jar, "net/minecraft/client/main/Main.class",
                new VanillaMainIntegrationRule(), false);
    }

    private static void checkServerJar(Path jar) throws Exception {
        checkEntry(jar, "META-INF/versions/" + VERSION + "/server-" + VERSION
                        + ".jar!net/minecraft/server/Main.class",
                new VanillaServerMainIntegrationRule(), true);
    }

    private static void checkEntry(
            Path jar, String entryPath, ClassTransformRule rule, boolean bundled)
            throws Exception {
        byte[] original = readEntry(jar, entryPath, bundled);
        if (original == null) {
            throw new IllegalStateException("jar has no " + entryPath);
        }

        if (hasCallbackReference(original)) {
            throw new IllegalStateException(
                    "unmodified entry already references the VoxelCore callback: " + entryPath);
        }

        byte[] transformed = rule.transform(original);
        if (transformed == null || transformed.length <= original.length) {
            throw new IllegalStateException(
                    "entry hook did not add the startup call for " + rule.id()
                            + "; sizes " + original.length + " -> "
                            + (transformed == null ? -1 : transformed.length));
        }
        if (!hasCallbackReference(transformed)) {
            throw new IllegalStateException(
                    "transformed entry has no reference to "
                            + "VoxelCoreAgent.onGameMainEnter()V: " + rule.id());
        }

        System.out.println("VOXELCORE_MC_SHAPE_ENTRY_OK rule=" + rule.id()
                + " bytes=" + original.length + " -> " + transformed.length
                + " jar=" + jar.getFileName());
    }

    private static byte[] readEntry(Path jar, String entryPath, boolean bundled)
            throws Exception {
        try (ZipFile outer = new ZipFile(jar.toFile())) {
            if (!bundled) {
                ZipEntry entry = outer.getEntry(entryPath);
                return entry == null ? null : outer.getInputStream(entry).readAllBytes();
            }
            int separator = entryPath.indexOf('!');
            String innerJarPath = entryPath.substring(0, separator);
            String innerEntry = entryPath.substring(separator + 1);
            ZipEntry innerJar = outer.getEntry(innerJarPath);
            if (innerJar == null) {
                return null;
            }
            Path temp = Files.createTempFile("voxelcore-server", ".jar");
            try {
                Files.write(temp, outer.getInputStream(innerJar).readAllBytes());
                try (ZipFile inner = new ZipFile(temp.toFile())) {
                    ZipEntry entry = inner.getEntry(innerEntry);
                    return entry == null ? null : inner.getInputStream(entry).readAllBytes();
                }
            } finally {
                Files.deleteIfExists(temp);
            }
        }
    }

    /**
     * Checks the class file constant pool for a Methodref to
     * {@code dev/voxelcore/bootstrap/VoxelCoreAgent.onGameMainEnter()V}.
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
                            StandardCharsets.UTF_8);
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
                    && "onGameMainEnter".equals(name)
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
        return download(target, CLIENT_URL, "client");
    }

    private static Path downloadServerJar(Path target) throws Exception {
        if (Files.isRegularFile(target) && Files.size(target) > 40_000_000L) {
            return target;
        }
        return download(target, SERVER_URL, "server");
    }

    private static Path download(Path target, Pattern urlPattern, String kind)
            throws Exception {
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
        Matcher jarUrl = urlPattern.matcher(metadata);
        if (!jarUrl.find()) {
            throw new IllegalStateException(
                    "version metadata has no " + kind + " download url");
        }
        String url = jarUrl.group(1);
        System.out.println("Downloading Minecraft " + VERSION + " " + kind
                + " jar from " + url);

        HttpRequest request = HttpRequest.newBuilder(URI.create(url))
                .timeout(Duration.ofMinutes(5))
                .GET()
                .build();
        HttpResponse<Path> response = client.send(
                request, HttpResponse.BodyHandlers.ofFile(target));
        if (response.statusCode() != 200) {
            Files.deleteIfExists(target);
            throw new IllegalStateException(kind + " jar download failed: HTTP "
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
