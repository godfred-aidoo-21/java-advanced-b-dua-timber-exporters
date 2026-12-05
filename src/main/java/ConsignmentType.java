/** Supported consignments and the legal weight rule for each type. */
enum ConsignmentType {
    DOMESTIC,
    EXPORT;

    record WeightRule(long limit, String label) {}

    WeightRule rule() {
        // No default: a new type must be given a rule before compilation succeeds.
        return switch (this) {
            case DOMESTIC -> new WeightRule(28_000, "domestic");
            case EXPORT -> new WeightRule(26_000, "export");
        };
    }
}
