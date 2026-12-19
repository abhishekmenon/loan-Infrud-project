package com.example.loansearch.index;

import com.example.loansearch.exception.ManifestException;
import com.example.loansearch.exception.SearchIndexException;
import com.example.loansearch.model.PackageManifest;
import com.example.loansearch.model.PackageManifest.DocumentEntry;
import com.example.loansearch.repository.FileVersion;
import com.example.loansearch.repository.PackageFileRepository;
import com.example.loansearch.service.ManifestService;
import org.apache.lucene.analysis.standard.StandardAnalyzer;
import org.apache.lucene.document.Document;
import org.apache.lucene.search.MatchAllDocsQuery;
import org.apache.lucene.search.ScoreDoc;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

@ExtendWith(MockitoExtension.class)
class SearchIndexManagerTest {

    private static final Path OCR_PATH = Path.of("/data/OCR.txt");
    private static final FileVersion V1 = new FileVersion(1_000, 100);
    private static final FileVersion V2 = new FileVersion(2_000, 200);

    @Mock private ManifestService manifests;
    @Mock private PackageFileRepository files;

    private SearchIndexManager manager;

    @BeforeEach
    void setUp() {
        // Built by hand: the analyzer is a real, stateless collaborator that Mockito cannot inject for us.
        manager = new SearchIndexManager(manifests, files, new StandardAnalyzer());
    }

    private static DocumentEntry doc(String id, int start, int end) {
        return new DocumentEntry(id, "Title " + id, "Type " + id, start, end, "v-" + id, "Current");
    }

    private static PackageManifest manifestOf(DocumentEntry... documents) {
        return new PackageManifest("pkg", "LN-1", "Jane", "Lender", "OCR.txt", "loan.pdf", List.of(documents));
    }

    private void givenManifest(PackageManifest manifest) {
        when(manifests.get()).thenReturn(manifest);
        when(manifests.resolve("OCR.txt")).thenReturn(OCR_PATH);
    }

    private void givenOCR(FileVersion version, long manifestStamp, String... pages) {
        when(files.versionOf(OCR_PATH)).thenReturn(Optional.of(version));
        when(manifests.manifestStamp()).thenReturn(manifestStamp);
        when(files.readOcrPages(OCR_PATH)).thenReturn(Optional.of(List.of(pages)));
    }

    private List<Document> storedDocuments() {
        return manager.read(searcher -> {
            var stored = searcher.storedFields();
            var documents = new ArrayList<Document>();
            for (ScoreDoc hit : searcher.search(new MatchAllDocsQuery(), 100).scoreDocs) {
                documents.add(stored.document(hit.doc));
            }
            return documents;
        }).orElseThrow();
    }

    private List<String> pagesInIndex() {
        return storedDocuments().stream().map(d -> d.get(IndexFields.PAGE)).sorted().toList();
    }

    // ---------------------------------------------------------------- initial state

    @Test
    @DisplayName("state: is NOT_BUILT and read finds no index before the first refresh")
    void initialState() {
        // When / Then
        assertThat(manager.state()).isEqualTo(IndexState.notBuilt());
        assertThat(manager.read(searcher -> "never runs")).isEmpty();
        verifyNoInteractions(manifests, files);
    }

    // ---------------------------------------------------------------- building

    @Test
    @DisplayName("refresh: builds the index from the OCR pages and reports READY with the indexed page count")
    void refresh_buildsIndex() {
        // Given
        givenManifest(manifestOf(doc("a", 1, 4)));
        givenOCR(V1, 1L, "alpha", "", "gamma", "delta");

        // When
        IndexRefresh refresh = manager.refresh();

        // Then
        assertThat(refresh.rebuilt()).isTrue();
        assertThat(refresh.state().status()).isEqualTo(IndexStatus.READY);
        assertThat(refresh.state().indexedPages()).isEqualTo(3);
        assertThat(refresh.buildMillisForThisCall()).isEqualTo(refresh.state().buildMillis());
        assertThat(manager.state()).isEqualTo(refresh.state());
    }

