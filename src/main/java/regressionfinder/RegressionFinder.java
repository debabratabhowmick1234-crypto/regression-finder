package regressionfinder;

import java.io.IOException;
import java.io.PrintStream;
import java.io.UncheckedIOException;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

public final class RegressionFinder {
    private static final String USAGE = """
            Regression Finder
            Usage: java -jar regression-finder.jar <snapshots> <Probe.java> <good> <bad>
                   [--scan] [--timeout-seconds N]
            Versions are directories named v<number>. The probe exits 0 for pass or 10 for fail.
            --scan checks every version and reports every observed transition.
            --timeout-seconds applies to each compile or test step. Default: 30.
            """;

    private record Revision(String name, long number, Path directory) {}

    public static void main(String[] args) {
        System.exit(run(args, System.out, System.err));
    }

    private static int run(String[] args, PrintStream out, PrintStream err) {
        if (args.length == 1 && args[0].equals("--help")) {
            out.print(USAGE);
            return 0;
        }
        if (args.length < 4) {
            err.print(USAGE);
            return 2;
        }

        try {
            boolean scan = false;
            int timeout = 30;
            Set<String> options = new HashSet<>();
            for (int index = 4; index < args.length; index++) {
                String option = args[index];
                if (!options.add(option)) throw new IllegalArgumentException("Repeated option: " + option);
                switch (option) {
                    case "--scan" -> scan = true;
                    case "--timeout-seconds" -> {
                        if (index + 1 == args.length) {
                            throw new IllegalArgumentException("Expected an integer after --timeout-seconds.");
                        }
                        timeout = Integer.parseInt(args[++index]);
                        if (timeout <= 0) throw new IllegalArgumentException("Timeout must be positive.");
                    }
                    default -> throw new IllegalArgumentException("Unknown option: " + option);
                }
            }

            List<Revision> versions = revisions(Path.of(args[0]).toAbsolutePath().normalize());
            int first = position(versions, args[2]);
            int last = position(versions, args[3]);
            if (first >= last) throw new IllegalArgumentException("The good version must precede the bad version.");

            ProbeRunner runner = new ProbeRunner(Path.of(args[1]).toAbsolutePath().normalize(), timeout);
            Search search = new Search(versions.subList(first, last + 1), runner, out);
            return search.execute(scan);
        } catch (IllegalArgumentException error) {
            err.println("Error: " + error.getMessage());
            return 2;
        } catch (IOException | UncheckedIOException error) {
            err.println("I/O error: " + error.getMessage());
            return 4;
        } catch (InterruptedException error) {
            Thread.currentThread().interrupt();
            err.println("Interrupted.");
            return 130;
        }
    }

    private static List<Revision> revisions(Path root) throws IOException {
        if (!Files.isDirectory(root)) throw new IllegalArgumentException("Snapshot directory not found: " + root);
        List<Revision> revisions = new ArrayList<>();
        Set<Long> numbers = new HashSet<>();
        try (var children = Files.list(root)) {
            for (Path path : children.toList()) {
                String name = path.getFileName().toString();
                if (!name.matches("v[0-9]+") || !Files.isDirectory(path, LinkOption.NOFOLLOW_LINKS)) continue;
                long number = Long.parseLong(name.substring(1));
                if (!numbers.add(number)) {
                    throw new IllegalArgumentException("Duplicate version number: " + name);
                }
                revisions.add(new Revision(name, number, path));
            }
        }
        revisions.sort(Comparator.comparingLong(Revision::number));
        return revisions;
    }

    private static int position(List<Revision> versions, String name) {
        for (int index = 0; index < versions.size(); index++) {
            if (versions.get(index).name().equals(name)) return index;
        }
        throw new IllegalArgumentException("Unknown version: " + name);
    }

    private static final class Search {
        private final List<Revision> versions;
        private final ProbeRunner runner;
        private final PrintStream out;
        private final Map<Integer, ProbeRunner.Observation> cache = new HashMap<>();

        Search(List<Revision> versions, ProbeRunner runner, PrintStream out) {
            this.versions = versions;
            this.runner = runner;
            this.out = out;
        }

