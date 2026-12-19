package com.example.loansearch.index;

import com.example.loansearch.exception.SearchIndexException;
import com.example.loansearch.model.PackageManifest;
import com.example.loansearch.repository.FileVersion;
import com.example.loansearch.repository.PackageFileRepository;
import com.example.loansearch.service.ManifestService;
import jakarta.annotation.PreDestroy;
import org.apache.lucene.analysis.Analyzer;
import org.apache.lucene.document.Document;
import org.apache.lucene.index.DirectoryReader;
import org.apache.lucene.index.IndexWriter;
import org.apache.lucene.index.IndexWriterConfig;
import org.apache.lucene.index.IndexWriterConfig.OpenMode;
import org.apache.lucene.search.IndexSearcher;
import org.apache.lucene.store.ByteBuffersDirectory;
import org.apache.lucene.store.Directory;
import org.springframework.stereotype.Component;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.file.NoSuchFileException;
import java.nio.file.Path;
import java.util.List;
import java.util.Objects;
import java.util.Optional;
import java.util.concurrent.locks.ReentrantReadWriteLock;

/**
 * Owns the in-memory Lucene index of the OCR pages and keeps it in step with the OCR file and the manifest.
 *
 * <p>Concurrency: searches run under the read lock, so they proceed in parallel and never see a reader that is
 * being closed. A rebuild takes the write lock, and re-checks staleness once it has it so that concurrent callers
 * trigger a single rebuild.
 */
@Component
public class SearchIndexManager {

    /** What the index was built from; any difference means the index is stale. */
    private record SourceStamp(FileVersion ocr, long manifest) {
    }

    @FunctionalInterface
    public interface SearcherAction<T> {
        T apply(IndexSearcher searcher) throws IOException;
    }

    private final ManifestService manifests;
    private final PackageFileRepository files;
    private final Analyzer analyzer;
    private final Directory directory = new ByteBuffersDirectory();
    private final ReentrantReadWriteLock lock = new ReentrantReadWriteLock();
    private DirectoryReader reader;
    private SourceStamp indexedFrom;
    private volatile IndexState state = IndexState.notBuilt();

    public SearchIndexManager(ManifestService manifests, PackageFileRepository files, Analyzer analyzer) {
        this.manifests = manifests;
        this.files = files;
        this.analyzer = analyzer;
    }

    public IndexState state() {
        return state;
    }

    /** Makes the index current, rebuilding it only if the OCR file or the manifest changed since the last build. */
    public IndexRefresh refresh() {
        PackageManifest manifest = manifests.get();
        Path ocrFile = manifests.resolve(manifest.ocrFile());
        return files.versionOf(ocrFile)
                .map(version -> refreshFrom(manifest, ocrFile, new SourceStamp(version, manifests.manifestStamp())))
                .orElseGet(this::discardForMissingOcr);
    }

    /** Runs {@code action} against the current index, or returns empty when no usable index exists. */
    public <T> Optional<T> read(SearcherAction<T> action) {
        lock.readLock().lock();
        try {
            if (reader == null) {
                return Optional.empty();
            }
            return Optional.ofNullable(action.apply(new IndexSearcher(reader)));
        } catch (IOException e) {
            throw new SearchIndexException("Search failed", e);
        } finally {
            lock.readLock().unlock();
        }
    }

    @PreDestroy
    void close() {
        lock.writeLock().lock();
        try {
            discardReader();
            closeQuietly(directory);
        } finally {
            lock.writeLock().unlock();
        }
    }

    private IndexRefresh refreshFrom(PackageManifest manifest, Path ocrFile, SourceStamp stamp) {
        if (isCurrent(stamp)) {
            return IndexRefresh.unchanged(state);
        }
        lock.writeLock().lock();
        try {
            return isCurrent(stamp) ? IndexRefresh.unchanged(state) : rebuild(manifest, ocrFile, stamp);
        } finally {
            lock.writeLock().unlock();
        }
    }

    private boolean isCurrent(SourceStamp stamp) {
        lock.readLock().lock();
        try {
            return reader != null && stamp.equals(indexedFrom);
        } finally {
            lock.readLock().unlock();
        }
    }

    private IndexRefresh rebuild(PackageManifest manifest, Path ocrFile, SourceStamp stamp) {
        long startedNanos = System.nanoTime();
        try {
            DirectoryReader next = buildReader(manifest, ocrFile);
            DirectoryReader previous = reader;
            reader = next;
            indexedFrom = stamp;
            closeQuietly(previous);
            state = IndexState.ready(next.numDocs(), millisSince(startedNanos));
            return IndexRefresh.rebuilt(state);
        } catch (IOException | UncheckedIOException e) {
            discardReader();
            state = IndexState.failed(Objects.toString(e.getMessage(), e.getClass().getSimpleName()));
            throw new SearchIndexException("Index build failed", e);
        }
    }

    private DirectoryReader buildReader(PackageManifest manifest, Path ocrFile) throws IOException {
        List<String> pages = files.readOcrPages(ocrFile)
                .orElseThrow(() -> new NoSuchFileException(ocrFile.toString()));
        var config = new IndexWriterConfig(analyzer).setOpenMode(OpenMode.CREATE);
        try (var writer = new IndexWriter(directory, config)) {
            addPages(writer, manifest, pages);
            writer.commit();
        }
        return DirectoryReader.open(directory);
    }

    private void addPages(IndexWriter writer, PackageManifest manifest, List<String> pages) throws IOException {
        for (int i = 0; i < pages.size(); i++) {
            String text = pages.get(i);
            if (!text.isBlank()) {
                writer.addDocument(toDocument(manifest, i + 1, text));
            }
        }
    }

    private Document toDocument(PackageManifest manifest, int pageNumber, String text) {
        return manifest.documentForPage(pageNumber)
                .map(owner -> PageDocuments.classified(pageNumber, text, owner))
                .orElseGet(() -> PageDocuments.unclassified(pageNumber, text));
    }

    private IndexRefresh discardForMissingOcr() {
        lock.writeLock().lock();
        try {
            discardReader();
            state = IndexState.ocrMissing();
            return IndexRefresh.unchanged(state);
        } finally {
            lock.writeLock().unlock();
        }
    }

    // Dropping the stamp too guarantees the next refresh rebuilds, even if the file comes back byte-identical.
    private void discardReader() {
        closeQuietly(reader);
        reader = null;
        indexedFrom = null;
    }

    // Releasing a stale reader or directory must never mask the real outcome of the operation in progress.
    private static void closeQuietly(AutoCloseable resource) {
        if (resource == null) {
            return;
        }
        try {
            resource.close();
        } catch (Exception ignored) {
            // intentionally ignored
        }
    }

    private static long millisSince(long startedNanos) {
        return (System.nanoTime() - startedNanos) / 1_000_000;
    }
}