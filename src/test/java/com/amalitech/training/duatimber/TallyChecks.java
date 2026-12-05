package com.amalitech.training.duatimber;

import com.amalitech.training.duatimber.io.ManifestFiles;
import com.amalitech.training.duatimber.model.TallyResult;
import com.amalitech.training.duatimber.model.ConsignmentType;
import com.amalitech.training.duatimber.model.ManifestRecord;
import com.amalitech.training.duatimber.reporting.ReportFormatter;
import com.amalitech.training.duatimber.service.ManifestProcessor;
import com.amalitech.training.duatimber.service.ManifestTally;
import com.amalitech.training.duatimber.tools.ReaderTracker;
import com.amalitech.training.duatimber.tools.StressHarness;

import com.sun.source.tree.ClassTree;
import com.sun.source.tree.VariableTree;
import com.sun.source.util.JavacTask;
import com.sun.source.util.Trees;

import java.io.IOException;
import java.io.FileNotFoundException;
import java.io.BufferedReader;
import java.io.InterruptedIOException;
import java.io.Reader;
import java.nio.file.Files;
import java.nio.file.NoSuchFileException;
import java.nio.file.Path;
import java.time.Duration;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import javax.tools.Diagnostic;
import javax.tools.DiagnosticCollector;
import javax.tools.JavaFileObject;
import javax.tools.ToolProvider;

/** Dependency-free regression suite. Run from the project root; see README.md. */
public class TallyChecks {
    private static final ReaderTracker READERS = new ReaderTracker();
    private static final ManifestProcessor PROCESSOR = new ManifestProcessor(READERS);
    private static int passed;
    private static int failed;
    private static Path scratch;

    @FunctionalInterface
    interface Check { void run() throws Exception; }

    public static void main(String[] args) throws Exception {
        if (args.length != 0) {
            child(args[0]);
            return;
        }
        Files.createDirectories(Path.of("target"));
        scratch = Files.createTempDirectory(Path.of("target").toAbsolutePath(), "tally-checks-");
        try {
            test("immutable result snapshots", TallyChecks::immutableResults);
            test("surrounding field whitespace is accepted", () -> {
                ManifestRecord record = ManifestRecord.parse(" V , C , EXPORT , 1 ", scratch.resolve("spaces.log"), 1);
                require(record.vessel().equals("V") && record.container().equals("C")
                        && record.type().name().equals("EXPORT") && record.weight() == 1,
                        "surrounding field whitespace was not removed");
            });
            test("completed failure is reported before timeout", () -> runChild("failure-priority"));
            test("worker error without a message has useful context", () -> runChild("error-message"));
            test("harness restores its handler on success and failure", () -> runChild("handler-restore"));
            test("both legal limits and exact warning text", TallyChecks::boundaries);
            test("invalid input identifies file, line and reason", TallyChecks::invalidInput);
            test("reader opening and closing counts", TallyChecks::readerCounts);
            test("shared vessels, duplicates, report and repeated calls", () -> runChild("batch"));
            test("failed tasks publish no partial report and can be retried", () -> runChild("failure"));
            test("timeouts and interruption release workers and readers", () -> runChild("completion"));
            test("missing data directory fails cleanly", () -> runChild("missing"));
            test("new consignment requires a rule at compile time", TallyChecks::extensionCheck);
            test("every sample vessel and warning on 1, 8, 16 and 32 workers", TallyChecks::sampleResults);
            test("per-manifest weight overflow is rejected", TallyChecks::fileOverflow);
            test("cross-file vessel overflow is rejected", () -> runChild("overflow-files"));
            test("grand-total overflow is rejected", () -> runChild("overflow-grand"));
        } finally {
            try (var paths = Files.walk(scratch)) {
                for (Path path : paths.sorted(Comparator.reverseOrder()).toList()) Files.delete(path);
            }
        }
        System.out.println("Results: " + passed + " passed, " + failed + " failed.");
        if (failed != 0) throw new AssertionError("Regression checks failed");
    }

