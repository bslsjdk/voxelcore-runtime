package dev.voxelcore.probe;

import java.io.BufferedReader;
import java.io.BufferedWriter;
import java.io.InputStreamReader;
import java.io.OutputStreamWriter;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.TimeUnit;

/**
 * Launches a real Minecraft 26.3 dedicated server with the VoxelCore agent
 * attached and verifies the startup hand-off and the JFR recording.
 *
 * <p>This is the only check that proves the agent works inside the actual
 * game process: the class is loaded by the server bundler's class loader,
 * the injected entry call runs, and a profile is written on shutdown.</p>
 *
 * <p>Usage: {@code ServerLiveCheck <agentJar> <serverJar> <runDir> <profile>}.
 */
public final class ServerLiveCheck {
    private static final long STARTUP_TIMEOUT_SECONDS = 300;

    private static final String END_OF_STREAM = "\u0000VOXELCORE-EOF";

    /**
     * How long the server keeps ticking after startup before it is asked to
     * stop. Sampling needs a window of real ticking to produce evidence; a
     * server that is stopped the moment it reports Done yields almost no
     * execution samples.
     */
    private static final long HOLD_SECONDS = Long.getLong("voxelcore.live.holdSeconds", 60L);

    private ServerLiveCheck() {
    }

    public static void main(String[] args) throws Exception {
        if (args.length != 4) {
            throw new IllegalArgumentException(
                    "usage: ServerLiveCheck <agentJar> <serverJar> <runDir> <profile>");
        }
        Path agentJar = Path.of(args[0]).toAbsolutePath();
        Path serverJar = Path.of(args[1]).toAbsolutePath();
        Path runDir = Path.of(args[2]).toAbsolutePath();
        Path profile = Path.of(args[3]).toAbsolutePath();

        if (!Files.isRegularFile(agentJar)) {
            throw new IllegalArgumentException("agent jar not found: " + agentJar);
        }
        if (!Files.isRegularFile(serverJar)) {
            throw new IllegalArgumentException("server jar not found: " + serverJar);
        }

        Files.createDirectories(runDir);
        Files.createDirectories(profile.getParent());
        Files.deleteIfExists(profile);
        Files.writeString(runDir.resolve("eula.txt"), "eula=true\n");
        Files.writeString(runDir.resolve("server.properties"), String.join("\n",
                "online-mode=false",
                "level-type=minecraft:flat",
                "generate-structures=false",
                "view-distance=4",
                "simulation-distance=4",
                "spawn-protection=0",
                "max-tick-time=-1",
                "pause-when-empty-seconds=0",
                "sync-chunk-writes=false",
                "level-seed=1337",
                "difficulty=normal",
                ""));

        List<String> command = new ArrayList<>();
        command.add(Path.of(System.getProperty("java.home"), "bin", "java").toString());
        command.add("-Xmx1G");
        command.add("-XX:+UseG1GC");
        command.add("-javaagent:" + agentJar);
        command.add("-Dvoxelcore.jfr=" + profile);
        command.add("-Dvoxelcore.debug.transform=true");
        // Server-side streaming benchmark: the chunk runner keeps a window of
        // forced tickets sliding over fresh terrain while the profile runs.
        // Speed mode "player" mirrors a creative sprint-flying player: about
        // 1.09 blocks/tick, one chunk every 15 ticks. The turbo mode (8 chunks
        // per 10 ticks) is opt-in via -Dvoxelcore.runner.speed=turbo.
        command.add("-Dvoxelcore.runner.enable=true");
        command.add("-Dvoxelcore.runner.speed=player");
        command.add("-Dvoxelcore.runner.radius=8");
        command.add("-Dvoxelcore.runner.step=1");
        command.add("-Dvoxelcore.runner.keep=12");
        command.add("-Dvoxelcore.runner.moveIntervalTicks=15");
        command.add("-Dvoxelcore.runner.telemetryIntervalTicks=100");
        command.add("-Dvoxelcore.runner.holdTicks=" + (HOLD_SECONDS * 20 - 100));
        command.add("-Dvoxelcore.runner.log=" + runDir.resolve("runner.log"));
        String optimizePalette = System.getProperty(
                "voxelcore.live.optimizePalette", "true");
        command.add("-Dvoxelcore.optimize.palette=" + optimizePalette);
        System.out.println("VOXELCORE_LIVE_AB optimizePalette=" + optimizePalette);
        command.add("-jar");
        command.add(serverJar.toString());
        command.add("nogui");

        ProcessBuilder builder = new ProcessBuilder(command)
                .directory(runDir.toFile())
                .redirectErrorStream(true);
        Process process = builder.start();

        Path logFile = runDir.resolve("server.log");
        List<String> lines = new ArrayList<>();
        boolean sawEntry = false;
        boolean sawDone = false;
        long stopAt = 0L;

        // A dedicated reader thread keeps the main loop free to enforce the
        // sampling window: readLine() would otherwise block until the server
        // happens to print something, and the delayed stop would never fire.
        java.util.concurrent.BlockingQueue<String> queue =
                new java.util.concurrent.LinkedBlockingQueue<>();
        Thread pump = new Thread(() -> {
            try (BufferedReader reader = new BufferedReader(
                    new InputStreamReader(process.getInputStream(),
                            StandardCharsets.UTF_8))) {
                String line;
                while ((line = reader.readLine()) != null) {
                    queue.put(line);
                }
            } catch (Exception ignored) {
                // The stream closes when the process exits.
            } finally {
                queue.offer(END_OF_STREAM);
            }
        }, "VoxelCore-Server-Output");
        pump.setDaemon(true);
        pump.start();

        try (BufferedWriter writer = new BufferedWriter(
                new OutputStreamWriter(process.getOutputStream(),
                        StandardCharsets.UTF_8))) {
            long deadline = System.nanoTime()
                    + Duration.ofSeconds(STARTUP_TIMEOUT_SECONDS).toNanos();
            boolean streamEnded = false;
            while (!streamEnded) {
                String line = queue.poll(200, TimeUnit.MILLISECONDS);
                if (line == null) {
                    if (System.nanoTime() > deadline && !sawDone) {
                        process.destroyForcibly();
                        throw new IllegalStateException(
                                "server did not reach Done within "
                                        + STARTUP_TIMEOUT_SECONDS + " seconds");
                    }
                    if (sawDone && stopAt != 0L
                            && System.nanoTime() >= stopAt) {
                        stopAt = 0L;
                        writer.write("stop");
                        writer.newLine();
                        writer.flush();
                    }
                    continue;
                }
                if (line == END_OF_STREAM) {
                    streamEnded = true;
                    continue;
                }
                lines.add(line);
                if (line.contains("[VoxelCore] game entry reached")) {
                    sawEntry = true;
                }
                if (line.contains("Done (") && !sawDone) {
                    sawDone = true;
                    stopAt = System.nanoTime()
                            + Duration.ofSeconds(HOLD_SECONDS).toNanos();
                }
                if (sawDone && stopAt != 0L && System.nanoTime() >= stopAt) {
                    stopAt = 0L;
                    writer.write("stop");
                    writer.newLine();
                    writer.flush();
                }
                if (System.nanoTime() > deadline && !sawDone) {
                    process.destroyForcibly();
                    throw new IllegalStateException(
                            "server did not reach Done within "
                                    + STARTUP_TIMEOUT_SECONDS + " seconds");
                }
            }
            if (!process.waitFor(120, TimeUnit.SECONDS)) {
                process.destroyForcibly();
                throw new IllegalStateException("server did not exit after stop");
            }
        } finally {
            Files.write(logFile, lines, StandardCharsets.UTF_8);
        }

        for (String line : lines) {
            if (line.contains("[VoxelCore]")) {
                System.out.println(line);
            }
        }

        if (!sawEntry) {
            for (String line : lines) {
                System.out.println("  | " + line);
            }
            throw new IllegalStateException(
                    "the VoxelCore entry hook never ran inside the game process");
        }
        if (!sawDone) {
            int from = Math.max(0, lines.size() - 80);
            for (String line : lines.subList(from, lines.size())) {
                System.out.println("  | " + line);
            }
            throw new IllegalStateException("the server never reported Done (");
        }
        if (!Files.isRegularFile(profile) || Files.size(profile) == 0L) {
            throw new IllegalStateException(
                    "no JFR profile was written to " + profile);
        }

        System.out.println("VOXELCORE_SERVER_LIVE_OK profile=" + profile.getFileName()
                + " bytes=" + Files.size(profile) + " log=" + logFile.getFileName());

        JfrHotspots.main(new String[]{profile.toString()});
    }
}
