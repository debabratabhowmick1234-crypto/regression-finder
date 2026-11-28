package regressionfinder;

import java.io.File;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.concurrent.TimeUnit;

final class ProbeRunner {
    enum Status { PASS, FAIL, UNTESTABLE }
    record Observation(Status status, String reason, String output) {}
    private record ProcessResult(int exitCode, boolean timedOut, String output) {}

    private static final int OUTPUT_LIMIT = 12_000;
    private final Path probe;
    private final String probeClass;
    private final int timeoutSeconds;

    ProbeRunner(Path probe, int timeoutSeconds) {
        if (!Files.isRegularFile(probe) || !probe.getFileName().toString().matches("[A-Za-z_$][A-Za-z0-9_$]*\\.java")) {
            throw new IllegalArgumentException("Expected a probe .java file with a simple class name: " + probe);
        }
        this.probe = probe;
        this.probeClass = probe.getFileName().toString().replaceFirst("\\.java$", "");
        this.timeoutSeconds = timeoutSeconds;
    }

    Observation evaluate(Path sources) throws IOException, InterruptedException {
        List<Path> files = sourceFiles(sources);
        if (files.isEmpty()) return new Observation(Status.UNTESTABLE, "snapshot contains no Java files", "");
        Path work = Files.createTempDirectory("regression-finder-");
        try {
            Path application = Files.createDirectory(work.resolve("application"));
            Path checks = Files.createDirectory(work.resolve("checks"));
            ProcessResult compile = compile(work, application, application, files);
            if (compile.timedOut() || compile.exitCode() != 0) return untestable("snapshot compilation", compile);

            ProcessResult probeCompile = compile(work, checks, application, List.of(probe));
            if (probeCompile.timedOut() || probeCompile.exitCode() != 0) {
                return untestable("probe compilation", probeCompile);
            }

            ProcessResult result = execute(work, List.of(tool("java"), "-Dfile.encoding=UTF-8", "-cp",
                    checks + File.pathSeparator + application, probeClass));
            if (result.timedOut()) return untestable("probe", result);
            return switch (result.exitCode()) {
                case 0 -> new Observation(Status.PASS, "", result.output());
                case 10 -> new Observation(Status.FAIL, "", result.output());
                default -> untestable("probe", result);
            };
        } finally {
            try (var paths = Files.walk(work)) {
                for (Path path : paths.sorted(Comparator.reverseOrder()).toList()) Files.deleteIfExists(path);
            }
        }
    }

    static List<Path> sourceFiles(Path root) throws IOException {
        try (var files = Files.walk(root)) {
            return files.filter(path -> Files.isRegularFile(path, LinkOption.NOFOLLOW_LINKS))
                    .filter(path -> path.getFileName().toString().endsWith(".java"))
                    .sorted().toList();
        }
    }

    private ProcessResult compile(Path work, Path output, Path classpath, List<Path> sources)
            throws IOException, InterruptedException {
        List<String> arguments = new ArrayList<>(List.of("-encoding", "UTF-8", "-proc:none",
                "-classpath", classpath.toString(), "-d", output.toString()));
        for (Path source : sources) arguments.add(source.toString());
        Path argumentFile = work.resolve("javac.args");
        List<String> quoted = arguments.stream()
                .map(value -> "\"" + value.replace("\\", "\\\\").replace("\"", "\\\"")
                        .replace("\n", "\\n").replace("\r", "\\r") + "\"").toList();
        Files.write(argumentFile, quoted, StandardCharsets.UTF_8);
        return execute(work, List.of(tool("javac"), "@" + argumentFile));
    }

    private ProcessResult execute(Path work, List<String> command) throws IOException, InterruptedException {
        Path log = work.resolve("process.log");
        Process process = new ProcessBuilder(command).directory(work.toFile())
                .redirectErrorStream(true).redirectOutput(log.toFile()).start();
        process.getOutputStream().close();
        boolean completed;
        try {
            completed = process.waitFor(timeoutSeconds, TimeUnit.SECONDS);
        } finally {
            if (process.isAlive()) {
                process.descendants().forEach(ProcessHandle::destroyForcibly);
                process.destroyForcibly();
                process.waitFor();
            }
        }
        try (var stream = Files.newInputStream(log)) {
            byte[] preview = stream.readNBytes(OUTPUT_LIMIT + 1);
            int length = Math.min(preview.length, OUTPUT_LIMIT);
            String text = new String(preview, 0, length, StandardCharsets.UTF_8).stripTrailing();
            if (preview.length > OUTPUT_LIMIT) text += "\n[output truncated]";
            return new ProcessResult(process.exitValue(), !completed, text);
        }
    }

    private static Observation untestable(String phase, ProcessResult result) {
        String reason = result.timedOut() ? phase + " timed out" : phase + " exited with code " + result.exitCode();
        return new Observation(Status.UNTESTABLE, reason, result.output());
    }

    private static String tool(String name) {
        String extension = File.separatorChar == '\\' ? ".exe" : "";
        return Path.of(System.getProperty("java.home"), "bin", name + extension).toString();
    }
}