    private static void test(String name, Check check) {
        try {
            check.run();
            passed++;
            System.out.println("PASS: " + name);
        } catch (Exception | AssertionError error) {
            failed++;
            System.out.println("FAIL: " + name + " -- " + error.getMessage());
        }
    }

    private static void require(boolean condition, String reason) {
        if (!condition) throw new AssertionError(reason);
    }

    private static void immutableResults() {
        var totals = new LinkedHashMap<String, Long>();
        totals.put("V2", 2L);
        totals.put("V1", 1L);
        var warnings = new ArrayList<>(List.of("first", "second"));
        var result = new TallyResult(totals, 1, warnings);
        totals.clear();
        warnings.clear();
        require(new ArrayList<>(result.totals().keySet()).equals(List.of("V2", "V1")), "totals or order changed");
        require(result.warnings().equals(List.of("first", "second")) && result.overweightContainers() == 1, "snapshot changed");
        try {
            result.totals().clear();
            throw new AssertionError("totals can be changed");
        } catch (UnsupportedOperationException expected) {}
        try {
            result.warnings().add("third");
            throw new AssertionError("warnings can be changed");
        } catch (UnsupportedOperationException expected) {}
    }

    private static void boundaries() throws Exception {
        Path file = scratch.resolve("boundaries.log");
        Files.writeString(file, "V,E1,EXPORT,25999\nV,E2,EXPORT,26000\nV,E3,EXPORT,26001\n"
                + "V,D1,DOMESTIC,27999\nV,D2,DOMESTIC,28000\nV,D3,DOMESTIC,28001\nV,Z,DOMESTIC,0\n");
        var result = PROCESSOR.processFile(file);
        require(result.totals().equals(Map.of("V", 162000L)), "wrong weight total");
        require(result.overweightContainers() == 2, "limits must be strictly exceeded");
        require(result.warnings().equals(List.of(
                "Overweight: E3 on V, 26001 kg (export limit 26000)",
                "Overweight: D3 on V, 28001 kg (domestic limit 28000)")), "warning text changed");
        balanced();
    }

    private static void invalidInput() throws Exception {
        Path file = scratch.resolve("invalid.log");
        String[][] cases = {
            {"V,C,TRANSHIPMENT,1", "unknown consignment type"},
            {"V,C,EXPORT", "expected 4 fields"}, {"V,C,EXPORT,1,extra", "expected 4 fields"},
            {",C,EXPORT,1", "must not be blank"}, {"V, ,EXPORT,1", "must not be blank"},
            {"V,C,EXPORT,-1", "must not be negative"}, {"V,C,EXPORT,nope", "whole number"},
            {"V,C,EXPORT,1.5", "whole number"}, {"V,C,EXPORT,9223372036854775808", "supported range"},
            {"V,C,EXPORT,", "whole number"}, {"", "expected 4 fields"}
        };
        for (String[] input : cases) {
            Files.writeString(file, "V,GOOD,EXPORT,1\n" + input[0] + "\n");
            try {
                PROCESSOR.processFile(file);
                throw new AssertionError("invalid record accepted: " + input[0]);
            } catch (IOException expected) {
                String message = expected.getMessage();
                require(message.contains(file.toString()) && message.contains("line 2")
                        && message.contains(input[1]), "incomplete error: " + message);
            }
            balanced();
        }
    }

    private static void readerCounts() throws Exception {
        int opened = READERS.opened();
        try {
            READERS.open(scratch.resolve("missing.log"));
            throw new AssertionError("missing file opened");
        } catch (FileNotFoundException expected) {
            require(expected.getMessage().contains("missing.log"), "missing-file error lost its filename");
        }
        require(READERS.opened() == opened, "failed open counted");
        Path file = scratch.resolve("reader.log");
        Files.writeString(file, "V,C,EXPORT,1\n");
        var reader = READERS.open(file);
        int closed = READERS.closed();
        reader.close();
        reader.close();
        require(READERS.closed() == closed + 1, "double close counted twice");
        int trackedOpened = READERS.opened();
        int trackedClosed = READERS.closed();
        new ManifestProcessor().processFile(file);
        require(READERS.opened() == trackedOpened && READERS.closed() == trackedClosed,
                "normal processing changed unrelated harness counters");
        ReaderTracker separateReaders = new ReaderTracker();
        new ManifestProcessor(separateReaders).processFile(file);
        require(separateReaders.opened() == 1 && separateReaders.closed() == 1,
                "separate tracker did not count its own reader");
        require(READERS.opened() == trackedOpened && READERS.closed() == trackedClosed,
                "reader trackers leaked state between runs");
        balanced();
    }

