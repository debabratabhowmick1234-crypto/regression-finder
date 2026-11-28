import javax.tools.ToolProvider;
import java.io.File;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;

public class Build {
    public static void main(String[] args) throws Exception {
        if (args.length > 1 || (args.length == 1 && !args[0].equals("test"))) {
            throw new IllegalArgumentException("Usage: java Build.java [test]");
        }
        Path output = Files.createDirectories(Path.of("build"));
        Path work = Files.createTempDirectory(output, "compile-");
        try {
            Path main = Files.createDirectory(work.resolve("main"));
            compile(Path.of("src/main/java"), main);
            if (args.length == 1) {
                Path test = Files.createDirectory(work.resolve("test"));
                compile(Path.of("src/test/java"), test);
                runTests(main, test);
            }
            Path stagedJar = work.resolve("regression-finder.jar");
            int jarExit = java.util.spi.ToolProvider.findFirst("jar").orElseThrow().run(System.out, System.err,
                    "--create", "--file", stagedJar.toString(),
                    "--main-class", "regressionfinder.RegressionFinder", "-C", main.toString(), ".");
            if (jarExit != 0) throw new IOException("JAR packaging failed.");
            Path jar = output.resolve(stagedJar.getFileName());
            Files.move(stagedJar, jar, StandardCopyOption.REPLACE_EXISTING);
            System.out.println("Built " + jar);
        } finally {
            try (var paths = Files.walk(work)) {
                for (Path path : paths.sorted(Comparator.reverseOrder()).toList()) Files.deleteIfExists(path);
            }
        }
    }

    private static void compile(Path root, Path output) throws IOException {
        List<String> options = new ArrayList<>(List.of("--release", "21", "-encoding", "UTF-8",
                "-Xlint:all", "-Werror", "-d", output.toString()));
        try (var files = Files.walk(root)) {
            files.filter(file -> file.toString().endsWith(".java")).sorted()
                    .map(Path::toString).forEach(options::add);
        }
        int result = ToolProvider.getSystemJavaCompiler()
                .run(null, System.out, System.err, options.toArray(String[]::new));
        if (result != 0) throw new IOException("Compilation failed.");
    }

    private static void runTests(Path main, Path test) throws IOException, InterruptedException {
        String executable = File.separatorChar == '\\' ? "java.exe" : "java";
        Path java = Path.of(System.getProperty("java.home"), "bin", executable);
        int result = new ProcessBuilder(java.toString(), "-cp", main + File.pathSeparator + test,
                "regressionfinder.RegressionFinderTest").inheritIO().start().waitFor();
        if (result != 0) throw new IOException("Tests failed.");
    }
}
