package com.example.loansearch.service;

import com.example.loansearch.exception.InvalidSearchQueryException;
import com.example.loansearch.exception.SearchIndexException;
import com.example.loansearch.index.IndexFields;
import com.example.loansearch.index.IndexRefresh;
import com.example.loansearch.index.IndexState;
import com.example.loansearch.index.IndexStatus;
import com.example.loansearch.index.PageDocuments;
import com.example.loansearch.index.SearchIndexManager;
import com.example.loansearch.index.SearchIndexManager.SearcherAction;
import com.example.loansearch.index.SearchQueryParser;
import com.example.loansearch.model.PackageManifest.DocumentEntry;
import org.apache.lucene.analysis.standard.StandardAnalyzer;
import org.apache.lucene.index.DirectoryReader;
import org.apache.lucene.index.IndexWriter;
import org.apache.lucene.index.IndexWriterConfig;
import org.apache.lucene.index.Term;
import org.apache.lucene.search.IndexSearcher;
import org.apache.lucene.search.TermQuery;
import org.apache.lucene.store.ByteBuffersDirectory;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

import java.io.IOException;
import java.math.BigDecimal;
import java.util.List;
import java.util.Optional;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

/**
 * SearchService is tested with its three collaborators mocked. The only real Lucene object is the searcher the
 * mocked index manager hands to the service, because ranking and paging can only be observed on a real index.
 */
@ExtendWith(MockitoExtension.class)
class SearchServiceTest {

    private static final DocumentEntry DOC = new DocumentEntry("d1", "Escrow Disclosure", "Disclosure", 1, 9, "2.0", "Current");

    @Mock private SearchIndexManager index;
    @Mock private SearchQueryParser queryParser;
    @Mock private SnippetExtractor snippets;
    @InjectMocks private SearchService service;

    private DirectoryReader reader;

    @AfterEach
    void closeReader() throws IOException {
        if (reader != null) {
            reader.close();
        }
    }

    private static TermQuery term(String text) {
        return new TermQuery(new Term(IndexFields.CONTENT, text));
    }

    /** Builds a real index with one page per text (page numbers start at 1) and serves it through the mocked manager. */
    @SuppressWarnings("unchecked")
    private void givenIndexedPages(IndexRefresh refresh, String... pageTexts) throws IOException {
        var directory = new ByteBuffersDirectory();
        try (var writer = new IndexWriter(directory, new IndexWriterConfig(new StandardAnalyzer()))) {
            for (int i = 0; i < pageTexts.length; i++) {
                writer.addDocument(PageDocuments.classified(i + 1, pageTexts[i], DOC));
            }
        }
        reader = DirectoryReader.open(directory);
        var searcher = new IndexSearcher(reader);
        when(index.refresh()).thenReturn(refresh);
        when(index.read(any())).thenAnswer(invocation ->
                Optional.of(((SearcherAction<Object>) invocation.getArgument(0)).apply(searcher)));
    }

    private static IndexRefresh warm() {
        return IndexRefresh.unchanged(IndexState.ready(10, 500));
    }

    private static List<Integer> pagesOf(SearchResult result) {
        return result.hits().stream().map(SearchHit::page).toList();
    }

    // ---------------------------------------------------------------- results

    @Test
    @DisplayName("search: maps each hit to its page, owning document, rounded score and extracted snippet")
    void search_mapsHits() throws Exception {
        // Given
        givenIndexedPages(warm(), "escrow account terms", "nothing relevant");
        when(queryParser.parse("escrow")).thenReturn(term("escrow"));
        when(snippets.extract("escrow account terms", "escrow")).thenReturn("…the snippet…");

        // When
        SearchResult result = service.search("escrow", 0, 20);

        // Then
        assertThat(result.query()).isEqualTo("escrow");
        assertThat(result.totalHits()).isEqualTo(1);
        assertThat(result.status()).isEqualTo(IndexStatus.READY);
        assertThat(result.hits()).singleElement().satisfies(hit -> {
            assertThat(hit.page()).isEqualTo(1);
            assertThat(hit.documentId()).isEqualTo("d1");
            assertThat(hit.documentTitle()).isEqualTo("Escrow Disclosure");
            assertThat(hit.documentType()).isEqualTo("Disclosure");
            assertThat(hit.version()).isEqualTo("2.0");
            assertThat(hit.snippet()).isEqualTo("…the snippet…");
            assertThat(hit.score()).isPositive();
            assertThat(BigDecimal.valueOf(hit.score()).scale()).isLessThanOrEqualTo(3);
        });
        verify(snippets).extract("escrow account terms", "escrow");
    }

    @Test
    @DisplayName("search: ranks the page with the higher term frequency first")
    void search_ranksByRelevance() throws Exception {
        // Given
        givenIndexedPages(warm(), "escrow filler filler filler", "escrow escrow escrow filler");
        when(queryParser.parse("escrow")).thenReturn(term("escrow"));
        when(snippets.extract(anyString(), anyString())).thenReturn("s");

        // When
        SearchResult result = service.search("escrow", 0, 20);

        // Then
        assertThat(pagesOf(result)).containsExactly(2, 1);
        assertThat(result.hits().get(0).score()).isGreaterThan(result.hits().get(1).score());
    }

