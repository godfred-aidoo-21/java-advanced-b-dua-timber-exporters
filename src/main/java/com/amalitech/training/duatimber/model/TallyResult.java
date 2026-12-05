package com.amalitech.training.duatimber.model;

import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/** An immutable snapshot of vessel totals, overweight count, and warning messages. */
public record TallyResult(Map<String, Long> totals, long overweightContainers, List<String> warnings) {
    public TallyResult {
        // Copy the collections so later changes by their owner cannot affect this result.
        // Keep vessel insertion order and warning order for predictable reporting.
        totals = Collections.unmodifiableMap(new LinkedHashMap<>(totals));
        warnings = List.copyOf(warnings);
    }
}