    private static void sampleResults() throws Exception {
        Map<String, Long> totals = new HashMap<>();
        var warnings = new HashSet<String>();
        long count = 0;
        // Independent sequential calculation: no production parser or weight-rule methods.
        for (Path file : ManifestFiles.listData()) {
            for (String line : Files.readAllLines(file)) {
                String[] fields = line.split(",");
                long weight = Long.parseLong(fields[3]);
                totals.merge(fields[0], weight, Long::sum);
                boolean export = fields[2].equals("EXPORT");
                long limit = export ? 26000 : 28000;
                if (weight > limit) {
                    count++;
                    warnings.add("Overweight: " + fields[1] + " on " + fields[0] + ", " + weight
                            + " kg (" + (export ? "export" : "domestic") + " limit " + limit + ")");
                }
            }
        }
        List<String> warningOrder = null;
        for (int threads : new int[] {1, 8, 16, 32}) {
            var job = new ManifestTally(PROCESSOR);
            require(job.tally(threads) == 191802923L && job.totals().size() == 150, "wrong sample totals");
            require(job.totals().equals(totals), "incorrect per-vessel total");
            require(job.overweightContainers() == count && count == 251, "incorrect overweight count");
            require(new HashSet<>(job.warnings()).equals(warnings) && job.warnings().size() == warnings.size(), "wrong warnings");
            if (warningOrder != null) require(job.warnings().equals(warningOrder), "unstable warning order");
            warningOrder = List.copyOf(job.warnings());
        }
        clean();
    }

    private static void extensionCheck() throws Exception {
        Path directory = Files.createDirectory(scratch.resolve("extension"));
        Path file = directory.resolve("ConsignmentType.java");
        var compiler = ToolProvider.getSystemJavaCompiler();
        require(compiler != null, "tests require a JDK");
        Path sourceFile = Path.of("src/main/java", ConsignmentType.class.getName().replace('.', '/') + ".java");
        String source = Files.readString(sourceFile);
        int insertionPoint;
        try (var manager = compiler.getStandardFileManager(null, null, null)) {
            JavacTask task = (JavacTask) compiler.getTask(null, manager, null,
                    List.of("--release", "21", "-proc:none"), null,
                    manager.getJavaFileObjects(sourceFile.toFile()));
            var unit = task.parse().iterator().next();
            ClassTree declaration = (ClassTree) unit.getTypeDecls().stream()
                    .filter(tree -> tree instanceof ClassTree type
                            && type.getSimpleName().contentEquals(ConsignmentType.class.getSimpleName()))
                    .findFirst().orElseThrow();
            VariableTree firstConstant = (VariableTree) declaration.getMembers().stream()
                    .filter(tree -> tree instanceof VariableTree variable
                            && variable.getName().contentEquals(ConsignmentType.values()[0].name()))
                    .findFirst().orElseThrow();
            insertionPoint = Math.toIntExact(Trees.instance(task).getSourcePositions()
                    .getStartPosition(unit, firstConstant));
        }
        require(insertionPoint >= 0, "enum constant has no source position");
        // Extend the actual production enum in a temporary copy; layout does not matter.
        Files.writeString(file, source.substring(0, insertionPoint) + "TRANSHIPMENT,\n"
                + source.substring(insertionPoint));
        var diagnostics = new DiagnosticCollector<JavaFileObject>();
        try (var manager = compiler.getStandardFileManager(diagnostics, null, null)) {
            boolean success = compiler.getTask(null, manager, diagnostics,
                    List.of("--release", "21", "-d", directory.toString()), null,
                    manager.getJavaFileObjects(file.toFile())).call();
            require(!success && diagnostics.getDiagnostics().stream().anyMatch(d ->
                    d.getKind() == Diagnostic.Kind.ERROR && d.getMessage(java.util.Locale.ENGLISH)
                            .contains("does not cover all possible input values")), "missing rule was not caught by compiler");
        }
    }

