# Dua Timber Exporters

A Java command-line application that reads timber shipping manifests, totals the weight on each vessel, and flags overweight containers.

The corrected version passes all 13 regression test groups and 1,300 stress runs with up to 32 workers. All readers opened during those stress runs were explicitly closed.

## Requirements

- JDK 21 or later, with `java` and `javac` available in your terminal.
- No external libraries are required.

Run commands from the project root, where `pom.xml` and `data/` are located. In IntelliJ, use this folder as the run configuration's working directory.

## Build and run

Compile the application:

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

Unknown types, missing fields, blank identifiers, invalid numbers and negative weights are rejected. Errors identify the filename, line number and reason. A total outside Java's supported numeric range also fails instead of wrapping into a negative value. Failed batches print no successful tally.

## Design choices

Each worker reads one manifest into its own totals, counter and warning list, then returns an immutable `TallyResult`. Only the coordinating thread combines results. This removes competing updates without needing locks around several shared objects.

Futures carry worker results and failures back to the coordinator. Every worker must succeed before results are combined. Duplicate warning messages are removed, while repeated records still contribute to weights and overweight counts. Files are combined in manifest order, making warning examples repeatable.

Try-with-resources closes readers on success and failure. The program waits up to one minute for workers, then fails and cancels unfinished work if necessary. It preserves interruption status and waits for executor cleanup. Cancellation is checked between records; a blocked file read can delay cleanup beyond the processing timeout.

Checked addition rejects overflow within a manifest, across files and in the grand total. Overflow invalidates the whole batch, including results already combined.

### Adding transhipment

`ConsignmentType` defines the accepted types. Its exhaustive switch has no default and returns each type's weight limit and warning label together.

Add `TRANSHIPMENT` to the enum, then provide its business-approved rule. Java refuses to compile until the missing case is handled. Parsing then accepts the new type automatically, and processing uses the same rule without another type-specific branch. Add boundary tests for the new limit and extend sample generation if transhipment examples are needed.

The compiler catches missing cases, not an incorrect business limit. Tests and review must still confirm the rule.

### Extra improvement

Input errors include the manifest filename, line number and reason. This helps clerks find and correct bad records quickly, rather than searching through files after a vague worker crash.

## Regression checks

After building the application, compile and run the checks in PowerShell:

```powershell
javac --release 21 -cp target/classes -d target/test-classes src/test/java/com/amalitech/training/duatimber/TallyChecks.java
java -cp "target/classes;target/test-classes" com.amalitech.training.duatimber.TallyChecks
```

On Linux or macOS, use `:` instead of `;` between classpath entries. These checks run explicitly; `mvn test` does not automatically execute them. The suite exits nonzero if any check fails.

All **13 test groups pass**. They cover immutable results, both weight boundaries, exact report wording, every sample vessel total and warning, duplicate messages, repeated calls, invalid input, failed batches, timeout, interruption, resource cleanup, missing consignment rules, and overflow.

Fixtures run under temporary directories inside `target/` and are removed afterwards. The supplied manifests are only read. The compiler check changes a temporary enum copy, not production source.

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
- [evidence-after/environment.json](evidence-after/environment.json) records the Java version, source commit and build command. The same folder contains raw outputs, timestamps, exit codes, and source/data hashes.

The harness checks the grand total and warning counts, not every vessel total or warning text. The regression suite checks those separately using an independent sequential calculation. Check the stress summary and reader counts rather than relying only on the exit code: the original harness is retained and does not turn aggregate mismatches into a failing exit status.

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

The application entry point is `com.amalitech.training.duatimber.BatchTally`. Existing evidence records the source layout and commands used at the time; it will be refreshed after the remaining review changes.
