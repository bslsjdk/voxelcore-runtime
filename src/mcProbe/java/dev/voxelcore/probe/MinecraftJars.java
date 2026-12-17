package dev.voxelcore.probe;

import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Resolves Minecraft 26.3 client and server jars from the official Mojang
 * version manifest and caches them on disk.
 */
public final class MinecraftJars {
    public static final String VERSION = "26.3";
    private static final String MANIFEST =
            "https://piston-meta.mojang.com/mc/game/version_manifest_v2.json";
    private static final Pattern CLIENT_URL = Pattern.compile(
            "\"client\"\\s*:\\s*\\{\\s*\"sha1\"\\s*:\\s*\"[0-9a-f]+\"\\s*,\\s*\"size\"\\s*:\\s*\\d+\\s*,\\s*\"url\"\\s*:\\s*\"(https://[^\"]+)\"");
    private static final Pattern SERVER_URL = Pattern.compile(
            "\"server\"\\s*:\\s*\\{\\s*\"sha1\"\\s*:\\s*\"[0-9a-f]+\"\\s*,\\s*\"size\"\\s*:\\s*\\d+\\s*,\\s*\"url\"\\s*:\\s*\"(https://[^\"]+)\"");

    private MinecraftJars() {
    }

    public static Path clientJar(Path cacheDirectory) throws Exception {
        return resolve(cacheDirectory.resolve(VERSION + "-client.jar"), CLIENT_URL, "client");
    }

    public static Path serverJar(Path cacheDirectory) throws Exception {
        return resolve(cacheDirectory.resolve(VERSION + "-server.jar"), SERVER_URL, "server");
    }

    private static Path resolve(Path target, Pattern urlPattern, String kind)
            throws Exception {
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