    private static void fileOverflow() throws Exception {
        Path file = scratch.resolve("overflow.log");
        Files.writeString(file, "V,C1,EXPORT,9223372036854775806\nV,C2,EXPORT,1\n");
        require(PROCESSOR.processFile(file).totals().get("V") == Long.MAX_VALUE,
                "largest supported vessel total was rejected");
        Files.writeString(file, "V,C1,EXPORT,9223372036854775807\nV,C2,EXPORT,1\n");
        try {
            var result = PROCESSOR.processFile(file);
            throw new AssertionError("overflow accepted as " + result.totals().get("V") + " kg");
        } catch (IOException expected) {
            require(expected.getMessage().contains(file.toString()) && expected.getMessage().contains("line 2")
                    && expected.getMessage().contains("vessel weight exceeds the supported range")
                    && expected.getCause() instanceof ArithmeticException, "wrong per-manifest overflow error");
        }
        balanced();
    }

    private static void runChild(String mode) throws Exception {
        Path directory = Files.createDirectory(scratch.resolve(mode));
        String[] entries = System.getProperty("java.class.path").split(java.io.File.pathSeparator);
        for (int i = 0; i < entries.length; i++) entries[i] = Path.of(entries[i]).toAbsolutePath().toString();
        String classpath = String.join(java.io.File.pathSeparator, entries);
        Path log = directory.resolve("output.txt");
        String java = Path.of(System.getProperty("java.home"), "bin", "java").toString();
        Process process = new ProcessBuilder(java, "-cp", classpath, TallyChecks.class.getName(), mode)
                .directory(directory.toFile()).redirectErrorStream(true).redirectOutput(log.toFile()).start();
        if (!process.waitFor(30, TimeUnit.SECONDS)) {
            process.destroyForcibly().waitFor();
            throw new AssertionError("child process did not finish");
        }
        require(process.exitValue() == 0, Files.readString(log).strip());
        if (mode.equals("failure")) {
            require(Files.readString(log).isEmpty(), "failed batch printed a partial report");
        }
    }

