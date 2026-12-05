import java.nio.file.Files;
import java.util.concurrent.atomic.AtomicInteger;

/** Repeats the tally and compares its results with the expected answer. */
final class StressHarness {
    private StressHarness() {}

    static void stress(int runs, int threads) throws Exception {
        String[] e = Files.readString(ManifestFiles.DATA.resolve("EXPECTED.txt")).trim().split(",");
        long expGrand = Long.parseLong(e[0]), expScalar = Long.parseLong(e[1]);
        int expWarnings = Integer.parseInt(e[2]);
        AtomicInteger crashedWorkers = new AtomicInteger();
        Thread.setDefaultUncaughtExceptionHandler((t, ex) -> crashedWorkers.incrementAndGet());
        ManifestFiles.READERS_OPENED.set(0);
        ManifestFiles.READERS_CLOSED.set(0);
        int wrong = 0, crashedRuns = 0, shown = 0;
        for (int i = 0; i < runs; i++) {
            int before = crashedWorkers.get();
            ManifestTally job = new ManifestTally();
            long grand = job.tally(threads);
            boolean crashed = crashedWorkers.get() > before;
            boolean bad = grand != expGrand || job.overweightContainers() != expScalar || job.warnings().size() != expWarnings;
            if (crashed) crashedRuns++;
            if (bad) wrong++;
            if ((crashed || bad) && shown++ < 10) {
                System.out.println("run " + i + ": grand " + grand + " (expected " + expGrand + "), overweight containers "
                        + job.overweightContainers() + " (expected " + expScalar + "), overweight flags " + job.warnings().size()
                        + " (expected " + expWarnings + ")" + (crashed ? ", a worker thread crashed" : ""));
            }
        }
        System.out.println("--- " + runs + " runs on " + threads + " threads: " + wrong + " wrong, "
                + crashedRuns + " with a crashed worker, " + (runs - wrong) + " correct");
        System.out.println("--- log readers opened: " + ManifestFiles.READERS_OPENED.get() + ", closed: " + ManifestFiles.READERS_CLOSED.get());
    }
}
