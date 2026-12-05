# Dua Timber Exporters

A Java command-line application that reads timber shipping manifests, totals the weight on each vessel, and flags overweight containers.

The corrected version passes all 17 regression test groups and 1,300 stress runs with up to 32 workers. All readers opened during those stress runs were explicitly closed.

## Requirements

- JDK 21 or later, with `java` and `javac` available in your terminal.
- Maven for automated checks. The application and test suite need no external libraries; Maven downloads build plugins on first use.

Run commands from the project root, where `pom.xml` and `data/` are located. Check `mvn -version` to confirm Maven uses JDK 21 or later. In IntelliJ, use this folder as the working directory and `com.amalitech.training.duatimber.BatchTally` as the main class.

## Build and run

Build the application and run all regression checks:

```shell
mvn test
```

To compile directly without Maven:

```shell
javac --release 21 -d target/classes -sourcepath src/main/java src/main/java/com/amalitech/training/duatimber/BatchTally.java
```

Process the manifests:

```shell
java -cp target/classes com.amalitech.training.duatimber.BatchTally run
```

Normal processing uses eight workers. The report shows the vessel count, combined weight, overweight-container count, and up to five example warnings. Its wording and weight rules are unchanged; warning order is now repeatable.

## Manifest format and limits

Each `.log` file in `data/` is a vessel manifest. Each line has four comma-separated fields, without a header:

```text
VESSEL_001,DUA001-01,EXPORT,24363
```

The fields are vessel, container ID, consignment type and weight in kilograms.

| Consignment type | Maximum weight per container |
| --- | ---: |
| DOMESTIC | 28,000 kg |
| EXPORT | 26,000 kg |

A container exactly at its limit is allowed. The application totals vessel weights but does not apply a vessel-wide weight limit.

Surrounding whitespace is removed from each field before validation. Unknown types, missing fields, blank identifiers, invalid numbers and negative weights are rejected. Errors identify the filename, line number and reason. A total outside Java's supported numeric range also fails instead of wrapping into a negative value. Failed batches print no successful tally.

## Design choices

`ManifestProcessor` reads one manifest into its own totals, counter and ordered warning set, then returns an immutable `TallyResult`. `ManifestTally` schedules work and combines results. Its fields are private, and callers receive read-only snapshots. This removes competing updates without needing locks around shared objects.

Completed tasks are checked as they finish, so a failed manifest is reported promptly instead of being hidden behind a slow task or timeout. Every worker must succeed before results are combined in manifest order. Ordered sets remove duplicate warning messages, while repeated records still contribute to totals and counts.

Try-with-resources closes readers on success and failure. A one-minute processing limit is enforced. One cleanup block shuts down normally after success or cancels unfinished work after failure, timeout or interruption. It preserves interruption status and waits for cleanup. A blocked file read can delay cancellation until the read returns.

Checked addition rejects overflow within a manifest, across files and in the grand total. Overflow invalidates the whole batch, including results already combined.

`ReportFormatter` builds report text without printing, so tests can check it directly. Weight rules own the common warning format. Reader counting is an optional `ReaderTracker` hook used only by the harness and tests; normal processing has no counters. The harness restores its previous exception handler after each run.

### Adding transhipment

`ConsignmentType` defines the accepted types. Its exhaustive switch has no default and returns each type's weight limit and warning label together.

Add `TRANSHIPMENT` to the enum, then provide its business-approved rule. Java refuses to compile until the missing case is handled. Parsing then accepts the new type automatically, and processing uses the same rule without another type-specific branch. Add boundary tests for the new limit and extend sample generation if transhipment examples are needed.

The compiler catches missing cases, not an incorrect business limit. Tests and review must still confirm the rule.

### Extra improvement

Input errors include the manifest filename, line number and reason. This helps clerks find and correct bad records quickly, rather than searching through files after a vague worker crash.

## Regression checks

Run `mvn test` for the automated checks. Maven starts the suite in a separate Java process and fails the build if any group fails.

For a direct Java run, build the application with the `javac` command above, then compile and run the checks in PowerShell:

```powershell
javac --release 21 -cp target/classes -d target/test-classes src/test/java/com/amalitech/training/duatimber/TallyChecks.java
java -cp "target/classes;target/test-classes" com.amalitech.training.duatimber.TallyChecks
```

On Linux or macOS, use `:` instead of `;` between classpath entries. The suite exits nonzero if any check fails, whether run directly or through Maven.

All **17 test groups pass**. They cover immutable results, weight boundaries, exact reports, every sample vessel total and warning, duplicates, invalid input, whitespace, failure priority, errors without messages, handler restoration, timeout, interruption, resource cleanup, missing rules, and overflow. Error tests assert the expected exception and reason, not just that something failed.

Fixtures run under fresh temporary directories inside `target/` and are removed afterwards. The supplied manifests are only read. The compiler check uses Java's syntax tree to insert a new constant into a temporary copy of the actual enum, so indentation and line breaks do not affect it. Production source is untouched.

