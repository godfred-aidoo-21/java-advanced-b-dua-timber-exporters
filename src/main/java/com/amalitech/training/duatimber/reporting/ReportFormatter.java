package com.amalitech.training.duatimber.reporting;

import com.amalitech.training.duatimber.model.TallyResult;

/** Formats completed batch results without writing to global output streams. */
public final class ReportFormatter {
    private ReportFormatter() {}

    public static String formatReport(TallyResult result, long grandTotal) {
        String newline = System.lineSeparator();
        StringBuilder report = new StringBuilder();
        report.append(result.totals().size()).append(" vessels loaded, ")
                .append(grandTotal).append(" kg in total.").append(newline);
        report.append(result.overweightContainers())
                .append(" containers over their legal limit, for example:").append(newline);
        for (int i = 0; i < Math.min(5, result.warnings().size()); i++) {
            report.append("  ").append(result.warnings().get(i)).append(newline);
        }
        return report.toString();
    }
}
