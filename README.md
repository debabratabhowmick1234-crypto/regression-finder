# Regression Finder

Find the Java revision where a repeatable test started failing. Give Regression Finder an ordered set of source snapshots, a known good version, a known bad version, and one Java test. It compiles and tests selected snapshots, then shows the passing and failing output and the Java source changes between them.

## Run the demo

Install a **JDK 21 or newer** and run these commands from the repository root. The application and its build use only the JDK.

```text
java Build.java test
java -jar build/regression-finder.jar demo/snapshots demo/ImportProbe.java v1 v16
```

The included demo is a deliberately introduced bug. The CSV parser starts dropping the final row when the input has no trailing newline. The command checks six of the sixteen snapshots, including both endpoints, and produces this excerpt:

```text
Last passing version: v8
First failing version: v9

v8 probe output
Expected 3 rows, imported 3 rows.

v9 probe output
Expected 3 rows, imported 2 rows.

Java source changes
Modified: CsvParser.java
  Changed block starting at line 7
-        return lines.length - (lines[lines.length - 1].isEmpty() ? 1 : 0);
+        return lines.length - 1;

Versions checked: 6 of 16
```

## Use it on your code

1. Put each revision in a directory named `v<number>` under a common root. Versions are sorted numerically, and gaps in numbering are allowed. Each directory should contain only the Java sources needed for that snapshot.
2. Write a single Java class in the default package with a `public static void main(String[] args)` method. Name the file after the class. It can import classes from a snapshot. Print the expected and actual behavior so the report explains the result.
3. Return normally for **pass** or call `System.exit(10)` when the specific regression reproduces. Other exits, compiler errors, and timeouts are classified as **untestable**.
4. Run the command with a good and a bad endpoint. Use snapshots and probes you trust. The tool runs their Java code with your user permissions.

```text
java -jar build/regression-finder.jar <snapshots> <Probe.java> <good> <bad> [--scan] [--timeout-seconds N]
```

| Option | What it does |
| --- | --- |
| `--scan` | Check every snapshot between the endpoints. Report every observed pass-to-fail or fail-to-pass transition. Use this if the bug may have disappeared and returned. |
| `--timeout-seconds N` | Give each compiler or probe invocation up to `N` seconds. The default is 30. |
| `--help` | Show command usage. |

| Exit code | Meaning |
| --- | --- |
| `0` | The search found an adjacent passing/failing pair, or the full scan completed with all versions classified. |
| `2` | Invalid input or the endpoints did not produce the expected results. |
| `3` | Untestable snapshots leave an unresolved range or gaps in the full scan. |
| `4` | A filesystem or process-launch error prevented the run. |
| `130` | A Java thread interruption stopped the run. |

## How it works

- **Binary search** keeps one passing and one failing boundary. Each classifiable midpoint narrows the interval. With a deterministic probe, one pass-to-fail transition, and buildable snapshots, it checks `O(log n)` versions after verifying the endpoints.
- **Untestable versions** trigger checks around the midpoint. If every remaining interior version is untestable, the tool reports a range. Runs with many untestable versions may need to check all snapshots.
- **A hash map** saves compile and probe results for the current run, so each version is executed at most once. Each evaluation compiles into fresh temporary directories.
- **Two pointers** trim the common prefix and suffix from changed source files to show a compact before-and-after block. The report lists added and removed Java files too. It shows a bounded excerpt of each block.

The tool uses [the same search principle as Git bisect](https://git-scm.com/docs/git-bisect) on prepared Java source snapshots. Version one is designed for self-contained Java projects and a deterministic probe. It compiles Java sources against the JDK and the snapshot classes. Keep resources used by your probe in its Java fixture or refer to them by absolute path.

## Project layout

| Path | Purpose |
| --- | --- |
| `src/main/java/regressionfinder/RegressionFinder.java` | CLI, snapshot ordering, bisection, and full scan |
| `src/main/java/regressionfinder/ProbeRunner.java` | Compilation, execution, timeouts, and result classification |
| `src/main/java/regressionfinder/SourceDiff.java` | Java source comparison and changed lines |
| `src/test/java/` | Dependency-free, end-to-end CLI tests |
| `demo/` | Runnable CSV regression and sixteen snapshots |
| `Build.java` | Build the runnable JAR with `java Build.java` or run tests with `java Build.java test` |

GitHub Actions builds, tests, and runs the demo on Windows and Linux. The project is available under the [MIT License](LICENSE).
