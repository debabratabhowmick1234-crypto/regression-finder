package regressionfinder;

import java.io.IOException;
import java.io.PrintStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Set;
import java.util.TreeSet;

final class SourceDiff {
    private static final int MAX_LINES_PER_SIDE = 16;

    static void print(Path before, Path after, PrintStream out) throws IOException {
        Set<Path> oldPaths = relativeFiles(before);
        Set<Path> newPaths = relativeFiles(after);
        Set<Path> union = new TreeSet<>(oldPaths);
        union.addAll(newPaths);
        out.println("\nJava source changes");
        boolean any = false;
        for (Path name : union) {
            Path oldFile = oldPaths.contains(name) ? before.resolve(name) : null;
            Path newFile = newPaths.contains(name) ? after.resolve(name) : null;
            if (oldFile != null && newFile != null && Files.mismatch(oldFile, newFile) == -1) continue;
            any = true;
            String display = name.toString().replace('\\', '/');
            out.println(oldFile == null ? "Added: " + display :
                    newFile == null ? "Removed: " + display : "Modified: " + display);
            List<String> oldLines = oldFile == null ? List.of() : Files.readAllLines(oldFile);
            List<String> newLines = newFile == null ? List.of() : Files.readAllLines(newFile);
            changedBlock(oldLines, newLines, out);
        }
        if (!any) out.println("(no Java source changes)");
    }

    private static Set<Path> relativeFiles(Path root) throws IOException {
        Set<Path> result = new TreeSet<>();
        for (Path file : ProbeRunner.sourceFiles(root)) result.add(root.relativize(file));
        return result;
    }

    private static void changedBlock(List<String> before, List<String> after, PrintStream out) {
        int start = 0;
        int oldEnd = before.size();
        int newEnd = after.size();
        while (start < oldEnd && start < newEnd && before.get(start).equals(after.get(start))) start++;
        while (oldEnd > start && newEnd > start && before.get(oldEnd - 1).equals(after.get(newEnd - 1))) {
            oldEnd--;
            newEnd--;
        }
        if (start == oldEnd && start == newEnd) {
            out.println("  (no changed line text)");
            return;
        }
        out.printf("  Changed block starting at line %d%n", start + 1);
        printLines(before, start, oldEnd, "-", out);
        printLines(after, start, newEnd, "+", out);
    }

    private static void printLines(List<String> lines, int start, int end, String prefix, PrintStream out) {
        for (int index = start; index < Math.min(end, start + MAX_LINES_PER_SIDE); index++) {
            out.println(prefix + lines.get(index));
        }
        if (end - start > MAX_LINES_PER_SIDE) {
            out.printf("%s... %d more lines%n", prefix, end - start - MAX_LINES_PER_SIDE);
        }
    }
}