## Stress testing and evidence

Run 200 repetitions with 16 workers:

```shell
java -cp target/classes com.amalitech.training.duatimber.BatchTally stress 200 16
```

The arguments are repetitions followed by workers. To repeat the recorded workloads, run the command above three times, then run:

```shell
java -cp target/classes com.amalitech.training.duatimber.BatchTally stress 200 1
java -cp target/classes com.amalitech.training.duatimber.BatchTally stress 500 32
```

The original and corrected tests used Java 21 on Windows with the same sample dataset:

| Version and workload | Runs | Wrong results | Runs with worker crashes | Readers opened / closed |
| --- | ---: | ---: | ---: | ---: |
| Original: 16 workers, three tests | 600 | 600 | 30 | 90,000 / 0 |
| Corrected: 16 workers, three tests | 600 | 0 | 0 | 90,000 / 90,000 |
| Corrected: 1 worker | 200 | 0 | 0 | 30,000 / 30,000 |
| Corrected: 32 workers | 500 | 0 | 0 | 75,000 / 75,000 |

The corrected version completed **1,300 runs** with no wrong results or detected worker crashes. All **195,000 readers** were closed.

- [DIAGNOSIS.md](DIAGNOSIS.md) explains the original failures and business risks.
- [evidence-before/](evidence-before/) contains the original outputs and run details.
- [evidence-after/summary.csv](evidence-after/summary.csv) lists each corrected stress test.
- [evidence-after/maven-test.stdout.txt](evidence-after/maven-test.stdout.txt) records the passing Maven build and all 17 groups.
- [evidence-after/maven-failure-control.metadata.txt](evidence-after/maven-failure-control.metadata.txt) explains the expected negative control: one assertion was deliberately changed in an isolated copy, and Maven correctly rejected that build. It is not a failure in the real suite.
- [evidence-after/normal-run.stdout.txt](evidence-after/normal-run.stdout.txt) records the current report.
- [evidence-after/environment.json](evidence-after/environment.json) records the Java version, production source commit and build command. The same folder contains raw outputs, timestamps, exit codes, and hashes for source, tests, build configuration and sample data.

The harness checks the grand total and warning counts, not every vessel total or warning text. The regression suite checks those separately using an independent sequential calculation. Check the stress summary and reader counts rather than relying only on the exit code: the harness retains its original aggregate checks and summary format and does not turn mismatches into a failing exit status. Maven gates the regression suite separately.

Repeated runs support the design reasoning, but cannot exercise every possible schedule or filesystem failure. Actual file-handle exhaustion was not reproduced in the baseline; the unmatched reader counts established the leak.

## Sample data

The dataset contains 150 manifests with 60 records each: 9,000 containers.

| Measure | Expected result |
| --- | ---: |
| Vessels | 150 |
| Combined weight | 191,802,923 kg |
| Overweight containers | 251 |
| Warning entries | 251 |

To recreate it:

```shell
java -cp target/classes com.amalitech.training.duatimber.BatchTally generate
```

This deletes existing `.log` files in `data/` and replaces `EXPECTED.txt`. Use it only for sample data. A fixed random seed keeps the dataset repeatable. The generator intentionally produces the original domestic/export dataset; it remains independent of the processing rules.

## Project structure

```text
src/
├── main/java/com/amalitech/training/duatimber/
│   ├── BatchTally.java                     # Command-line entry point
│   ├── model/
│   │   ├── ConsignmentType.java            # Weight rules and warning text
│   │   ├── ManifestRecord.java             # Parsed container records
│   │   └── TallyResult.java                # Immutable completed results
│   ├── io/
│   │   ├── ManifestFiles.java              # File discovery and opening
│   │   └── ManifestReader.java             # Reader-opening interface
│   ├── service/
│   │   ├── ManifestProcessor.java          # Processes one manifest
│   │   └── ManifestTally.java              # Schedules and combines results
│   ├── reporting/
│   │   └── ReportFormatter.java            # Builds the report text
│   └── tools/
│       ├── ReaderTracker.java              # Optional harness reader counts
│       ├── SampleDataGenerator.java        # Sample-data generation
│       └── StressHarness.java              # Repeated aggregate checks
└── test/java/com/amalitech/training/duatimber/
    └── TallyChecks.java                    # Regression checks

data/                                       # Sample manifests and expected results
evidence-before/                            # Original stress evidence
evidence-after/                             # Recorded corrected stress evidence
DIAGNOSIS.md                                # Original findings and risks
README.md                                   # Setup, design and verification
pom.xml                                     # Maven configuration
target/                                     # Generated files; ignored by Git
```

The application entry point is `com.amalitech.training.duatimber.BatchTally`. Corrected evidence has been refreshed for this package layout. Baseline files intentionally retain the original source layout and commands.
