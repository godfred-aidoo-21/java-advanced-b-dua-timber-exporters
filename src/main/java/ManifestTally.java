import java.io.BufferedReader;
import java.io.IOException;
import java.io.InterruptedIOException;
import java.nio.file.Path;
import java.time.Duration;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;

/** Processes manifests and prints the daily report. Known defects are documented in DIAGNOSIS.md. */
final class ManifestTally {
    // Only the thread coordinating the tally changes these combined results.
    final Map<String, Long> totals = new HashMap<>();   // kilograms loaded per vessel
    long overweightContainers = 0;                                   // containers over their legal limit
    final List<String> warnings = new ArrayList<>();     // one flag per overweight container

    // Each file task owns its collections and returns a completed snapshot.
    static TallyResult processFile(Path f) throws IOException {
        Map<String, Long> fileTotals = new LinkedHashMap<>();
        long fileOverweight = 0;
        List<String> fileWarnings = new ArrayList<>();
        long lineNumber = 0;
        try (BufferedReader r = ManifestFiles.openLog(f)) {
            String line;
            while ((line = r.readLine()) != null) {
                lineNumber++;
                // Cancellation is cooperative; a blocked read must return first.
                if (Thread.currentThread().isInterrupted()) {
                    throw new InterruptedIOException("manifest processing interrupted");
                }
                ManifestRecord record = ManifestRecord.parse(line, f, lineNumber);
                String key = record.vessel();
                String id = record.container();
                ConsignmentType type = record.type();
                long value = record.weight();
                ConsignmentType.WeightRule rule = type.rule();
                fileTotals.put(key, Math.addExact(fileTotals.getOrDefault(key, 0L), value));
                if (value > rule.limit()) {
                    fileOverweight++;
                    addWarning(fileWarnings, "Overweight: " + id + " on " + key + ", " + value
                            + " kg (" + rule.label() + " limit " + rule.limit() + ")");
                }
            }
        } catch (ArithmeticException e) {
            throw new IOException(f + ": line " + lineNumber
                    + ": vessel weight exceeds the supported range", e);
        } catch (IOException e) {
            throw new IOException("could not process " + f + ": " + e.getMessage(), e);
        }
        return new TallyResult(fileTotals, fileOverweight, fileWarnings);
    }

    // Called by the coordinating thread after collecting a worker result.
    private void combineResult(TallyResult result) {
        for (var entry : result.totals().entrySet()) {
            totals.merge(entry.getKey(), entry.getValue(), Math::addExact);
        }
        overweightContainers += result.overweightContainers();
        for (String warning : result.warnings()) {
            addWarning(warnings, warning);
        }
    }

    private static void addWarning(List<String> warnings, String msg) {
        boolean seen = false;
        for (String w : warnings) {
            if (w.equals(msg)) { seen = true; break; }
        }
        if (!seen) warnings.add(msg);
    }

    long tally(int threads) throws Exception {
        return tally(threads, Duration.ofMinutes(1));
    }

    // A shorter limit can be supplied when verifying timeout handling.
    long tally(int threads, Duration timeout) throws Exception {
        if (timeout.isZero() || timeout.isNegative()) {
            throw new IllegalArgumentException("processing timeout must be positive");
        }
        long timeoutNanos = timeout.toNanos();
        totals.clear(); overweightContainers = 0; warnings.clear();
        List<Path> files = ManifestFiles.listData();
        List<Future<TallyResult>> results = new ArrayList<>();
        List<TallyResult> completed = new ArrayList<>();

        // Java 21 closes the executor and waits for workers to release their resources.
        try (ExecutorService pool = Executors.newFixedThreadPool(threads)) {
            try {
                for (Path f : files) {
                    results.add(pool.submit(() -> processFile(f)));
                }
                pool.shutdown();
                if (!pool.awaitTermination(timeoutNanos, TimeUnit.NANOSECONDS)) {
                    throw new TimeoutException("manifest processing exceeded " + timeout);
                }
                // Collect every successful result before changing the combined totals.
                for (int i = 0; i < results.size(); i++) {
                    try {
                        completed.add(results.get(i).get());
                    } catch (ExecutionException e) {
                        throw new IOException("manifest failed: " + files.get(i) + ": "
                                + e.getCause().getMessage(), e.getCause());
                    }
                }
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                throw e;
            } finally {
                for (Future<TallyResult> result : results) {
                    result.cancel(true);
                }
                pool.shutdownNow();
            }
        }
        try {
            for (TallyResult result : completed) {
                combineResult(result);
            }
            long grand = 0;
            for (long weight : totals.values()) {
                grand = Math.addExact(grand, weight);
            }
            return grand;
        } catch (ArithmeticException e) {
            // Overflow invalidates the entire batch, including any results combined so far.
            totals.clear();
            overweightContainers = 0;
            warnings.clear();
            throw new IOException("combined weight exceeds the supported range", e);
        }
    }

    void runOnce() throws Exception {
        long grand = tally(8);
        System.out.println(totals.size() + " vessels loaded, " + grand + " kg in total.");
        System.out.println(overweightContainers + " containers over their legal limit, for example:");
        warnings.stream().limit(5).forEach(w -> System.out.println("  " + w));
    }
}