    @Test
    @DisplayName("refresh: skips blank pages but keeps the original page numbers of the others")
    void refresh_skipsBlankPagesWithoutRenumbering() {
        // Given
        givenManifest(manifestOf(doc("a", 1, 4)));
        givenOCR(V1, 1L, "alpha", "", "gamma", "   ");

        // When
        manager.refresh();

        // Then
        assertThat(pagesInIndex()).containsExactly("1", "3");
    }

    @Test
    @DisplayName("refresh: tags each page with its owning document and marks pages outside every range unclassified")
    void refresh_tagsDocumentMetadata() {
        // Given
        givenManifest(manifestOf(doc("a", 1, 1)));
        givenOCR(V1, 1L, "alpha", "beta");

        // When
        manager.refresh();

        // Then
        Document owned = storedDocuments().stream().filter(d -> "1".equals(d.get(IndexFields.PAGE))).findFirst().orElseThrow();
        Document orphan = storedDocuments().stream().filter(d -> "2".equals(d.get(IndexFields.PAGE))).findFirst().orElseThrow();
        assertThat(owned.get(IndexFields.DOCUMENT_ID)).isEqualTo("a");
        assertThat(owned.get(IndexFields.DOCUMENT_TITLE)).isEqualTo("Title a");
        assertThat(owned.get(IndexFields.DOCUMENT_TYPE)).isEqualTo("Type a");
        assertThat(owned.get(IndexFields.VERSION)).isEqualTo("v-a");
        assertThat(orphan.get(IndexFields.DOCUMENT_ID)).isEqualTo(PageDocuments.UNCLASSIFIED_ID);
        assertThat(orphan.get(IndexFields.DOCUMENT_TITLE)).isEqualTo(PageDocuments.UNCLASSIFIED_TITLE);
        assertThat(orphan.get(IndexFields.DOCUMENT_TYPE)).isEqualTo(PageDocuments.UNCLASSIFIED_TYPE);
        assertThat(orphan.get(IndexFields.VERSION)).isEqualTo(PageDocuments.UNCLASSIFIED_VERSION);
    }

    @Test
    @DisplayName("refresh: an OCR file with no pages yields a READY index with zero pages")
    void refresh_emptyOCR() {
        // Given
        givenManifest(manifestOf(doc("a", 1, 1)));
        givenOCR(V1, 1L);

        // When
        IndexRefresh refresh = manager.refresh();

        // Then
        assertThat(refresh.state().status()).isEqualTo(IndexStatus.READY);
        assertThat(refresh.state().indexedPages()).isZero();
        assertThat(manager.read(searcher -> searcher.count(new MatchAllDocsQuery()))).contains(0);
    }

    // ---------------------------------------------------------------- staleness

    @Test
    @DisplayName("refresh: does not rebuild while neither the OCR file nor the manifest changed")
    void refresh_reusesCurrentIndex() {
        // Given
        givenManifest(manifestOf(doc("a", 1, 1)));
        givenOCR(V1, 1L, "alpha");
        manager.refresh();

        // When
        IndexRefresh second = manager.refresh();

        // Then
        assertThat(second.rebuilt()).isFalse();
        assertThat(second.buildMillisForThisCall()).isZero();
        verify(files, times(1)).readOcrPages(OCR_PATH);
    }

    @Test
    @DisplayName("refresh: rebuilds when the OCR file's version changes")
    void refresh_rebuildsWhenOCRChanges() {
        // Given
        givenManifest(manifestOf(doc("a", 1, 1)));
        when(files.versionOf(OCR_PATH)).thenReturn(Optional.of(V1), Optional.of(V2));
        when(manifests.manifestStamp()).thenReturn(1L);
        when(files.readOcrPages(OCR_PATH)).thenReturn(Optional.of(List.of("old text")), Optional.of(List.of("new text", "more")));
        manager.refresh();

        // When
        IndexRefresh second = manager.refresh();

        // Then
        assertThat(second.rebuilt()).isTrue();
        assertThat(second.state().indexedPages()).isEqualTo(2);
        assertThat(pagesInIndex()).containsExactly("1", "2");
        verify(files, times(2)).readOcrPages(OCR_PATH);
    }