        int execute(boolean scan) throws IOException, InterruptedException {
            int last = versions.size() - 1;
            require(0, ProbeRunner.Status.PASS);
            require(last, ProbeRunner.Status.FAIL);
            int exitCode = scan ? scan() : bisect(last);
            out.printf("%nVersions checked: %d of %d%n", cache.size(), versions.size());
            return exitCode;
        }

        private int bisect(int fail) throws IOException, InterruptedException {
            int pass = 0;
            while (fail - pass > 1) {
                int classified = nextClassifiable(pass, fail);
                if (classified < 0) break;
                if (cache.get(classified).status() == ProbeRunner.Status.PASS) {
                    pass = classified;
                } else {
                    fail = classified;
                }
            }
            out.printf("%nLast passing version: %s%n", versions.get(pass).name());
            if (fail - pass == 1) {
                out.printf("First failing version: %s%n", versions.get(fail).name());
            } else {
                out.printf("First failing version could be in: %s through %s%n",
                        versions.get(pass + 1).name(), versions.get(fail).name());
            }
            evidence(pass, fail);
            SourceDiff.print(versions.get(pass).directory(), versions.get(fail).directory(), out);
            return fail - pass == 1 ? 0 : 3;
        }

        private int nextClassifiable(int pass, int fail) throws IOException, InterruptedException {
            int middle = pass + (fail - pass) / 2;
            for (int distance = 0; middle - distance > pass || middle + distance < fail; distance++) {
                int left = middle - distance;
                if (left > pass && observe(left).status() != ProbeRunner.Status.UNTESTABLE) return left;
                int right = middle + distance;
                if (distance > 0 && right < fail && observe(right).status() != ProbeRunner.Status.UNTESTABLE) {
                    return right;
                }
            }
            return -1;
        }

        private int scan() throws IOException, InterruptedException {
            int previous = 0;
            boolean incomplete = false;
            List<int[]> transitions = new ArrayList<>();
            for (int index = 1; index < versions.size(); index++) {
                ProbeRunner.Status current = observe(index).status();
                if (current == ProbeRunner.Status.UNTESTABLE) {
                    incomplete = true;
                    continue;
                }
                if (cache.get(previous).status() != current) transitions.add(new int[]{previous, index});
                previous = index;
            }
            out.println("\nObserved transitions");
            for (int[] transition : transitions) {
                int from = transition[0];
                int to = transition[1];
                out.printf("%s %s -> %s %s%s%n",
                        versions.get(from).name(), cache.get(from).status(),
                        versions.get(to).name(), cache.get(to).status(),
                        to - from == 1 ? "" : " (untestable versions in between)");
                evidence(from, to);
                SourceDiff.print(versions.get(from).directory(), versions.get(to).directory(), out);
            }
            if (incomplete) out.println("Some versions were untestable. Additional transitions are possible.");
            return incomplete ? 3 : 0;
        }

        private ProbeRunner.Observation observe(int index) throws IOException, InterruptedException {
            ProbeRunner.Observation observed = cache.get(index);
            if (observed != null) return observed;
            Revision revision = versions.get(index);
            observed = runner.evaluate(revision.directory());
            cache.put(index, observed);
            out.printf("%s %s%s%n", revision.name(), observed.status(),
                    observed.reason().isEmpty() ? "" : " (" + observed.reason() + ")");
            if (observed.status() == ProbeRunner.Status.UNTESTABLE && !observed.output().isBlank()) {
                out.println(observed.output());
            }
            return observed;
        }

        private void require(int index, ProbeRunner.Status expected) throws IOException, InterruptedException {
            if (observe(index).status() != expected) {
                throw new IllegalArgumentException("Expected " + versions.get(index).name() + " to " + expected + ".");
            }
        }

        private void evidence(int from, int to) {
            for (int index : new int[]{from, to}) {
                String output = cache.get(index).output();
                out.printf("%n%s probe output%n%s%n", versions.get(index).name(),
                        output.isBlank() ? "(no output)" : output);
            }
        }
    }
}
