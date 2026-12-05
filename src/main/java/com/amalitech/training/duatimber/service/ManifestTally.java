package com.amalitech.training.duatimber.service;

import com.amalitech.training.duatimber.io.ManifestFiles;
import com.amalitech.training.duatimber.model.TallyResult;
import com.amalitech.training.duatimber.reporting.ReportFormatter;

import java.io.IOException;
import java.nio.file.Path;
import java.time.Duration;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.concurrent.CompletionService;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.ExecutorCompletionService;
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
        TallyResult[] completed = new TallyResult[files.size()];
        Map<Future<TallyResult>, Integer> indexes = new LinkedHashMap<>();
        ExecutorService pool = Executors.newFixedThreadPool(threads);
        CompletionService<TallyResult> completion = new ExecutorCompletionService<>(pool);
        boolean allCompleted = false;
        long started = System.nanoTime();
        try {
            for (int i = 0; i < files.size(); i++) {
                Path file = files.get(i);
                indexes.put(completion.submit(() -> processor.processFile(file)), i);
            }
            for (int remaining = files.size(); remaining > 0; remaining--) {
                // Inspect completed work first, even when the time limit has just expired.
                Future<TallyResult> finished = completion.poll();
                if (finished == null) {
                    long timeLeft = timeoutNanos - (System.nanoTime() - started);
                    if (timeLeft > 0) {
                        finished = completion.poll(timeLeft, TimeUnit.NANOSECONDS);
                    }
                }
                if (finished == null) {
                    // A task may have finished just before its completion was queued.
                    for (var entry : indexes.entrySet()) {
                        if (entry.getKey().isDone() && !entry.getKey().isCancelled()) {
                            readResult(entry.getKey(), files.get(entry.getValue()));
                        }
                    }
                    throw new TimeoutException("manifest processing exceeded " + timeout);
                }
                int index = indexes.get(finished);
                completed[index] = readResult(finished, files.get(index));
            }
            allCompleted = true;
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw e;
        } finally {
            if (allCompleted) {
                pool.shutdown();
            } else {
                for (Future<TallyResult> result : indexes.keySet()) {
                    result.cancel(true);
                }
                pool.shutdownNow();
            }
            // Wait for reader cleanup; close preserves interruption status.
            pool.close();
        }
        if (Thread.currentThread().isInterrupted()) {
            throw new InterruptedException("manifest processing interrupted during cleanup");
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

    private static TallyResult readResult(Future<TallyResult> future, Path file)
            throws IOException, InterruptedException {
        try {
            return future.get();
        } catch (ExecutionException e) {
            Throwable cause = e.getCause() == null ? e : e.getCause();
            String detail = cause.getMessage();
            if (detail == null || detail.isBlank()) {
                detail = cause.getClass().getName();
            }
            throw new IOException("manifest failed: " + file + ": " + detail, cause);
        }
    }

    public void runOnce() throws Exception {
        long grand = tally(8);
        TallyResult result = new TallyResult(totals, overweightContainers, warnings());
        System.out.print(ReportFormatter.formatReport(result, grand));
    }
}
