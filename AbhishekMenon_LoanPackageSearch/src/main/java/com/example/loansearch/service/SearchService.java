package com.example.loansearch.service;

import com.example.loansearch.index.IndexFields;
import com.example.loansearch.index.IndexRefresh;
import com.example.loansearch.index.IndexState;
import com.example.loansearch.index.SearchIndexManager;
import com.example.loansearch.index.SearchQueryParser;
import org.apache.lucene.document.Document;
import org.apache.lucene.index.StoredFields;
import org.apache.lucene.search.IndexSearcher;
import org.apache.lucene.search.Query;
import org.apache.lucene.search.ScoreDoc;
import org.apache.lucene.search.TopDocs;
import org.springframework.stereotype.Service;

import java.io.IOException;
import java.util.ArrayList;
import java.util.List;

/** Runs full-text queries over the indexed pages and shapes the hits into ranked, paged results. */
@Service
public class SearchService {

    /** Lucene only has to rank this many hits; anything deeper is unreachable through paging. */
    private static final int MAX_RESULT_WINDOW = 10_000;
    private static final double SCORE_PRECISION = 1000.0;

    private final SearchIndexManager index;
    private final SearchQueryParser queryParser;
    private final SnippetExtractor snippets;

    public SearchService(SearchIndexManager index, SearchQueryParser queryParser, SnippetExtractor snippets) {
        this.index = index;
        this.queryParser = queryParser;
        this.snippets = snippets;
    }

    public SearchResult search(String query, int page, int size) {
        long startedNanos = System.nanoTime();
        IndexRefresh refresh = index.refresh();
        return index.read(searcher -> execute(searcher, query, page, size, refresh, startedNanos))
                .orElseGet(() -> SearchResult.withoutIndex(query, page, size, refresh.state().status(),
                        timings(refresh, 0, 0, startedNanos)));
    }

    public IndexState status() {
        return index.state();
    }

    private SearchResult execute(IndexSearcher searcher, String query, int page, int size,
                                 IndexRefresh refresh, long startedNanos) throws IOException {
        long parseStarted = System.nanoTime();
        Query parsed = queryParser.parse(query);
        long parseMillis = millisSince(parseStarted);

        long searchStarted = System.nanoTime();
        int totalHits = searcher.count(parsed);
        TopDocs top = searcher.search(parsed, resultWindow(page, size));
        long searchMillis = millisSince(searchStarted);

        List<SearchHit> hits = hitsOnPage(searcher, top, query, page, size);
        return new SearchResult(query, totalHits, page, size, hits, refresh.state().status(),
                timings(refresh, parseMillis, searchMillis, startedNanos));
    }

    private List<SearchHit> hitsOnPage(IndexSearcher searcher, TopDocs top, String query, int page, int size)
            throws IOException {
        ScoreDoc[] ranked = top.scoreDocs;
        int from = (int) Math.min((long) page * size, ranked.length);
        int to = Math.min(from + size, ranked.length);
        StoredFields stored = searcher.storedFields();
        List<SearchHit> hits = new ArrayList<>(to - from);
        for (int i = from; i < to; i++) {
            hits.add(toHit(stored.document(ranked[i].doc), ranked[i].score, query));
        }
        return hits;
    }

    private SearchHit toHit(Document document, float score, String query) {
        return new SearchHit(
                Integer.parseInt(document.get(IndexFields.PAGE)),
                document.get(IndexFields.DOCUMENT_ID),
                document.get(IndexFields.DOCUMENT_TITLE),
                document.get(IndexFields.DOCUMENT_TYPE),
                document.get(IndexFields.VERSION),
                Math.round(score * SCORE_PRECISION) / SCORE_PRECISION,
                snippets.extract(document.get(IndexFields.CONTENT), query));
    }

    private static int resultWindow(int page, int size) {
        long needed = ((long) page + 1) * size;
        return (int) Math.min(MAX_RESULT_WINDOW, Math.max(1, needed));
    }

    private static SearchTimings timings(IndexRefresh refresh, long parseMillis, long searchMillis, long startedNanos) {
        return new SearchTimings(refresh.buildMillisForThisCall(), parseMillis, searchMillis, millisSince(startedNanos));
    }

    private static long millisSince(long startedNanos) {
        return (System.nanoTime() - startedNanos) / 1_000_000;
    }
}