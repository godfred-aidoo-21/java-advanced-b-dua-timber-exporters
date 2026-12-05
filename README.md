# Dua Timber Exporters

A Java command-line application for processing timber shipping manifests. It calculates the weight loaded onto each vessel and flags containers that exceed the limit for their consignment type.

## Current status

Concurrent aggregation, reader cleanup, worker failure handling, timeouts and explicit consignment rules have been implemented. Invalid records identify the file, line and reason. Regression checks have exposed a remaining weight-overflow defect; final verification is still pending.

See [DIAGNOSIS.md](DIAGNOSIS.md) for the findings and [evidence-before/](evidence-before/) for recorded stress-test results. The current output should not be used to clear shipments.

## Requirements

- JDK 21 or later, with `java` and `javac` available in your terminal.
- No external libraries are required.

Run all commands from the project root, where `pom.xml` and the `data/` directory are located. In IntelliJ, set the run configuration's working directory to this folder.

## Build and run

Compile the application:

```shell
javac --release 21 -d target/classes -sourcepath src/main/java src/main/java/BatchTally.java
```

Process the manifests:

```shell
java -cp target/classes BatchTally run
```

The report includes the vessel count, combined weight in kilograms, overweight-container count, and up to five example warnings. Normal processing uses eight worker threads. Omitting `run` also starts normal processing.

## Manifest format

Each `.log` file in `data/` represents a vessel manifest. Each line contains four comma-separated fields, without a header:

```text
vessel,container ID,consignment type,weight in kilograms
```

For example:

```text
VESSEL_001,DUA001-01,EXPORT,24363
```

The legal limits are:

| Consignment type | Maximum weight per container |
| --- | ---: |
| DOMESTIC | 28,000 kg |
| EXPORT | 26,000 kg |

A container is flagged only when its weight exceeds its limit. A container exactly at the limit is allowed. These limits apply to individual containers; the application does not check a vessel-wide weight limit.

## Stress testing

Run 200 repetitions using 16 worker threads:

```shell
java -cp target/classes BatchTally stress
```

Specify the repetition count followed by the worker count:

```shell
java -cp target/classes BatchTally stress 500 8
```

For comparison, run with one worker:

```shell
java -cp target/classes BatchTally stress 200 1
```

The harness compares the combined weight, overweight-container count, and warning count against `data/EXPECTED.txt`. It reports mismatches, runs with detected worker crashes, and reader opening/closing counts. It does not compare every vessel total or warning message. Currently, an exit code of zero does not guarantee a successful tally; check the reported results.

## Regression checks

Run these commands from the project root using JDK 21 or later:

```powershell
javac --release 21 -d target/classes -sourcepath src/main/java src/main/java/BatchTally.java
javac --release 21 -cp target/classes -d target/test-classes src/test/java/TallyChecks.java
java -cp "target/classes;target/test-classes" TallyChecks
```

On Linux or macOS, use `:` instead of `;` between the classpath entries.

The suite needs no external test libraries. It runs explicitly with the command above; `mvn test` does not automatically run it. It prints each result and exits nonzero if any check fails.

Checks cover immutable results, weight boundaries, exact report wording, every sample vessel total and warning, duplicate messages, invalid input, failed batches, timeout, interruption, reader/executor cleanup, compiler enforcement for new types, and weight overflow.

Batch fixtures run in separate Java processes under temporary directories inside `target/`, so they cannot overwrite the supplied `data/` files. The sample-data checks only read those files. Temporary fixtures are removed after the run. Source files are not modified by the enum extension check.

Current result: 10 test groups pass and 3 overflow checks fail. Very large combined weights can wrap into negative totals; that defect remains to be fixed.

## Sample data

The supplied dataset contains 150 manifests with 60 containers each, for 9,000 container records. Its expected results are:

| Measure | Expected value |
| --- | ---: |
| Vessels | 150 |
| Combined weight | 191,802,923 kg |
| Overweight containers | 251 |
| Warning entries | 251 |

To recreate the sample data:

```shell
java -cp target/classes BatchTally generate
```

This deletes existing `.log` files in `data/` and replaces `EXPECTED.txt`. Use it only for sample data, never against operational manifests. Generation uses a fixed random seed so the dataset is repeatable.

## Project structure

```text
java-advanced-b-dua-timber-exporters/
├── src/
│   ├── main/
│   │   └── java/
│   │       ├── BatchTally.java            # Command-line entry point
│   │       ├── ManifestTally.java         # Manifest processing and reporting
│   │       ├── ManifestFiles.java         # File discovery and reader counters
│   │       ├── TallyResult.java           # Immutable processing results
│   │       ├── ConsignmentType.java       # Consignment weight rules
│   │       ├── ManifestRecord.java        # Record parsing and validation
│   │       ├── SampleDataGenerator.java   # Sample-data generation
│   │       └── StressHarness.java         # Repeated result checks
│   └── test/
│       └── java/
│           └── TallyChecks.java           # Regression checks
├── data/                                  # Sample manifests and expected results
├── evidence-before/                       # Baseline test output and run details
├── DIAGNOSIS.md                           # Observed failures and root causes
├── README.md                              # Project documentation and test instructions
├── pom.xml                                # Maven project configuration
├── .gitignore                             # Files excluded from Git
└── target/                                # Generated build files; ignored by Git
```

