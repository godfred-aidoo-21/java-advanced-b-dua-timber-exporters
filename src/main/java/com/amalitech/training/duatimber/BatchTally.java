package com.amalitech.training.duatimber;

import com.amalitech.training.duatimber.service.ManifestTally;
import com.amalitech.training.duatimber.tools.SampleDataGenerator;
import com.amalitech.training.duatimber.tools.StressHarness;

/** Command-line entry point for running, generating, or stress-testing manifests. */
public class BatchTally {
    public static void main(String[] args) throws Exception {
        String cmd = args.length > 0 ? args[0] : "run";
        switch (cmd) {
            case "generate" -> SampleDataGenerator.generate();
            case "stress" -> StressHarness.stress(args.length > 1 ? Integer.parseInt(args[1]) : 200,
                                    args.length > 2 ? Integer.parseInt(args[2]) : 16);
            default -> new ManifestTally().runOnce();
        }
    }
}
