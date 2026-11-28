# Regression Finder

Find the Java revision where a repeatable test started failing. Give Regression Finder a sequence of source snapshots, a known passing version, a known failing version, and one Java test that reproduces the bug. It runs the test on selected snapshots and reports the boundary, the output from both sides, and the source changes between them.

**Java 21+ · JDK only · Windows and Linux CI**

| Start here | Go deeper |
| --- | --- |
| [Quick start](#quick-start) | [Search flow and complexity](#how-the-search-works) |
| [Use it on your code](#use-it-on-your-code) | [How a version is tested](#how-a-version-is-tested) |
| [CLI reference](#cli-reference) | [Troubleshooting](#troubleshooting) |
| [Read the report](#read-the-report) | [Project layout and tests](#project-layout-and-tests) |

## Quick start

Run these commands from the repository root with **JDK 21 or newer**. The first command builds the JAR. Add `test` to it to run the test suite before packaging.

```console
java -version
java Build.java
java -jar build/regression-finder.jar demo/snapshots demo/ImportProbe.java v1 v16
```

The bundled demo checks a CSV importer with a deliberately introduced bug. The sample CSV has three rows and no newline after the last row. The importer starts dropping that row in `v9`.

```text
v1 PASS
v16 FAIL
v8 PASS
v12 FAIL
v10 FAIL
v9 FAIL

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

That is **six version checks, including both endpoints**. The two probe outputs confirm the behavior changed across the boundary. The changed source line gives you a place to start debugging.

## Use it on your code

### 1. Prepare snapshots

Copy the Java sources for each revision into its own folder. Use `v<number>` names. Version order is numeric, so `v2` comes before `v10`. Gaps are allowed. Each number must be unique, so use either `v2` or `v02`.

```text
example/
├── ImportProbe.java
└── snapshots/
    ├── v1/
    │   └── src/com/example/CsvParser.java
    ├── v2/
    │   └── src/com/example/CsvParser.java
    └── v10/
        └── src/com/example/CsvParser.java
```

Each snapshot should contain the Java sources needed to compile that revision. Version one compiles against the JDK and the snapshot’s own classes. Prepare the snapshots yourself from the revisions you want to investigate.

### 2. Write one probe

A probe is a Java class with a `main` method that checks one specific behavior. Keep it in the default package, name its file after the class, and make sure it can compile against the versions you want to compare. Here is the [probe from the demo](demo/ImportProbe.java).

```java
public class ImportProbe {
    public static void main(String[] args) {
        String csv = "city,country\nKolkata,India\nTokyo,Japan";
        int actual = CsvParser.countRows(csv);
        System.out.println("Expected 3 rows, imported " + actual + " rows.");
        if (actual != 3) System.exit(10);
    }
}
```

| Probe outcome | Version status | What it means |
| --- | --- | --- |
| Returns normally or exits `0` | `PASS` | The expected behavior was observed. |
| Exits `10` | `FAIL` | The specific regression reproduced. |
| Exits with another code | `UNTESTABLE` | The probe crashed or ended outside its result contract. |
| Compilation fails or a step times out | `UNTESTABLE` | The tool could not establish whether the regression occurred. |

Use fixed input so the result is repeatable. If your parser has a package, import it in the probe, for example `import com.example.CsvParser;`. The probe runs in a temporary working directory. Put small fixtures in the Java source or use absolute paths for external fixtures.

### 3. Run the search

Pass a revision where the probe succeeds and a later revision where it reproduces the bug. Regression Finder checks both before searching.

```console
java -jar build/regression-finder.jar example/snapshots example/ImportProbe.java v1 v10
```

Use snapshots and probes you trust. The tool executes their Java code with your user permissions.

## How the search works

### From inputs to report

```mermaid
flowchart TD
    A["Snapshot folder + Java probe + version range"] --> B["Sort snapshots by version number"]
    B --> C{"Good endpoint passes and bad endpoint fails?"}
    C -->|No| D["Stop and show the endpoint result"]
    C -->|Yes| E{"Full scan requested?"}
    E -->|No| F["Bisect to narrow the passing and failing boundary"]
    E -->|Yes| G["Check each version and collect observed transitions"]
    F --> H["Print probe output and changed Java source"]
    G --> H
```

### Binary search and untestable midpoints

The search keeps a known passing version on the left and a known failing version on the right. A passing midpoint moves the left boundary forward. A failing midpoint moves the right boundary back. This works when the probe is deterministic and the history has one pass-to-fail transition. The search uses the same principle as [Git bisect](https://git-scm.com/docs/git-bisect).

```mermaid
flowchart TD
    A["Start with a passing left endpoint and a failing right endpoint"] --> B{"Are the endpoints adjacent?"}
    B -->|Yes| C["Report the first failing version"]
    B -->|No| D["Test the midpoint"]
    D --> E{"What did the probe establish?"}
    E -->|Pass| F["Move the left boundary"]
    E -->|Fail| G["Move the right boundary"]
    E -->|Untestable| H["Check nearby interior versions"]
    H --> I{"Found a testable version?"}
    I -->|Yes| E
    I -->|No| J["Report the remaining possible versions"]
    F --> B
    G --> B
```

For example, if `v1` passes, `v2` cannot compile, and `v3` fails, the report says `First failing version could be in: v2 through v3`. The output and source comparison use the verified `v1` and `v3` snapshots.

| Data structure or algorithm | Job |
| --- | --- |
| Sorted list of revisions | Provides numeric ordering and constant-time access to a midpoint by index. |
| Binary search | Checks `O(log n)` versions in the chosen range when results are deterministic and every version is testable. |
| Hash map | Saves outcomes during the run so a version encountered again is reused. Untestable snapshots can bring the number of distinct version checks up to `n`. |
| Full scan | Checks all `n` versions to find observed changes in behavior across the range. |
| Two-pointer comparison | Trims matching prefixes and suffixes in changed files to show the remaining before-and-after lines. |

The search cost counts versions examined. Each check also spends time compiling and running the probe. `n` includes the two endpoints.

## How a version is tested

```mermaid
flowchart TD
    A["Look up the version in the run cache"] --> B{"Already checked?"}
    B -->|Yes| C["Reuse its saved status and output"]
    B -->|No| D["Compile snapshot sources into a temporary directory"]
    D --> E{"Snapshot compiled?"}
    E -->|No| U["Save UNTESTABLE and the available diagnostics"]
    E -->|Yes| F["Compile the probe against those classes"]
    F --> G{"Probe compiled?"}
    G -->|No| U
    G -->|Yes| H["Run the probe in a separate JVM"]
    H -->|Exit 0| P["Save PASS and output"]
    H -->|Exit 10| Q["Save FAIL and output"]
    H -->|Other exit or timeout| U
```

Snapshot compilation, probe compilation, and probe execution each have their own timeout. Fresh temporary class directories keep classes from different versions apart. The tool captures the first 12,000 bytes of combined process output and appends a truncation notice when there is more.

## CLI reference

```text
java -jar build/regression-finder.jar <snapshots> <Probe.java> <good> <bad>
    [--scan] [--timeout-seconds N]

java -jar build/regression-finder.jar --help
```

| Argument or flag | Meaning |
| --- | --- |
| `<snapshots>` | Directory containing the numbered snapshot folders. |
| `<Probe.java>` | Path to the probe source file. |
| `<good>` | Earlier endpoint expected to pass, such as `v1`. |
| `<bad>` | Later endpoint expected to fail, such as `v16`. |
| `--scan` | Test the whole range and report each observed pass-to-fail and fail-to-pass transition. |
| `--timeout-seconds N` | Positive integer timeout per compiler or probe invocation. Defaults to 30 seconds. |
| `--help` | Show usage. Use it on its own. |

Quote any path that contains spaces. Use a full scan if the bug potentially disappeared and returned.

```console
java -jar build/regression-finder.jar demo/snapshots demo/ImportProbe.java v1 v16 --scan
```

| CLI exit code | Meaning |
| --- | --- |
| `0` | Bisection found an adjacent passing and failing pair, or the full scan classified every version. |
| `2` | Invalid arguments, input, or endpoint results. |
| `3` | Bisection left an unresolved range, or the full scan found untestable versions. |
| `4` | A filesystem or process-launch error stopped the run. |
| `130` | The Java thread running the search was interrupted. |

## Read the report

| Report field | How to use it |
| --- | --- |
| **Last passing / first failing version** | Look at the source changes between this pair first. With one transition, the pair identifies where the test started failing. |
| **First failing version could be in** | Check or repair the untestable snapshots within this interval if you need an exact answer. |
| **Observed transitions** | In scan mode, inspect each change between testable versions. Untestable gaps can hide additional changes. |
| **Probe output** | Compare expected and actual behavior on each side of a boundary. |
| **Java source changes** | Review added, removed, and modified Java files. For a modified file, the report shows one changed block with up to 16 lines from each side. A block can contain multiple edits. |
| **Versions checked** | Compare how many distinct snapshots the tool attempted to evaluate with how many were in the selected range. |

## Troubleshooting

| Symptom | What to check |
| --- | --- |
| `java Build.java` fails to launch or compile | Run `java -version`. Use a JDK at version 21 or later. |
| `Expected v1 to PASS` or `Expected v16 to FAIL` | Check the printed endpoint status and any compilation or crash diagnostics. Confirm the test and version labels match the behavior you are investigating. |
| `probe exited with code 1` | Read the probe diagnostics. Use `System.exit(10)` explicitly for the regression outcome. |
| `snapshot compilation` or `probe compilation` fails | Check the compiler diagnostics and verify the snapshot has all required sources and the probe calls methods available in that revision. |
| A step times out | Check whether the test hangs. If the snapshot is simply slow to compile, increase `--timeout-seconds`. |

## Project layout and tests

| Path | Responsibility |
| --- | --- |
| [RegressionFinder.java](src/main/java/regressionfinder/RegressionFinder.java) | CLI, snapshot ordering, bisection, full scan, and report. |
| [ProbeRunner.java](src/main/java/regressionfinder/ProbeRunner.java) | Runs compilation and tests, enforces timeouts, and classifies results. |
| [SourceDiff.java](src/main/java/regressionfinder/SourceDiff.java) | Compares Java files and prints a bounded excerpt of changed lines. |
| [RegressionFinderTest.java](src/test/java/regressionfinder/RegressionFinderTest.java) | Seven dependency-free, end-to-end tests. |
| [demo/](demo/) | Sixteen snapshots and a CSV regression probe. |
| [Build.java](Build.java) | Builds the executable JAR and optionally runs tests. |
| [CI workflow](.github/workflows/ci.yml) | Builds, tests, and runs the demo on Windows and Linux. |

```console
java Build.java test
```

The suite covers numeric version ordering, search results and source evidence, unresolved ranges, regressions that return, bad endpoints, probe crashes, and timeouts.

## License

[MIT](LICENSE)
