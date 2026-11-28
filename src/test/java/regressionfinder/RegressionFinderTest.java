package regressionfinder;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.concurrent.TimeUnit;

public final class RegressionFinderTest {
    private record Result(int exitCode, String output) {}

    public static void main(String[] args) throws Exception {
        Path root = Files.createTempDirectory("regression finder tests ");
        try {
            Path probe = Files.writeString(root.resolve("Probe.java"), """
                    public class Probe {
                        public static void main(String[] args) {
                            int result = Subject.count();
                            System.out.println("Imported " + result + " rows");
                            if (result != 3) System.exit(10);
                        }
                    }
                    """);
            Path linear = Files.createDirectory(root.resolve("linear"));
            for (int version : List.of(1, 2, 3, 4, 5, 6, 10, 16)) {
                source(linear, version, version < 5 ? 3 : 2);
            }
            Result found = run(linear, probe, "v1", "v16");
            check(found.exitCode == 0, found.output);
            contains(found, "Last passing version: v4");
            contains(found, "First failing version: v5");
            contains(found, "Versions checked: 5 of 8");
            contains(found, "-public class Subject { public static int count() { return 3; } }");
            contains(found, "+public class Subject { public static int count() { return 2; } }");
            contains(found, "Imported 3 rows");
            contains(found, "Imported 2 rows");
            System.out.println("PASS binary search, numeric order, evidence and source diff");

            Path gap = Files.createDirectory(root.resolve("gap"));
            source(gap, 1, 3);
            Path invalid = Files.createDirectory(gap.resolve("v2"));
            Files.writeString(invalid.resolve("Subject.java"), "public class Subject { broken }");
            source(gap, 3, 2);
            Result ambiguous = run(gap, probe, "v1", "v3");
            check(ambiguous.exitCode == 3, ambiguous.output);
            contains(ambiguous, "First failing version could be in: v2 through v3");
            contains(ambiguous, "UNTESTABLE");
            System.out.println("PASS unbuildable snapshot produces an honest range");

            Path changing = Files.createDirectory(root.resolve("changing"));
            source(changing, 1, 3);
            source(changing, 2, 2);
            source(changing, 3, 3);
            source(changing, 4, 2);
            Result scan = run(changing, probe, "v1", "v4", "--scan");
            check(scan.exitCode == 0, scan.output);
            contains(scan, "v1 PASS -> v2 FAIL");
            contains(scan, "v2 FAIL -> v3 PASS");
            contains(scan, "v3 PASS -> v4 FAIL");
            contains(scan, "Versions checked: 4 of 4");
            System.out.println("PASS full scan detects a regression that returned");

            Result invalidEndpoint = run(changing, probe, "v1", "v3");
            check(invalidEndpoint.exitCode == 2, invalidEndpoint.output);
            contains(invalidEndpoint, "Expected v3 to FAIL");
            System.out.println("PASS incorrect endpoint is rejected");

            Files.writeString(gap.resolve("v2/Subject.java"), """
                    public class Subject {
                        public static int count() {
                            throw new IllegalStateException("unexpected probe failure");
                        }
                    }
                    """);
            Result crash = run(gap, probe, "v1", "v3");
            check(crash.exitCode == 3, crash.output);
            contains(crash, "probe exited with code 1");
            System.out.println("PASS unexpected probe crash is untestable");

            Files.writeString(gap.resolve("v2/Subject.java"), """
                    public class Subject {
                        public static int count() {
                            for (;;) Thread.onSpinWait();
                        }
                    }
                    """);
            Result timeout = run(gap, probe, "v1", "v3", "--timeout-seconds", "3");
            check(timeout.exitCode == 3, timeout.output);
            contains(timeout, "timed out");
            System.out.println("PASS hanging probe times out");

            Result help = runCommand("--help");
            check(help.exitCode == 0, help.output);
            contains(help, "--scan");
            System.out.println("PASS help is available");
            System.out.println("All 7 tests passed.");
        } finally {
            try (var paths = Files.walk(root)) {
                for (Path path : paths.sorted(Comparator.reverseOrder()).toList()) {
                    Files.deleteIfExists(path);
                }
            }
        }
    }

    private static void source(Path root, int version, int count) throws IOException {
        Path folder = Files.createDirectory(root.resolve("v" + version));
        Files.writeString(folder.resolve("Subject.java"),
                "public class Subject { public static int count() { return " + count + "; } }\n");
    }

    private static Result run(Path root, Path probe, String good, String bad, String... options)
            throws Exception {
        List<String> arguments = new ArrayList<>(List.of(root.toString(), probe.toString(), good, bad));
        arguments.addAll(List.of(options));
        return runCommand(arguments.toArray(String[]::new));
    }

    private static Result runCommand(String... arguments) throws Exception {
        Path java = Path.of(System.getProperty("java.home"), "bin", "java");
        List<String> command = new ArrayList<>(List.of(java.toString(), "-cp",
                System.getProperty("java.class.path"), "regressionfinder.RegressionFinder"));
        command.addAll(List.of(arguments));
        Path log = Files.createTempFile("regression-finder-test-", ".log");
        Process process = new ProcessBuilder(command).redirectErrorStream(true).redirectOutput(log.toFile()).start();
        try {
            check(process.waitFor(120, TimeUnit.SECONDS), "CLI did not return");
            return new Result(process.exitValue(), Files.readString(log));
        } finally {
            if (process.isAlive()) {
                process.destroyForcibly().waitFor();
            }
            Files.deleteIfExists(log);
        }
    }

    private static void contains(Result result, String text) {
        check(result.output.contains(text), "Expected " + text + "\n" + result.output);
    }

    private static void check(boolean condition, String message) {
        if (!condition) throw new AssertionError(message);
    }
}
