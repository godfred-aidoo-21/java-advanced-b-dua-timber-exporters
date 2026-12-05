package com.amalitech.training.duatimber.service;

import com.amalitech.training.duatimber.io.ManifestFiles;
import com.amalitech.training.duatimber.model.TallyResult;
import com.amalitech.training.duatimber.reporting.ReportFormatter;

import java.io.IOException;
import java.nio.file.Path;
import java.time.Duration;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;

/** Coordinates parallel manifest processing, combines completed results, and prints the daily report. */
public final class ManifestTally {
    private final ManifestProcessor processor;
    // Only the thread coordinating the tally changes these combined results.
    private final Map<String, Long> totals = new HashMap<>();
    private long overweightContainers = 0;
    private final Set<String> warnings = new LinkedHashSet<>();

    public ManifestTally() {
        this(new ManifestProcessor());
    }

    public ManifestTally(ManifestProcessor processor) {
        this.processor = Objects.requireNonNull(processor);
    }

    // Return snapshots so callers cannot change the results or observe later resets.
    public Map<String, Long> totals() {
        return Map.copyOf(totals);
    }

    public long overweightContainers() {
        return overweightContainers;
    }

    public List<String> warnings() {
        return List.copyOf(warnings);
    }

    // Called by the coordinating thread after collecting a worker result.
    private void combineResult(TallyResult result) {
        for (var entry : result.totals().entrySet()) {
            totals.merge(entry.getKey(), entry.getValue(), Math::addExact);
        }
        overweightContainers += result.overweightContainers();
        warnings.addAll(result.warnings());
    }

    public long tally(int threads) throws Exception {
        return tally(threads, Duration.ofMinutes(1));
    }

    // A shorter limit can be supplied when verifying timeout handling.
    public long tally(int threads, Duration timeout) throws Exception {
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
                    results.add(pool.submit(() -> processor.processFile(f)));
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

    public void runOnce() throws Exception {
        long grand = tally(8);
        TallyResult result = new TallyResult(totals, overweightContainers, warnings());
        System.out.print(ReportFormatter.formatReport(result, grand));
    }
}
