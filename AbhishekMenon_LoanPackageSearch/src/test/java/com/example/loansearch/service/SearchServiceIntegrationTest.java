package com.example.loansearch.service;

import com.example.loansearch.config.LoanSearchProperties;
import com.example.loansearch.exception.ManifestException;
import com.example.loansearch.exception.ResourceNotFoundException;
import com.example.loansearch.index.IndexStatus;
import com.example.loansearch.index.SearchIndexManager;
import com.example.loansearch.index.SearchQueryParser;
import com.example.loansearch.model.PackageManifest;
import com.example.loansearch.model.PackageManifest.DocumentEntry;
import com.example.loansearch.repository.PackageFileRepository;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.apache.lucene.analysis.standard.StandardAnalyzer;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.attribute.FileTime;
import java.util.List;
import java.util.Set;
import java.util.stream.Collectors;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/** The real services wired together over temporary files: edits to the OCR file or manifest must show up at once. */
class SearchServiceIntegrationTest {

    @TempDir private Path tmp;

    private Path OCR;
    private Path manifest;
    private SearchService search;
    private PackageService packages;
    private long clock = System.currentTimeMillis();

    @BeforeEach
    void setUp() {
        OCR = tmp.resolve("OCR.txt");
        manifest = tmp.resolve("package.json");
        var files = new PackageFileRepository();
        var analyzer = new StandardAnalyzer();
        var manifests = new ManifestService(new LoanSearchProperties(manifest), new ManifestValidator(), new ObjectMapper());
        search = new SearchService(new SearchIndexManager(manifests, files, analyzer),
                new SearchQueryParser(analyzer), new SnippetExtractor());
        packages = new PackageService(manifests, files);
    }

    private static DocumentEntry doc(String id, int start, int end) {
        return new DocumentEntry(id, "Doc " + id, "Type", start, end, "1.0", "Current");
    }

    // File mtimes can be too coarse to differ between quick rewrites, so each write gets a distinct one.
    private void touch(Path file) throws Exception {
        Files.setLastModifiedTime(file, FileTime.fromMillis(clock += 5_000));
    }

    private void writeOCR(String... pages) throws Exception {
        Files.writeString(OCR, String.join("\f", pages) + "\f");
        touch(OCR);
    }

    private void writeManifest(DocumentEntry... documents) throws Exception {
        var content = new PackageManifest("pkg", "LN-1", "Jane", "Lender", OCR.toString(), "absent.pdf", List.of(documents));
        Files.writeString(manifest, new ObjectMapper().writeValueAsString(content));
        touch(manifest);
    }

    private Set<Integer> pagesMatching(String query) {
        return search.search(query, 0, 20).hits().stream().map(SearchHit::page).collect(Collectors.toSet());
    }

    private SearchHit firstHit(String query) {
        return search.search(query, 0, 20).hits().getFirst();
    }

    @Test
    @DisplayName("blank pages are skipped without renumbering the pages that follow them")
    void blankPagesAreNotIndexedOrRenumbered() throws Exception {
        // Given
        writeOCR("escrow account", "", "escrow annual", "");
        writeManifest(doc("d1", 1, 4));

        // When / Then
        assertThat(pagesMatching("escrow")).containsExactlyInAnyOrder(1, 3);
        assertThat(search.status().indexedPages()).isEqualTo(2);
    }

    @Test
    @DisplayName("phrase, AND/OR/NOT and wildcard queries behave as documented")
    void queryLanguage() throws Exception {
        // Given
        writeOCR("cash to close", "close to cash", "signature required", "annual escrow", "escrow only");
        writeManifest(doc("d1", 1, 5));

        // When / Then
        assertThat(pagesMatching("\"cash to close\"")).containsExactly(1);
        assertThat(pagesMatching("cash close")).containsExactlyInAnyOrder(1, 2);
        assertThat(pagesMatching("escrow NOT annual")).containsExactly(5);
        assertThat(pagesMatching("signature OR escrow")).containsExactlyInAnyOrder(3, 4, 5);
        assertThat(pagesMatching("sign*")).containsExactly(3);
    }