    @Test
    @DisplayName("refresh: rebuilds when the manifest changes, so document ranges take effect")
    void refresh_rebuildsWhenManifestChanges() {
        // Given
        when(manifests.get()).thenReturn(manifestOf(doc("old", 1, 1)), manifestOf(doc("new", 1, 1)));
        when(manifests.resolve("OCR.txt")).thenReturn(OCR_PATH);
        when(files.versionOf(OCR_PATH)).thenReturn(Optional.of(V1));
        when(manifests.manifestStamp()).thenReturn(1L, 2L);
        when(files.readOcrPages(OCR_PATH)).thenReturn(Optional.of(List.of("alpha")));
        manager.refresh();
        assertThat(storedDocuments()).singleElement().extracting(d -> d.get(IndexFields.DOCUMENT_ID)).isEqualTo("old");

        // When
        IndexRefresh second = manager.refresh();

        // Then
        assertThat(second.rebuilt()).isTrue();
        assertThat(storedDocuments()).singleElement().extracting(d -> d.get(IndexFields.DOCUMENT_ID)).isEqualTo("new");
    }

    // ---------------------------------------------------------------- missing OCR

    @Test
    @DisplayName("refresh: reports OCR_MISSING without reading anything when the OCR file does not exist")
    void refresh_ocrMissing() {
        // Given
        givenManifest(manifestOf(doc("a", 1, 1)));
        when(files.versionOf(OCR_PATH)).thenReturn(Optional.empty());

        // When
        IndexRefresh refresh = manager.refresh();

        // Then
        assertThat(refresh.rebuilt()).isFalse();
        assertThat(refresh.state()).isEqualTo(IndexState.ocrMissing());
        assertThat(manager.read(searcher -> "never runs")).isEmpty();
        verify(files, never()).readOcrPages(any());
        verify(manifests, never()).manifestStamp();
    }

    @Test
    @DisplayName("refresh: drops a previously built index when the OCR file disappears, and rebuilds when it returns unchanged")
    void refresh_recoversWhenOCRReappears() {
        // Given - built once
        givenManifest(manifestOf(doc("a", 1, 1)));
        when(files.versionOf(OCR_PATH)).thenReturn(Optional.of(V1), Optional.empty(), Optional.of(V1));
        when(manifests.manifestStamp()).thenReturn(1L);
        when(files.readOcrPages(OCR_PATH)).thenReturn(Optional.of(List.of("alpha")));
        manager.refresh();

        // When - the file vanishes, then comes back with the identical version
        IndexRefresh missing = manager.refresh();
        IndexRefresh restored = manager.refresh();

        // Then
        assertThat(missing.state().status()).isEqualTo(IndexStatus.OCR_MISSING);
        assertThat(restored.rebuilt()).isTrue();
        assertThat(restored.state().status()).isEqualTo(IndexStatus.READY);
        assertThat(pagesInIndex()).containsExactly("1");
        verify(files, times(2)).readOcrPages(OCR_PATH);
    }

    // ---------------------------------------------------------------- failures

    @Test
    @DisplayName("refresh: wraps a read failure in SearchIndexException, exposes an ERROR state and retries next time")
    void refresh_buildFailureThenRetry() {
        // Given
        givenManifest(manifestOf(doc("a", 1, 1)));
        when(files.versionOf(OCR_PATH)).thenReturn(Optional.of(V1));
        when(manifests.manifestStamp()).thenReturn(1L);
        when(files.readOcrPages(OCR_PATH))
                .thenThrow(new UncheckedIOException("Unable to read OCR file OCR.txt", new IOException("boom")))
                .thenReturn(Optional.of(List.of("alpha")));

        // When / Then - the first attempt fails
        assertThatThrownBy(() -> manager.refresh())
                .isInstanceOf(SearchIndexException.class)
                .hasMessage("Index build failed")
                .hasCauseInstanceOf(UncheckedIOException.class);
        assertThat(manager.state().status()).isEqualTo(IndexStatus.ERROR);
        assertThat(manager.state().detail()).isEqualTo("Unable to read OCR file OCR.txt");
        assertThat(manager.read(searcher -> "never runs")).isEmpty();

        // When / Then - the next refresh retries instead of staying broken
        assertThat(manager.refresh().state().status()).isEqualTo(IndexStatus.READY);
    }

