package dev.voxelcore.probe;

import dev.voxelcore.transform.VanillaMainIntegrationRule;

import java.lang.classfile.ClassFile;
import java.lang.classfile.ClassHierarchyResolver;
import java.lang.classfile.ClassHierarchyResolver.ClassHierarchyInfo;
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
 * verifies the transformed class. This proves the rule shape still matches the
 * exact game build instead of only a synthetic fixture.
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
    private static final Pattern CLIENT_URL =
            Pattern.compile("\"client\"\\s*:\\s*\\{\\s*\"sha1\"\\s*:\\s*\"[0-9a-f]+\"\\s*,\\s*\"size\"\\s*:\\s*\\d+\\s*,\\s*\"url\"\\s*:\\s*\"(https://[^\"]+)\"");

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

        byte[] transformed = new VanillaMainIntegrationRule().transform(original);
        if (transformed == null || transformed.length <= original.length) {
            throw new IllegalStateException(
                    "vanilla entry hook did not add the startup call; sizes "
                            + original.length + " -> "
                            + (transformed == null ? -1 : transformed.length));
        }

        ClassHierarchyResolver resolver = jarHierarchyResolver(jar);
        var errors = ClassFile.of(ClassFile.ClassHierarchyResolverOption.of(resolver))
                .verify(transformed);
        if (!errors.isEmpty()) {
            throw new IllegalStateException("transformed Main failed verification: " + errors);
        }

        System.out.println("VOXELCORE_MC_SHAPE_OK bytes=" + original.length
                + " -> " + transformed.length + " jar=" + jar.getFileName());
    }

    /**
     * Resolves class hierarchy information for verification from the client
     * jar itself, so verification works without the game on the class path.
     */
    private static ClassHierarchyResolver jarHierarchyResolver(Path jar) throws Exception {
        ZipFile zip = new ZipFile(jar.toFile());
        return ClassHierarchyResolver.ofResourceParsing(desc -> {
            String name = desc.descriptorString();
            if (name.startsWith("L") && name.endsWith(";")) {
                name = name.substring(1, name.length() - 1);
            }
            ZipEntry entry = zip.getEntry(name + ".class");
            if (entry == null) {
                return null;
            }
            try {
                return zip.getInputStream(entry);
            } catch (Exception failure) {
                throw new IllegalStateException(
                        "cannot read class file for " + name, failure);
            }
        }).orElse(ClassHierarchyResolver.defaultResolver()).cached();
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