    @Test
    @DisplayName("hits carry the document that owns their page, or 'unclassified' when no range covers it")
    void documentAssignment() throws Exception {
        // Given
        writeOCR("alpha", "beta", "gamma");
        writeManifest(doc("first", 1, 2));

        // When / Then
        assertThat(firstHit("beta").documentId()).isEqualTo("first");
        assertThat(firstHit("gamma").documentId()).isEqualTo("unclassified");
    }

    @Test
    @DisplayName("a hit's snippet contains the searched term even when it sits deep in the page")
    void snippetContainsTerm() throws Exception {
        // Given
        writeOCR("filler ".repeat(100) + "escrow " + "filler ".repeat(100));
        writeManifest(doc("d1", 1, 1));

        // When / Then
        assertThat(firstHit("escrow").snippet()).contains("escrow");
    }

    @Test
    @DisplayName("a missing OCR file yields an empty OCR_MISSING result, and search recovers when the file appears")
    void missingOCRThenRecovery() throws Exception {
        // Given
        writeManifest(doc("d1", 1, 1));

        // When / Then
        SearchResult degraded = search.search("anything", 0, 20);
        assertThat(degraded.status()).isEqualTo(IndexStatus.OCR_MISSING);
        assertThat(degraded.totalHits()).isZero();

        writeOCR("anything here");
        assertThat(search.search("anything", 0, 20).status()).isEqualTo(IndexStatus.READY);
        assertThat(pagesMatching("anything")).containsExactly(1);
    }

    @Test
    @DisplayName("an OCR edit is visible to the next search without a restart")
    void OCREditsTakeEffect() throws Exception {
        // Given
        writeOCR("escrow");
        writeManifest(doc("d1", 1, 1));
        assertThat(pagesMatching("escrow")).containsExactly(1);

        // When
        writeOCR("appraisal");

        // Then
        assertThat(pagesMatching("escrow")).isEmpty();
        assertThat(pagesMatching("appraisal")).containsExactly(1);
    }

    @Test
    @DisplayName("a manifest edit re-assigns pages to documents on the next search")
    void manifestEditsTakeEffect() throws Exception {
        // Given
        writeOCR("alpha", "beta");
        writeManifest(doc("d1", 1, 1), doc("d2", 2, 2));
        assertThat(firstHit("beta").documentId()).isEqualTo("d2");

        // When
        writeManifest(doc("merged", 1, 2));

        // Then
        assertThat(firstHit("beta").documentId()).isEqualTo("merged");
    }

    @Test
    @DisplayName("only the search that rebuilt the index reports an index build time")
    void warmSearchesDoNotRebuild() throws Exception {
        // Given
        writeOCR("escrow");
        writeManifest(doc("d1", 1, 1));

        // When
        SearchResult cold = search.search("escrow", 0, 20);
        SearchResult warm = search.search("escrow", 0, 20);

        // Then
        assertThat(cold.timings().indexBuildMs()).isNotNegative();
        assertThat(warm.timings().indexBuildMs()).isZero();
        assertThat(search.status().status()).isEqualTo(IndexStatus.READY);
    }

    @Test
    @DisplayName("an invalid manifest is rejected on every search, not just the first, and fixing it recovers")
    void invalidManifestRejectedRepeatedly() throws Exception {
        // Given
        writeOCR("alpha", "beta");
        writeManifest(doc("a", 1, 2), doc("b", 2, 2));

        // When / Then
        assertThatThrownBy(() -> search.search("alpha", 0, 20)).isInstanceOf(ManifestException.class);
        assertThatThrownBy(() -> search.search("alpha", 0, 20)).isInstanceOf(ManifestException.class);

        writeManifest(doc("a", 1, 1), doc("b", 2, 2));
        assertThat(pagesMatching("alpha")).containsExactly(1);
    }

    @Test
    @DisplayName("the package summary and page viewer read the same OCR file the index is built from")
    void packageServiceSeesTheSameFiles() throws Exception {
        // Given
        writeOCR("first page", "", "third page");
        writeManifest(doc("d1", 1, 3));

        // When / Then
        assertThat(packages.summary().pageCount()).isEqualTo(3);
        assertThat(packages.page(1).text()).isEqualTo("first page");
        assertThat(packages.page(2).available()).isFalse();
        assertThat(packages.page(3).text()).isEqualTo("third page");
        assertThat(packages.page(4).available()).isFalse();
        assertThatThrownBy(() -> packages.pdf()).isInstanceOf(ResourceNotFoundException.class);
    }
}