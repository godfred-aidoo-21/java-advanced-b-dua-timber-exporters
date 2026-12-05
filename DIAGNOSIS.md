# Diagnosis check-in: observations before fixes

No Java source changes have been made. These observations were collected before attempting fixes.

## Setup and evidence

- Sample data: 150 vessel manifests, 60 records per file (9,000 records).
- Expected answer from data/EXPECTED.txt: 191,802,923 kg; 251 overweight containers; 251 warning entries.
- Working directory: the project directory containing data/.
- Baseline stress runtime: Eclipse Adoptium JDK 21.0.13.9-hotspot on Windows.
- The existing target/classes files were used without recompilation. These results describe that supplied build; a fresh source build remains to be verified before fixes.
- Raw stress output, stderr, timestamps, commands and Java exit codes are in evidence-before/.

## Observations

| Test | Runs | Wrong | Runs with crashed workers | Correct | Readers opened | Readers closed |
| --- | ---: | ---: | ---: | ---: | ---: | ---: |
| 16 threads, repetition 1 | 200 | 200 | 8 | 0 | 30,000 | 0 |
| 16 threads, repetition 2 | 200 | 200 | 13 | 0 | 30,000 | 0 |
| 16 threads, repetition 3 | 200 | 200 | 9 | 0 | 30,000 | 0 |
| 1 thread, control | 200 | 0 | 0 | 200 | 30,000 | 0 |

Reproduce each multithreaded test with:

```text
java -cp target/classes BatchTally stress 200 16
```

Reproduce the control with:

```text
java -cp target/classes BatchTally stress 200 1
```

Use the Java 21 executable recorded in the metadata files to match the runtime.

- All 600 multithreaded runs produced wrong results, but only 30 had a detected worker crash. Crashes alone do not explain all wrong results.
- Worker crashes were intermittent: the number of affected runs varied between repetitions. A normal Java 21 run printed ConcurrentModificationException stack traces originating in addWarning(), continued reporting results, and reported 167 vessels, 157,931,170 kg and 232 overweight containers. Output is saved in baseline-run-java21.txt, with PowerShell formatting around stderr.
- The vessel count of 167 is impossible for these 150 vessel manifests and indicates corrupted tally state.
- Every single-threaded control run passed the harness checks. In this sample, incorrect results and worker crashes were associated with concurrent processing; this does not prove they require a large dataset or happen on every future concurrent run.
- Reader accounting failed consistently in all four tests: 30,000 opened and zero closed per test. This also occurs without concurrency. Actual exhaustion of available file handles was not observed.
- All four stress processes returned Java exit code 0 despite failures. The harness counts uncaught worker exceptions instead of printing their stack traces, so empty stderr is not evidence that no workers crashed.
- The earlier NoSuchFileException for data was a deterministic launch configuration issue when the working directory did not contain data/. Setting the project working directory resolved it.

## Initial explanations to investigate

Source inspection shows shared mutable HashMap, ArrayList and scalar counter state accessed by workers without synchronization. In addWarning(), iteration can overlap another worker's list modification, explaining the observed ConcurrentModificationException. Scheduling varies between runs, making this failure intermittent. The other shared-state races need to be traced individually rather than attributing every wrong total to the list exception.

processFile() opens a reader without closing it. This matches the consistently unmatched reader counts. Worker task failures also do not reliably prevent a final report from being printed.

## Business risk

The most dangerous observed behaviour is reporting incomplete or incorrect overweight results as a successful tally: a clerk may clear a vessel while an overweight container is missed, risking fines or refused shipment. Wrong weight totals also undermine loading decisions. Resource leaks threaten continued operation as more manifests are processed, although exhaustion was not reproduced here.

These are baseline observations and initial explanations, not a claim that all defects have been diagnosed or fixed. The harness checks aggregate totals and warning counts; it does not verify every vessel total or warning text.
