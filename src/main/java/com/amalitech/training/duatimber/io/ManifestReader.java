package com.amalitech.training.duatimber.io;

import java.io.BufferedReader;
import java.io.IOException;
import java.nio.file.Path;

/** Opens a manifest reader; callers own and close the returned reader. */
@FunctionalInterface
public interface ManifestReader {
    BufferedReader open(Path file) throws IOException;
}
