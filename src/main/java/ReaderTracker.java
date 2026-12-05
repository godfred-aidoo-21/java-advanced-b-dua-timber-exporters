import java.io.BufferedReader;
import java.io.IOException;
import java.nio.file.Path;
import java.util.Objects;
import java.util.concurrent.atomic.AtomicInteger;

/** Optional reader accounting used by the stress harness and regression checks. */
final class ReaderTracker implements ManifestReader {
    private final ManifestReader delegate;
    private final AtomicInteger opened = new AtomicInteger();
    private final AtomicInteger closed = new AtomicInteger();

    ReaderTracker() {
        this(ManifestFiles::openLog);
    }

    ReaderTracker(ManifestReader delegate) {
        this.delegate = Objects.requireNonNull(delegate);
    }

    @Override
    public BufferedReader open(Path file) throws IOException {
        BufferedReader reader = new BufferedReader(delegate.open(file)) {
            private boolean alreadyClosed;

            @Override
            public void close() throws IOException {
                if (!alreadyClosed) {
                    super.close();
                    alreadyClosed = true;
                    closed.incrementAndGet();
                }
            }
        };
        opened.incrementAndGet();
        return reader;
    }

    int opened() {
        return opened.get();
    }

    int closed() {
        return closed.get();
    }
}