    private static void child(String mode) throws Exception {
        if (mode.equals("missing")) {
            var job = new ManifestTally(PROCESSOR);
            try { job.tally(4); throw new AssertionError("missing directory accepted"); }
            catch (NoSuchFileException expected) {
                require(expected.getFile().equals(ManifestFiles.DATA.toString()), "wrong missing-directory error");
            }
            empty(job);
            return;
        }
        require(!Files.exists(Path.of("data")), "child fixture must start in a fresh directory");
        Files.createDirectory(Path.of("data"));
        Path first = Path.of("data/a.log");
        Path second = Path.of("data/b.log");
        if (mode.equals("failure-priority")) {
            Files.writeString(first, "V,C,EXPORT,1\n");
            Files.writeString(second, "V,BAD,EXPORT,nope\n");
            CountDownLatch slowReaderStarted = new CountDownLatch(1);
            ReaderTracker readers = new ReaderTracker(file -> {
                if (file.getFileName().toString().equals("a.log")) {
                    return new BufferedReader(new Reader() {
                        @Override
                        public int read(char[] buffer, int offset, int length) throws IOException {
                            slowReaderStarted.countDown();
                            try {
                                new CountDownLatch(1).await();
                                throw new AssertionError("blocked reader unexpectedly resumed");
                            } catch (InterruptedException e) {
                                Thread.currentThread().interrupt();
                                throw new InterruptedIOException("slow reader cancelled");
                            }
                        }
                        @Override
                        public void close() {}
                    });
                }
                try {
                    if (!slowReaderStarted.await(2, TimeUnit.SECONDS)) {
                        throw new IOException("slow-reader fixture did not start");
                    }
                } catch (InterruptedException e) {
                    Thread.currentThread().interrupt();
                    throw new InterruptedIOException("fixture interrupted");
                }
                return ManifestFiles.openLog(file);
            });
            ManifestTally failing = new ManifestTally(new ManifestProcessor(readers));
            try {
                failing.tally(2, Duration.ofSeconds(5));
                throw new AssertionError("failed manifest was accepted");
            } catch (IOException expected) {
                require(expected.getMessage().contains("b.log") && expected.getMessage().contains("line 1")
                        && expected.getMessage().contains("whole number"), "failure was masked: " + expected);
            }
            require(readers.opened() == 2 && readers.closed() == 2, "cancelled reader was not closed");
            empty(failing);
            return;
        }
        if (mode.equals("error-message")) {
            Files.writeString(first, "V,C,EXPORT,1\n");
            ManifestProcessor broken = new ManifestProcessor(file -> { throw new AssertionError(); });
            ManifestTally failing = new ManifestTally(broken);
            try {
                failing.tally(1);
                throw new AssertionError("worker error was ignored");
            } catch (IOException expected) {
                require(expected.getMessage().contains("a.log") && expected.getMessage().contains("java.lang.AssertionError")
                        && expected.getCause() instanceof AssertionError, "missing worker error context");
            }
            empty(failing);
            return;
        }
        if (mode.equals("handler-restore")) {
            Files.writeString(first, "V,C,EXPORT,1\n");
            Files.writeString(Path.of("data/EXPECTED.txt"), "1,0,0\n");
            Thread.UncaughtExceptionHandler original = Thread.getDefaultUncaughtExceptionHandler();
            Thread.UncaughtExceptionHandler marker = (thread, error) -> {};
            Thread.setDefaultUncaughtExceptionHandler(marker);
            try {
                StressHarness.stress(1, 1);
                require(Thread.getDefaultUncaughtExceptionHandler() == marker, "handler leaked after success");
                Files.writeString(first, "V,C,EXPORT,nope\n");
                try {
                    StressHarness.stress(1, 1);
                    throw new AssertionError("harness ignored worker failure");
                } catch (IOException expected) {
                    require(expected.getMessage().contains("a.log"), "missing harness failure context");
                }
                require(Thread.getDefaultUncaughtExceptionHandler() == marker, "handler leaked after failure");
            } finally {
                Thread.setDefaultUncaughtExceptionHandler(original);
            }
            clean();
            return;
        }
        if (mode.equals("overflow-files") || mode.equals("overflow-grand")) {
            Files.writeString(first, "V,C1,EXPORT,9223372036854775807\n");
            String vessel = mode.equals("overflow-files") ? "V" : "OTHER";
            Files.writeString(second, vessel + ",C2,EXPORT,1\n");
            var job = new ManifestTally(PROCESSOR);
            Files.writeString(first, "V,C1,EXPORT,9223372036854775806\n");
            require(job.tally(4) == Long.MAX_VALUE, "largest supported combined total was rejected");
            Files.writeString(first, "V,C1,EXPORT,9223372036854775807\n");
            try {
                long grand = job.tally(4);
                throw new AssertionError("overflow accepted as " + grand + " kg");
            } catch (IOException expected) {
                require(expected.getMessage().equals("combined weight exceeds the supported range")
                        && expected.getCause() instanceof ArithmeticException, "wrong combined overflow error");
            }
            empty(job);
            return;
        }
        if (mode.equals("completion")) {
            Files.writeString(first, "V,C,EXPORT,1\n".repeat(200000));
            var job = new ManifestTally(PROCESSOR);
            try { job.tally(1, Duration.ofNanos(1)); throw new AssertionError("timeout ignored"); }
            catch (TimeoutException expected) {}
            empty(job);
            Thread.currentThread().interrupt();
            try {
                try { job.tally(4); throw new AssertionError("interruption ignored"); }
                catch (InterruptedException expected) {
                    require(Thread.currentThread().isInterrupted(), "interrupt status lost");
                }
            } finally { Thread.interrupted(); }
            empty(job);
            Files.writeString(first, "V,C,EXPORT,1\n");
            require(job.tally(4) == 1, "retry after interruption failed");
            clean();
            return;
        }
        Files.writeString(first, "B,E1,EXPORT,25999\nB,E2,EXPORT,26000\nB,E3,EXPORT,26001\n"
                + "B,D1,DOMESTIC,27999\nB,D2,DOMESTIC,28000\nB,D3,DOMESTIC,28001\nS,DUP,EXPORT,27000\n");
        Files.writeString(second, "S,DUP,EXPORT,27000\n");
        var job = new ManifestTally(PROCESSOR);
        require(job.tally(8) == 216000 && job.overweightContainers() == 4, "wrong fixture total or count");
        require(job.totals().equals(Map.of("B", 162000L, "S", 54000L)), "shared vessel not combined");
        List<String> warnings = List.of("Overweight: E3 on B, 26001 kg (export limit 26000)",
                "Overweight: D3 on B, 28001 kg (domestic limit 28000)",
                "Overweight: DUP on S, 27000 kg (export limit 26000)");
        require(job.warnings().equals(warnings), "duplicate warning or wrong order");
        if (mode.equals("batch")) {
            try {
                job.totals().clear();
                throw new AssertionError("caller can change combined totals");
            } catch (UnsupportedOperationException expected) {}
            try {
                job.warnings().clear();
                throw new AssertionError("caller can change combined warnings");
            } catch (UnsupportedOperationException expected) {}
            require(job.tally(1) == 216000 && job.warnings().equals(warnings), "repeat call changed result");
            long grand = job.tally(8);
            String report = ReportFormatter.formatReport(
                    new TallyResult(job.totals(), job.overweightContainers(), job.warnings()), grand);
            String expected = "2 vessels loaded, 216000 kg in total.\n4 containers over their legal limit, for example:\n"
                    + "  " + String.join("\n  ", warnings) + "\n";
            require(report.replace("\r\n", "\n").equals(expected), "report wording changed");
            String limited = ReportFormatter.formatReport(new TallyResult(Map.of("V", 1L), 6,
                    List.of("first", "second", "third", "fourth", "fifth", "sixth")), 1);
            require(limited.endsWith("  fifth" + System.lineSeparator()) && !limited.contains("sixth"),
                    "report must contain at most five example warnings");
        } else if (mode.equals("failure")) {
            Map<String, Long> savedTotals = job.totals();
            List<String> savedWarnings = job.warnings();
            Files.writeString(second, "V,BAD,EXPORT,nope\n");
            try {
                job.runOnce();
                throw new AssertionError("failed batch returned successfully");
            } catch (IOException expected) {
                require(expected.getMessage().contains("b.log"), "missing failure context");
            }
            require(savedTotals.equals(Map.of("B", 162000L, "S", 54000L))
                    && savedWarnings.equals(warnings), "saved snapshots changed after batch reset");
            empty(job);
            Files.delete(second);
            Files.createDirectory(second);
            try { job.tally(4); throw new AssertionError("worker read failure ignored"); }
            catch (IOException expected) { require(expected.getMessage().contains("b.log"), "missing file context"); }
            empty(job);
            Files.delete(second);
            Files.writeString(second, "S,DUP,EXPORT,27000\n");
            require(job.tally(4) == 216000, "retry after correction failed");
        } else {
            throw new AssertionError("unknown child mode: " + mode);
        }
        clean();
    }

    private static void balanced() {
        require(READERS.opened() == READERS.closed(), "reader leak");
    }

    private static void clean() {
        balanced();
        require(Thread.getAllStackTraces().keySet().stream().noneMatch(
                thread -> thread.isAlive() && thread.getName().startsWith("pool-")), "executor still running");
    }

    private static void empty(ManifestTally job) {
        require(job.totals().isEmpty() && job.overweightContainers() == 0 && job.warnings().isEmpty(), "partial result published");
        clean();
    }
}
