import java.io.BufferedReader;
import java.io.IOException;
import java.nio.file.Path;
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
        try (BufferedReader r = ManifestFiles.openLog(f)) {
            String line;
            while ((line = r.readLine()) != null) {
                String[] p = line.split(",");
                String key = p[0];
                String id = p[1];
                String type = p[2];
                long value = Long.parseLong(p[3]);
                if (type.equals("DOMESTIC")) {
                    fileTotals.put(key, fileTotals.getOrDefault(key, 0L) + value);
                    if (value > 28000) {
                        fileOverweight++;
                        addWarning(fileWarnings, "Overweight: " + id + " on " + key + ", " + value
                                + " kg (domestic limit 28000)");
                    }
                } else if (type.equals("EXPORT")) {
                    fileTotals.put(key, fileTotals.getOrDefault(key, 0L) + value);
                    if (value > 26000) {
                        fileOverweight++;
                        addWarning(fileWarnings, "Overweight: " + id + " on " + key + ", " + value
                                + " kg (export limit 26000)");
                    }
                }
            }
        } catch (IOException e) {
            throw new IOException("could not read " + f + ": " + e.getMessage(), e);
        }
        return new TallyResult(fileTotals, fileOverweight, fileWarnings);
    }

    // Called by the coordinating thread after collecting a worker result.
    private void combineResult(TallyResult result) {
        for (var entry : result.totals().entrySet()) {
            totals.merge(entry.getKey(), entry.getValue(), Long::sum);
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
        totals.clear(); overweightContainers = 0; warnings.clear();
        ExecutorService pool = Executors.newFixedThreadPool(threads);
        List<Future<TallyResult>> results = new ArrayList<>();
        List<Path> files = ManifestFiles.listData();
        for (Path f : files) {
            results.add(pool.submit(() -> processFile(f)));
        }
        pool.shutdown();
        pool.awaitTermination(1, TimeUnit.MINUTES);
        // Collect every successful result before changing the combined totals.
        List<TallyResult> completed = new ArrayList<>();
        for (int i = 0; i < results.size(); i++) {
            try {
                completed.add(results.get(i).get());
            } catch (ExecutionException e) {
                throw new IOException("manifest failed: " + files.get(i) + ": "
                        + e.getCause().getMessage(), e.getCause());
            }
        }
        for (TallyResult result : completed) {
            combineResult(result);
        }
        long grand = 0;
        for (long v : totals.values()) grand += v;
        return grand;
    }

    void runOnce() throws Exception {
        long grand = tally(8);
        System.out.println(totals.size() + " vessels loaded, " + grand + " kg in total.");
        System.out.println(overweightContainers + " containers over their legal limit, for example:");
        warnings.stream().limit(5).forEach(w -> System.out.println("  " + w));
    }
}
