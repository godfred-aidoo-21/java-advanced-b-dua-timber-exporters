# Diagnosis

The observations below describe the original program before fixes. The original check-in is preserved in the first Git commit. Current design decisions and verification results are in [README.md](README.md).

## What happened when the program ran

The sample data contains 150 vessels and 9,000 containers. The expected result is 191,802,923 kg, with 251 overweight containers and 251 warning entries.

The tests used Java 21 on Windows. Each row below is a separate stress test:

| Test | Runs | Wrong results | Runs with a crashed worker | Readers opened / closed |
| --- | ---: | ---: | ---: | ---: |
| 16 workers, first test | 200 | 200 | 8 | 30,000 / 0 |
| 16 workers, second test | 200 | 200 | 13 | 30,000 / 0 |
| 16 workers, third test | 200 | 200 | 9 | 30,000 / 0 |
| 1 worker | 200 | 0 | 0 | 30,000 / 0 |

The first tests used the existing compiled classes. After compiling the unchanged source, another 200 runs with 16 workers were all wrong, with worker crashes in 8 runs. Another 200 runs with one worker all passed. Both fresh-build tests again opened 30,000 readers and explicitly closed none.

A normal run also threw ConcurrentModificationException and reported 167 vessels, even though there are only 150. A debugger check before printing caught another impossible count of 151 vessels, with 150 readers opened and none closed.

Wrong results occurred even without detected worker crashes. All stress processes still exited with code 0, which normally signals success.

## Why it happens

1. **Workers change the same vessel map.** HashMap is not safe for concurrent changes. Even when workers process different vessels, they still change the map's shared internal structure. This can corrupt its entries and vessel count. If files ever share a vessel, the separate read-and-update operation can also lose weight additions. Making the reference final does not make the map safe.

2. **Workers can lose counter updates.** Increasing overweightContainers involves reading, adding and writing. Two workers can both read 10 and both write 11, losing one increment. Crashes can also lower the count by leaving records unread; the tests do not isolate how much each cause contributes.

3. **The warning list changes while another worker reads it.** addWarning() loops through an ArrayList that other workers can modify. This explains the observed ConcurrentModificationException. The failed task stops reading its manifest, so later containers are missed. Concurrent additions and the separate duplicate check are also unsafe.

These problems depend on worker timing, which changes between runs. That explains the intermittent crashes and varying answers.

4. **Manifest readers are never explicitly closed.** processFile() opens a reader but does not close it, even after a successful read. This happens consistently, including with one worker. It risks exhausting file handles, although the tests did not actually reach that point. The reader counters also count opening and closing attempts before those operations finish.

5. **Failures do not stop the final report.** Worker exceptions do not automatically reach the main thread. Reading errors are printed and then ignored. The program can therefore print incomplete results as if processing succeeded.

6. **The wait can end before the work finishes.** tally() waits up to one minute but ignores whether that wait timed out. It could start adding results while workers are still changing them. Cleanup is also not guaranteed on exceptional paths. These risks were found in the code; the tests did not trigger a timeout.

7. **Some input problems are silently missed or crash a worker.** Unknown types, including a future TRANSHIPMENT type, are ignored completely. Missing fields or invalid weights can crash a task. Negative weights are accepted, and very large totals can overflow. These are findings from reading the code, not failures reproduced with the supplied data.

## Why it matters

The biggest risk is missing an overweight container while presenting a successful report. Clerks could clear a shipment that leads to a fine or refusal. Wrong totals also make loading figures unreliable, while leaked resources could eventually stop processing altogether.

The earlier missing-data-folder error was a separate launch issue: the working directory was wrong. It was resolved without changing code.

## Original evidence

The raw stress-test output and run details are in evidence-before/. The earlier normal-run output remains available in the initial Git commit.

From the project directory, the initial stress commands were:

```text
java -cp target/classes BatchTally stress 200 16
java -cp target/classes BatchTally stress 200 1
```

The fresh-build commands below were used with the original single-file source, preserved in Git history:

```text
javac --release 21 -g -d target/diagnosis-classes src/main/java/BatchTally.java
java -cp target/diagnosis-classes BatchTally stress 200 16
java -cp target/diagnosis-classes BatchTally stress 200 1
```

The harness checks the grand total and counts, not every vessel total or warning message. Its crash count is also subject to handler timing. The sample weights never exceed the domestic limit, so domestic boundaries need separate checks. Passing the stress test alone will not prove every rule is correct.

## Follow-up after fixes

All 17 regression test groups now pass through Maven, including the overflow checks that initially failed and the later review checks. Three repeated 200-run tests with 16 workers, a 200-run single-worker control and 500 runs with 32 workers all passed. Every reader opened in those 1,300 stress runs was closed.

The original observations above are kept as the baseline. The final design, input-error improvement, limitations and before/after comparison are documented in [README.md](README.md). Raw corrected stress results are in [evidence-after/](evidence-after/).
