import java.io.BufferedReader;
import java.io.FileReader;
import java.io.IOException;
import java.nio.file.DirectoryStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.concurrent.atomic.AtomicInteger;

/** Locates manifest files and tracks reader usage for the stress harness. */
final class ManifestFiles {
    static final Path DATA = Paths.get("data");
    static final AtomicInteger READERS_OPENED = new AtomicInteger();
    static final AtomicInteger READERS_CLOSED = new AtomicInteger();

    private ManifestFiles() {}

    static BufferedReader openLog(Path f) throws IOException {
        BufferedReader reader = new BufferedReader(new FileReader(f.toFile())) {
            private boolean closed;

            @Override
            public void close() throws IOException {
                if (!closed) {
                    super.close();
                    closed = true;
                    READERS_CLOSED.incrementAndGet();
                }
            }
        };
        READERS_OPENED.incrementAndGet();
        return reader;
    }

    static List<Path> listData() throws IOException {
        List<Path> out = new ArrayList<>();
        try (DirectoryStream<Path> ds = Files.newDirectoryStream(DATA, "*.log")) {
            for (Path p : ds) out.add(p);
        }
        out.sort(Comparator.naturalOrder());
        return out;
    }
}
