import java.io.BufferedReader;
import java.io.IOException;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;

/** Processes manifests and prints the daily report. Known defects are documented in DIAGNOSIS.md. */
final class ManifestTally {
    // Shared tallies. These are final, so they are safe to share... right?
    final Map<String, Long> totals = new HashMap<>();   // kilograms loaded per vessel
    long overweightContainers = 0;                                   // containers over their legal limit
    final List<String> warnings = new ArrayList<>();     // one flag per overweight container

    // Read one log file and add its records to the shared tallies.
    void processFile(Path f) {
        try {
            BufferedReader r = ManifestFiles.openLog(f);
            String line;
            while ((line = r.readLine()) != null) {
                String[] p = line.split(",");
                String key = p[0];
                String id = p[1];
                String type = p[2];
                long value = Long.parseLong(p[3]);
                if (type.equals("DOMESTIC")) {
                    totals.put(key, totals.getOrDefault(key, 0L) + value);
                    if (value > 28000) {
                        overweightContainers = overweightContainers + 1;
                        addWarning("Overweight: " + id + " on " + key + ", " + value + " kg (domestic limit 28000)");
                    }
                } else if (type.equals("EXPORT")) {
                    totals.put(key, totals.getOrDefault(key, 0L) + value);
                    if (value > 26000) {
                        overweightContainers = overweightContainers + 1;
                        addWarning("Overweight: " + id + " on " + key + ", " + value + " kg (export limit 26000)");
                    }
                }
            }
        } catch (IOException e) {
            System.out.println("could not read " + f + ": " + e.getMessage());
        }
    }

    void addWarning(String msg) {
        boolean seen = false;
        for (String w : warnings) {
            if (w.equals(msg)) { seen = true; break; }
        }
        if (!seen) warnings.add(msg);
    }

    long tally(int threads) throws Exception {
        totals.clear(); overweightContainers = 0; warnings.clear();
        ExecutorService pool = Executors.newFixedThreadPool(threads);
        for (Path f : ManifestFiles.listData()) pool.execute(() -> processFile(f));
        pool.shutdown();
        pool.awaitTermination(1, TimeUnit.MINUTES);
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