    @Test
    @DisplayName("search: reports zero hits and an empty list for a query that matches nothing")
    void search_noMatches() throws Exception {
        // Given
        givenIndexedPages(warm(), "alpha beta");
        when(queryParser.parse("zzzz")).thenReturn(term("zzzz"));

        // When
        SearchResult result = service.search("zzzz", 0, 20);

        // Then
        assertThat(result.totalHits()).isZero();
        assertThat(result.hits()).isEmpty();
        verifyNoInteractions(snippets);
    }

    @ParameterizedTest(name = "[{index}] page={0}, size={1} -> {2} results")
    @CsvSource({"0,2,2", "1,2,2", "2,2,1", "3,2,0", "0,10,5", "0,1,1", "4,1,1", "5,1,0"})
    @DisplayName("search: pages through the ranked hits and keeps the full hit count, with an empty page past the end")
    void search_paginates(int page, int size, int expectedOnPage) throws Exception {// Given - five matching pages
        givenIndexedPages(warm(), "escrow", "escrow", "escrow", "escrow", "escrow");
        when(queryParser.parse("escrow")).thenReturn(term("escrow"));
        if (expectedOnPage > 0) {
            when(snippets.extract(anyString(), anyString())).thenReturn("s");
        }

        // When
        SearchResult result = service.search("escrow", page, size);

        // Then
        assertThat(result.totalHits()).isEqualTo(5);
        assertThat(result.page()).isEqualTo(page);
        assertThat(result.size()).isEqualTo(size);
        assertThat(result.hits()).hasSize(expectedOnPage);
    }

    @Test
    @DisplayName("search: a huge page number yields an empty page instead of overflowing")
    void search_hugePageNumberDoesNotOverflow() throws Exception {
        // Given
        givenIndexedPages(warm(), "escrow", "escrow");
        when(queryParser.parse("escrow")).thenReturn(term("escrow"));

        // When
        SearchResult result = service.search("escrow", 2_000_000_000, 100);

        // Then
        assertThat(result.totalHits()).isEqualTo(2);
        assertThat(result.hits()).isEmpty();
    }

    // ---------------------------------------------------------------- timings

    @Test
    @DisplayName("search: reports the index build time only for the request that rebuilt the index")
    void search_reportsBuildTimeWhenRebuilt() throws Exception {
        // Given
        givenIndexedPages(IndexRefresh.rebuilt(IndexState.ready(1, 123)), "escrow");
        when(queryParser.parse("escrow")).thenReturn(term("escrow"));
        when(snippets.extract(anyString(), anyString())).thenReturn("s");

        // When
        SearchTimings timings = service.search("escrow", 0, 20).timings();

        // Then
        assertThat(timings.indexBuildMs()).isEqualTo(123);
        assertThat(timings.parseMs()).isNotNegative();
        assertThat(timings.searchMs()).isNotNegative();
        assertThat(timings.totalMs()).isNotNegative();
    }

    @Test
    @DisplayName("search: reports a build time of zero when the index was already current")
    void search_reportsZeroBuildTimeWhenWarm() throws Exception {
        // Given
        givenIndexedPages(warm(), "escrow");
        when(queryParser.parse("escrow")).thenReturn(term("escrow"));
        when(snippets.extract(anyString(), anyString())).thenReturn("s");

        // When / Then
        assertThat(service.search("escrow", 0, 20).timings().indexBuildMs()).isZero();
    }

    // ---------------------------------------------------------------- degraded and failing index

    @Test
    @DisplayName("search: returns an empty result carrying the index status when there is no usable index")
    void search_withoutUsableIndex() {
        // Given
        when(index.refresh()).thenReturn(IndexRefresh.unchanged(IndexState.ocrMissing()));
        when(index.read(any())).thenReturn(Optional.empty());

        // When
        SearchResult result = service.search("escrow", 2, 10);

        // Then
        assertThat(result.status()).isEqualTo(IndexStatus.OCR_MISSING);
        assertThat(result.totalHits()).isZero();
        assertThat(result.hits()).isEmpty();
        assertThat(result.page()).isEqualTo(2);
        assertThat(result.size()).isEqualTo(10);
        assertThat(result.timings().indexBuildMs()).isZero();
        verifyNoInteractions(queryParser, snippets);
    }

    @Test
    @DisplayName("search: propagates an invalid-query error and extracts no snippets")
    void search_propagatesInvalidQuery() throws Exception {
        // Given
        givenIndexedPages(warm(), "escrow");
        when(queryParser.parse("escrow AND")).thenThrow(new InvalidSearchQueryException("Invalid search query: bad"));

        // When / Then
        assertThatThrownBy(() -> service.search("escrow AND", 0, 20))
                .isInstanceOf(InvalidSearchQueryException.class)
                .hasMessage("Invalid search query: bad");
        verifyNoInteractions(snippets);
    }

    @Test
    @DisplayName("search: propagates an index build failure and never tries to read")
    void search_propagatesRefreshFailure() {
        // Given
        when(index.refresh()).thenThrow(new SearchIndexException("Index build failed", new IOException("disk")));

        // When / Then
        assertThatThrownBy(() -> service.search("escrow", 0, 20))
                .isInstanceOf(SearchIndexException.class)
                .hasMessage("Index build failed");
        verify(index, never()).read(any());
        verifyNoInteractions(queryParser, snippets);
    }

    // ---------------------------------------------------------------- status

    @Test
    @DisplayName("status: reports the state held by the index manager")
    void status_delegatesToIndexManager() {
        // Given
        IndexState state = IndexState.ready(280, 350);
        when(index.state()).thenReturn(state);

        // When / Then
        assertThat(service.status()).isSameAs(state);
    }
}