    @Test
    @DisplayName("refresh: treats an OCR file that vanishes between the stat and the read as a build failure")
    void refresh_fileVanishesDuringBuild() {
        // Given
        givenManifest(manifestOf(doc("a", 1, 1)));
        when(files.versionOf(OCR_PATH)).thenReturn(Optional.of(V1));
        when(manifests.manifestStamp()).thenReturn(1L);
        when(files.readOcrPages(OCR_PATH)).thenReturn(Optional.empty());

        // When / Then
        assertThatThrownBy(() -> manager.refresh())
                .isInstanceOf(SearchIndexException.class)
                .hasMessage("Index build failed");
        assertThat(manager.state().status()).isEqualTo(IndexStatus.ERROR);
        assertThat(manager.state().detail()).isEqualTo(OCR_PATH.toString());
    }

    @Test
    @DisplayName("refresh: propagates a manifest failure unchanged and never reads a file")
    void refresh_propagatesManifestFailure() {
        // Given
        when(manifests.get()).thenThrow(new ManifestException("Package manifest not found: /x"));

        // When / Then
        assertThatThrownBy(() -> manager.refresh())
                .isInstanceOf(ManifestException.class)
                .hasMessage("Package manifest not found: /x");
        verifyNoInteractions(files);
        assertThat(manager.state()).isEqualTo(IndexState.notBuilt());
    }

    // ---------------------------------------------------------------- read / close

    @Test
    @DisplayName("read: hands a searcher over the current index to the action and returns its result")
    void read_runsActionAgainstIndex() {
        // Given
        givenManifest(manifestOf(doc("a", 1, 3)));
        givenOCR(V1, 1L, "alpha", "beta", "gamma");
        manager.refresh();

        // When
        Optional<Integer> count = manager.read(searcher -> searcher.count(new MatchAllDocsQuery()));

        // Then
        assertThat(count).contains(3);
    }

    @Test
    @DisplayName("read: wraps an IOException thrown by the action in SearchIndexException")
    void read_wrapsIoFailure() {
        // Given
        givenManifest(manifestOf(doc("a", 1, 1)));
        givenOCR(V1, 1L, "alpha");
        manager.refresh();

        // When / Then
        assertThatThrownBy(() -> manager.read(searcher -> {
            throw new IOException("disk gone");
        })).isInstanceOf(SearchIndexException.class)
                .hasMessage("Search failed")
                .hasCauseInstanceOf(IOException.class);
    }

    @Test
    @DisplayName("close: releases the index so later reads find nothing")
    void close_releasesIndex() {
        // Given
        givenManifest(manifestOf(doc("a", 1, 1)));
        givenOCR(V1, 1L, "alpha");
        manager.refresh();

        // When
        manager.close();

        // Then
        assertThat(manager.read(searcher -> "never runs")).isEmpty();
    }

    // ---------------------------------------------------------------- concurrency

    @Test
    @DisplayName("refresh: concurrent callers on a stale index trigger exactly one rebuild")
    void refresh_concurrentCallersRebuildOnce() throws Exception {
        // Given
        givenManifest(manifestOf(doc("a", 1, 1)));
        givenOCR(V1, 1L, "alpha");
        int callers = 8;
        var ready = new CountDownLatch(callers);
        var go = new CountDownLatch(1);
        ExecutorService pool = Executors.newFixedThreadPool(callers);

        // When
        try {
            List<Future<IndexRefresh>> results = new ArrayList<>();
            for (int i = 0; i < callers; i++) {
                results.add(pool.submit(() -> {
                    ready.countDown();
                    go.await();
                    return manager.refresh();
                }));
            }
            ready.await();
            go.countDown();
            long rebuilds = 0;
            for (Future<IndexRefresh> result : results) {
                if (result.get(10, TimeUnit.SECONDS).rebuilt()) {
                    rebuilds++;
                }
            }

            // Then
            assertThat(rebuilds).isEqualTo(1);
            verify(files, times(1)).readOcrPages(OCR_PATH);
        } finally {
            pool.shutdownNow();
        }
    }
}