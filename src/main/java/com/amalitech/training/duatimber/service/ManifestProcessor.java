package com.amalitech.training.duatimber.service;

import com.amalitech.training.duatimber.io.ManifestFiles;
import com.amalitech.training.duatimber.io.ManifestReader;
import com.amalitech.training.duatimber.model.ConsignmentType;
import com.amalitech.training.duatimber.model.ManifestRecord;
import com.amalitech.training.duatimber.model.TallyResult;

import java.io.BufferedReader;
import java.io.IOException;
import java.io.InterruptedIOException;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.Map;
import java.util.Objects;
import java.util.Set;

/** Reads one manifest and returns its independent, completed result. */
public final class ManifestProcessor {
    private final ManifestReader readers;

    public ManifestProcessor() {
        this(ManifestFiles::openLog);
    }

    public ManifestProcessor(ManifestReader readers) {
        this.readers = Objects.requireNonNull(readers);
    }

    // Each file task owns its collections and returns a completed snapshot.
    public TallyResult processFile(Path f) throws IOException {
        Map<String, Long> fileTotals = new LinkedHashMap<>();
        long fileOverweight = 0;
        Set<String> fileWarnings = new LinkedHashSet<>();
        long lineNumber = 0;
        try (BufferedReader r = readers.open(f)) {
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
                    fileWarnings.add(rule.formatWarning(id, key, value));
                }
            }
        } catch (ArithmeticException e) {
            throw new IOException(f + ": line " + lineNumber
                    + ": vessel weight exceeds the supported range", e);
        } catch (IOException e) {
            throw new IOException("could not process " + f + ": " + e.getMessage(), e);
        }
        return new TallyResult(fileTotals, fileOverweight, new ArrayList<>(fileWarnings));
    }
}
