package com.amalitech.training.duatimber.model;

import java.io.IOException;
import java.nio.file.Path;

/** One container record parsed from a manifest. */
public record ManifestRecord(String vessel, String container, ConsignmentType type, long weight) {
    public static ManifestRecord parse(String line, Path file, long lineNumber) throws IOException {
        String[] fields = line.split(",", -1);
        if (fields.length != 4) {
            throw invalid(file, lineNumber, "expected 4 fields: vessel,container,type,weight");
        }
        for (int i = 0; i < fields.length; i++) {
            fields[i] = fields[i].strip();
        }
        if (fields[0].isBlank() || fields[1].isBlank()) {
            throw invalid(file, lineNumber, "vessel and container ID must not be blank");
        }
        ConsignmentType type;
        try {
            type = ConsignmentType.valueOf(fields[2]);
        } catch (IllegalArgumentException e) {
            throw new IOException(file + ": line " + lineNumber
                    + ": unknown consignment type: " + fields[2], e);
        }
        long weight;
        try {
            weight = Long.parseLong(fields[3]);
        } catch (NumberFormatException e) {
            throw new IOException(file + ": line " + lineNumber
                    + ": weight must be a whole number within the supported range: " + fields[3], e);
        }
        if (weight < 0) {
            throw invalid(file, lineNumber, "weight must not be negative");
        }
        return new ManifestRecord(fields[0], fields[1], type, weight);
    }

    private static IOException invalid(Path file, long lineNumber, String reason) {
        return new IOException(file + ": line " + lineNumber + ": " + reason);
    }
}
