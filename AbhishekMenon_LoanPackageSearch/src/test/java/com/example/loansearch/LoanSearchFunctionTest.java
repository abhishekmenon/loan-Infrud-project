package com.example.loansearch;

import com.fasterxml.jackson.databind.JsonNode;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.web.client.TestRestTemplate;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.attribute.FileTime;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Comparator;
import java.util.HashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicLong;
import java.util.stream.Collectors;
import java.util.stream.IntStream;
import java.util.stream.Stream;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * Functional tests: the whole application is started on a random port and exercised over real HTTP, against a
 * temporary copy of the supplied sample package (the real 560-page OCR file and package.json). The tests are
 * organised by the assignment's requirements, and the temporary copy lets them edit "the files on disk while the
 * application is running" without touching the project's own data.
 */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
class LoanSearchFunctionalTest {

    private static final AtomicLong CLOCK = new AtomicLong(System.currentTimeMillis());
    private static final String ORIGINAL_MANIFEST = readSample("package.json");
    private static final String ORIGINAL_OCR = readSample("data/package_seed20260911_layout ().txt");
    private static final Path WORKDIR = createWorkdir();
    private static final Path MANIFEST = WORKDIR.resolve("package.json");
    private static final Path OCR = WORKDIR.resolve("data/package_seed20260911_layout ().txt");
    private static final Path PDF = WORKDIR.resolve("data/loan-package.pdf");

    private static final int PAGE_POSITIONS = 560;
    private static final int PAGES_WITH_TEXT = 280;
    private static final String ESCROW_DISCLOSURE_TITLE = "Escrow Account Establishment and Annual Analysis Disclosure";

    private final TestRestTemplate rest;
    private boolean sampleDataModified;

    LoanSearchFunctionalTest(@Autowired TestRestTemplate rest) {
        this.rest = rest;
    }

    @DynamicPropertySource
    static void pointTheApplicationAtTheTemporaryCopy(DynamicPropertyRegistry registry) {
        registry.add("loan.package-manifest", MANIFEST::toString);
    }

    @AfterEach
    void restoreSampleData() throws IOException {
        if (sampleDataModified) {
            write(MANIFEST, ORIGINAL_MANIFEST);
            write(OCR, ORIGINAL_OCR);
            Files.deleteIfExists(PDF);
            sampleDataModified = false;
        }
    }

    @AfterAll
    static void deleteWorkdir() throws IOException {
        try (Stream<Path> paths = Files.walk(WORKDIR)) {
            paths.sorted(Comparator.reverseOrder()).forEach(path -> path.toFile().delete());
        }
    }

    // ================================================================ browse the package as a tree

    @Test
    @DisplayName("Browse: the package lists all 40 documents with type, version and status, covering pages 1-560 exactly once")
    void browse_packageTreeCoversEveryPageExactlyOnce() {
        // Given / When
        JsonNode pkg = ok("/api/package");

        // Then - package metadata
        assertThat(pkg.path("packageId").asText()).isEqualTo("sample-loan-1234567890");
        assertThat(pkg.path("loanNumber").asText()).isEqualTo("1234567890");
        assertThat(pkg.path("pageCount").asInt()).isEqualTo(PAGE_POSITIONS);

        // Then - every document is described, and the ranges tile 1..560 with no gap or overlap
        List<JsonNode> documents = asList(pkg.path("documents"));
        assertThat(documents).hasSize(40).allSatisfy(document -> {
            assertThat(document.path("id").asText()).isNotBlank();
            assertThat(document.path("title").asText()).isNotBlank();
            assertThat(document.path("type").asText()).isNotBlank();
            assertThat(document.path("version").asText()).isNotBlank();
            assertThat(document.path("status").asText()).isNotBlank();
        });
        int expectedStart = 1;
        for (JsonNode document : sortedByStartPage(documents)) {
            assertThat(document.path("startPage").asInt()).as(document.path("id").asText()).isEqualTo(expectedStart);
            expectedStart = document.path("endPage").asInt() + 1;
        }
        assertThat(expectedStart - 1).isEqualTo(PAGE_POSITIONS);
    }

    @Test
    @DisplayName("Browse: documents can be grouped by type and multi-version documents are labelled as such")
    void browse_documentsGroupByTypeAndShowVersions() {
        // Given / When
        List<JsonNode> documents = asList(ok("/api/package").path("documents"));

        // Then
        Set<String> types = documents.stream().map(d -> d.path("type").asText()).collect(Collectors.toSet());
        assertThat(types).contains("Application", "Disclosure", "Closing", "Asset Verification", "Appraisal");
        JsonNode closingDisclosure = documents.stream().filter(d -> "closing-disclosures".equals(d.path("id").asText()))
                .findFirst().orElseThrow();
        assertThat(closingDisclosure.path("version").asText()).isEqualTo("Multiple versions");
        assertThat(closingDisclosure.path("endPage").asInt() - closingDisclosure.path("startPage").asInt() + 1).isEqualTo(49);
    }

    // ================================================================ full-text search

    @Test
    @DisplayName("Search: multi-word queries require every word, so 'escrow annual' equals 'escrow AND annual' in any word order")
    void search_multiWordQueriesAreAnded() {
        // Given / When
        JsonNode implicitAnd = search("escrow annual");
        JsonNode explicitAnd = search("escrow AND annual");
        JsonNode reversed = search("annual escrow");

        // Then
        assertThat(implicitAnd.path("totalHits").asInt()).isEqualTo(14);
        assertThat(pagesOf(implicitAnd)).isEqualTo(pagesOf(explicitAnd)).isEqualTo(pagesOf(reversed));
    }

    @Test
    @DisplayName("Search: an exact phrase matches only pages that actually contain those words together")
    void search_exactPhraseMatchesOnlyPagesContainingIt() {
        // Given / When
        JsonNode result = search("\"cash to close\"");

        // Then
        assertThat(result.path("totalHits").asInt()).isEqualTo(19);
        assertThat(pagesOf(result)).isNotEmpty().allSatisfy(page ->
                assertThat(normalised(pageText(page))).as("page %d", page).contains("cash to close"));
        assertThat(search("\"annual escrow statement zzz\"").path("totalHits").asInt()).isZero();
    }

    @Test
    @DisplayName("Search: OR widens, AND narrows and NOT excludes, consistently with one another")
    void search_booleanOperatorsAreConsistent() {
        // Given
        int escrow = search("escrow").path("totalHits").asInt();
        int annual = search("annual").path("totalHits").asInt();
        Set<Integer> both = pagesOf(search("escrow AND annual"));
        Set<Integer> either = pagesOf(search("escrow OR annual"));
        Set<Integer> escrowNotAnnual = pagesOf(search("escrow NOT annual"));

        // Then - inclusion-exclusion and partitioning hold on the real data
        assertThat(either).hasSize(escrow + annual - both.size());
        assertThat(escrowNotAnnual).hasSize(escrow - both.size());
        assertThat(escrowNotAnnual).doesNotContainAnyElementsOf(both);
        assertThat(either).containsAll(both).containsAll(escrowNotAnnual);
        assertThat(search("appraisal OR valuation").path("totalHits").asInt())
                .isGreaterThanOrEqualTo(search("appraisal").path("totalHits").asInt());
    }

    @Test
    @DisplayName("Search: a trailing wildcard matches pages containing a word that starts with the prefix")
    void search_trailingWildcard() {
        // Given / When
        JsonNode result = search("sign*");

        // Then
        assertThat(result.path("totalHits").asInt()).isPositive();
        assertThat(pagesOf(result)).allSatisfy(page ->
                assertThat(Arrays.stream(normalised(pageText(page)).split(" ")).anyMatch(word -> word.startsWith("sign")))
                        .as("page %d has a word starting with 'sign'", page).isTrue());
    }

    @Test
    @DisplayName("Search: a query that matches nothing returns 200 with zero hits")
    void search_noMatchIsEmptyNotAnError() {
        // Given / When
        ResponseEntity<JsonNode> response = get("/api/search?q=zzzxqj");

        // Then
        assertThat(response.getStatusCode()).isEqualTo(HttpStatus.OK);
        assertThat(response.getBody().path("totalHits").asInt()).isZero();
        assertThat(response.getBody().path("results")).isEmpty();
    }

    // ================================================================ ranked results with document, page and snippet

    @Test
    @DisplayName("Results: hits are ranked by descending score and carry document, page, version and a relevant snippet")
    void results_areRankedAndFullyDescribed() {
        // Given
        Map<String, JsonNode> documentsById = documentsById();

        // When
        JsonNode result = search("escrow");

        // Then
        double previousScore = Double.MAX_VALUE;
        for (JsonNode hit : result.path("results")) {
            assertThat(hit.path("score").asDouble()).isPositive().isLessThanOrEqualTo(previousScore);
            previousScore = hit.path("score").asDouble();
            assertThat(hit.path("documentTitle").asText()).isNotBlank();
            assertThat(hit.path("documentType").asText()).isNotBlank();
            assertThat(hit.path("version").asText()).isNotBlank();
            assertThat(hit.path("snippet").asText()).containsIgnoringCase("escrow");

            JsonNode owner = documentsById.get(hit.path("documentId").asText());
            assertThat(owner).as("document of page %d", hit.path("page").asInt()).isNotNull();
            assertThat(hit.path("page").asInt()).isBetween(owner.path("startPage").asInt(), owner.path("endPage").asInt());
            assertThat(hit.path("documentTitle").asText()).isEqualTo(owner.path("title").asText());
        }
        assertThat(result.path("totalHits").asInt()).isEqualTo(59);
    }

    @Test
    @DisplayName("Results: a hit's page number is the real PDF page, so the escrow disclosure's hits are on pages 361-370")
    void results_landOnTheExactPage() {
        // Given / When
        JsonNode result = search("\"escrow account establishment\"");

        // Then
        assertThat(pagesOf(result)).isNotEmpty().allMatch(page -> page >= 361 && page <= 370);
        JsonNode firstHit = result.path("results").get(0);
        assertThat(firstHit.path("documentId").asText()).isEqualTo("escrow-disclosure");
        assertThat(pageText(firstHit.path("page").asInt())).contains("Escrow Account Establishment");
    }

    @Test
    @DisplayName("Results: paging returns consecutive slices of the same ranking and an empty page past the end")
    void results_paginateConsistently() {
        // Given
        List<Integer> everything = pageList(get("/api/search?q=escrow&page=0&size=100").getBody());

        // When
        List<Integer> stitched = new ArrayList<>();
        for (int page = 0; page < 4; page++) {
            JsonNode slice = ok("/api/search?q=escrow&size=20&page=" + page);
            assertThat(slice.path("totalHits").asInt()).isEqualTo(59);
            stitched.addAll(pageList(slice));
        }

        // Then
        assertThat(stitched).hasSize(59).isEqualTo(everything);
        assertThat(ok("/api/search?q=escrow&size=20&page=4").path("results")).isEmpty();
    }

    // ================================================================ page viewer

    @Test
    @DisplayName("Viewer: returns the OCR text of a page, and reports blank and out-of-range pages as unavailable")
    void viewer_pageContentAndAvailability() {
        // Given / When
        JsonNode withText = ok("/api/page/362");
        JsonNode blank = ok("/api/page/361");
        JsonNode beyondEnd = ok("/api/page/561");

        // Then
        assertThat(withText.path("available").asBoolean()).isTrue();
        assertThat(withText.path("text").asText()).contains("Escrow Account Establishment and Annual Analysis Disclosure");
        assertThat(blank.path("available").asBoolean()).isFalse();
        assertThat(blank.path("text").asText()).isEmpty();
        assertThat(beyondEnd.path("available").asBoolean()).isFalse();
        assertThat(ok("/api/page/1000000").path("available").asBoolean()).isFalse();
    }

    @Test
    @DisplayName("Viewer: exactly 280 of the 560 page positions have text")
    void viewer_exactlyTheNonBlankPagesAreAvailable() {
        // Given / When
        long available = IntStream.rangeClosed(1, PAGE_POSITIONS)
                .filter(page -> ok("/api/page/" + page).path("available").asBoolean())
                .count();

        // Then
        assertThat(available).isEqualTo(PAGES_WITH_TEXT);
    }

    // ================================================================ graceful degradation

    @Test
    @DisplayName("Degradation: with the OCR file missing, search and the viewer answer normally but empty, and recover when it returns")
    void degradation_missingocrFileThenRecovery() throws IOException {
        // Given - the OCR file disappears while the application is running
        sampleDataModified = true;
        Files.delete(OCR);

        // When / Then - nothing fails, everything reports "no text"
        JsonNode search = ok("/api/search?q=escrow");
        assertThat(search.path("status").asText()).isEqualTo("OCR_MISSING");
        assertThat(search.path("totalHits").asInt()).isZero();
        assertThat(ok("/api/status").path("status").asText()).isEqualTo("OCR_MISSING");
        assertThat(ok("/api/page/362").path("available").asBoolean()).isFalse();
        assertThat(ok("/api/package").path("pageCount").asInt()).isEqualTo(PAGE_POSITIONS);

        // When - the file comes back
        write(OCR, ORIGINAL_OCR);

        // Then
        assertThat(ok("/api/search?q=escrow").path("totalHits").asInt()).isEqualTo(59);
        assertThat(ok("/api/status").path("status").asText()).isEqualTo("READY");
    }

    @Test
    @DisplayName("Degradation: the PDF endpoint is a 404 problem+json until a PDF is present, then serves it inline")
    void degradation_pdfAbsentThenPresent() throws IOException {
        // Given - no PDF in the data folder
        ResponseEntity<JsonNode> missing = get("/api/package/pdf");

        // Then
        assertThat(missing.getStatusCode()).isEqualTo(HttpStatus.NOT_FOUND);
        assertThat(missing.getHeaders().getContentType().isCompatibleWith(MediaType.APPLICATION_PROBLEM_JSON)).isTrue();
        assertThat(missing.getBody().path("title").asText()).isEqualTo("Resource not found");
        assertThat(ok("/api/search?q=escrow").path("totalHits").asInt()).as("search works without the PDF").isEqualTo(59);

        // When - the PDF is added
        sampleDataModified = true;
        byte[] pdf = "%PDF-1.4 functional test".getBytes(StandardCharsets.UTF_8);
        Files.write(PDF, pdf);
        ResponseEntity<byte[]> served = rest.getForEntity("/api/package/pdf", byte[].class);

        // Then
        assertThat(served.getStatusCode()).isEqualTo(HttpStatus.OK);
        assertThat(served.getHeaders().getContentType()).isEqualTo(MediaType.APPLICATION_PDF);
        assertThat(served.getHeaders().getFirst("Content-Disposition")).startsWith("inline");
        assertThat(served.getBody()).isEqualTo(pdf);
    }

    // ================================================================ correctness under change

    @Test
    @DisplayName("Change: renaming a document in package.json is visible to the very next search and package request, without a restart")
    void change_manifestEditIsReflectedOnTheNextRequest() throws IOException {
        // Given
        assertThat(hitOnPage(search("escrow"), 362).path("documentTitle").asText()).isEqualTo(ESCROW_DISCLOSURE_TITLE);

        // When
        editManifest(ESCROW_DISCLOSURE_TITLE, "RENAMED WHILE RUNNING");

        // Then
        assertThat(hitOnPage(search("escrow"), 362).path("documentTitle").asText()).isEqualTo("RENAMED WHILE RUNNING");
        assertThat(asList(ok("/api/package").path("documents")))
                .anyMatch(document -> "RENAMED WHILE RUNNING".equals(document.path("title").asText()));
    }

    @Test
    @DisplayName("Change: an invalid package.json is rejected with a 503 on every request, and fixing it restores service")
    void change_invalidManifestIsRejectedThenRecovers() throws IOException {
        // When - urla-v2 is edited to start on page 5, overlapping urla-v1 (pages 1-9)
        editManifest("\"startPage\": 10,", "\"startPage\": 5,");

        // Then - rejected consistently, as a problem+json, not served from a stale or half-applied cache
        for (int attempt = 0; attempt < 2; attempt++) {
            ResponseEntity<JsonNode> search = get("/api/search?q=escrow");
            assertThat(search.getStatusCode()).isEqualTo(HttpStatus.SERVICE_UNAVAILABLE);
            assertThat(search.getBody().path("title").asText()).isEqualTo("Package manifest unavailable");
            assertThat(search.getBody().path("detail").asText()).contains("Overlapping document page ranges");
            assertThat(get("/api/package").getStatusCode()).isEqualTo(HttpStatus.SERVICE_UNAVAILABLE);
        }

        // When - fixed
        write(MANIFEST, ORIGINAL_MANIFEST);

        // Then
        assertThat(ok("/api/search?q=escrow").path("totalHits").asInt()).isEqualTo(59);
        assertThat(asList(ok("/api/package").path("documents"))).hasSize(40);
    }

    @Test
    @DisplayName("Change: replacing the OCR file is visible to the next search, and old content is gone")
    void change_OCREditIsReflectedOnTheNextRequest() throws IOException {
        // Given
        assertThat(search("escrow").path("totalHits").asInt()).isEqualTo(59);

        // When
        sampleDataModified = true;
        write(OCR, "zebra crossing ahead\fsecond page with another zebra\f");

        // Then
        assertThat(pagesOf(search("zebra"))).containsExactlyInAnyOrder(1, 2);
        assertThat(search("escrow").path("totalHits").asInt()).isZero();
        assertThat(ok("/api/status").path("indexedPages").asInt()).isEqualTo(2);
        assertThat(ok("/api/page/2").path("text").asText()).contains("another zebra");
    }

    // ================================================================ performance and observability

    @Test
    @DisplayName("Observability: only the first search after a change pays for the index; repeats report indexBuildMs 0 and are faster")
    void observability_coldVersusWarmSearch() throws IOException {
        // Given - invalidate the index so the next search is cold
        touch(OCR);

        // When
        JsonNode cold = search("escrow");
        JsonNode warm = search("escrow");

        // Then
        JsonNode coldTimings = cold.path("timings");
        JsonNode warmTimings = warm.path("timings");
        assertThat(coldTimings.path("indexBuildMs").asLong()).isPositive();
        assertThat(warmTimings.path("indexBuildMs").asLong()).isZero();
        assertThat(warmTimings.path("totalMs").asLong()).isLessThan(coldTimings.path("totalMs").asLong());
        for (String stage : List.of("indexBuildMs", "parseMs", "searchMs", "totalMs")) {
            assertThat(coldTimings.has(stage) && warmTimings.has(stage)).as(stage).isTrue();
        }
        assertThat(ok("/api/status").path("indexBuildMs").asLong()).isEqualTo(coldTimings.path("indexBuildMs").asLong());
    }

    @Test
    @DisplayName("Memory bound: repeated rebuilds never accumulate documents; the index stays at one document per page with text")
    void memoryBound_indexSizeDoesNotGrowAcrossRebuilds() throws IOException {
        for (int rebuild = 0; rebuild < 4; rebuild++) {
            // Given / When
            touch(OCR);
            search("escrow");

            // Then
            JsonNode status = ok("/api/status");
            assertThat(status.path("status").asText()).isEqualTo("READY");
            assertThat(status.path("indexedPages").asInt()).as("rebuild %d", rebuild).isEqualTo(PAGES_WITH_TEXT);
            assertThat(status.path("memoryBound").asText()).isNotBlank();
        }
        assertThat(search("escrow").path("totalHits").asInt()).as("no duplicate hits after rebuilds").isEqualTo(59);
    }

    @Test
    @DisplayName("Concurrency: simultaneous searches against a stale index all succeed with identical results")
    void concurrency_parallelSearchesAgree() throws Exception {
        // Given - a stale index and eight simultaneous callers
        touch(OCR);
        ExecutorService pool = Executors.newFixedThreadPool(8);

        // When
        try {
            List<Future<JsonNode>> calls = new ArrayList<>();
            for (int i = 0; i < 8; i++) {
                calls.add(pool.submit(() -> search("\"cash to close\"")));
            }

            // Then
            Set<Set<Integer>> distinctResults = new LinkedHashSet<>();
            for (Future<JsonNode> call : calls) {
                JsonNode result = call.get(60, TimeUnit.SECONDS);
                assertThat(result.path("totalHits").asInt()).isEqualTo(19);
                distinctResults.add(pagesOf(result));
            }
            assertThat(distinctResults).hasSize(1);
        } finally {
            pool.shutdownNow();
        }
    }

    // ================================================================ API errors and UI

    @Test
    @DisplayName("Errors: invalid requests are 400 problem+json documents that say what is wrong")
    void errors_invalidRequestsAreProblemDetails() {
        Map<String, String> expectedDetailByUrl = new HashMap<>();
        expectedDetailByUrl.put("/api/search", "q is required");
        expectedDetailByUrl.put("/api/search?q=++", "q is required");
        expectedDetailByUrl.put("/api/search?q=escrow&size=101", "size must be between 1 and 100");
        expectedDetailByUrl.put("/api/search?q=escrow&size=0", "size must be between 1 and 100");
        expectedDetailByUrl.put("/api/search?q=escrow&page=-1", "page must be >= 0");
        expectedDetailByUrl.put("/api/page/0", "page must be >= 1");

        expectedDetailByUrl.forEach((url, detail) -> {
            ResponseEntity<JsonNode> response = get(url);
            assertThat(response.getStatusCode()).as(url).isEqualTo(HttpStatus.BAD_REQUEST);
            assertThat(response.getHeaders().getContentType().isCompatibleWith(MediaType.APPLICATION_PROBLEM_JSON)).as(url).isTrue();
            assertThat(response.getBody().path("detail").asText()).as(url).contains(detail);
        });
    }

    @Test
    @DisplayName("Errors: a malformed search expression is a 400 'Invalid search query', and the next valid search still works")
    void errors_malformedQueryDoesNotBreakTheService() {
        // When
        ResponseEntity<JsonNode> bad = get("/api/search?q=escrow AND");

        // Then
        assertThat(bad.getStatusCode()).isEqualTo(HttpStatus.BAD_REQUEST);
        assertThat(bad.getBody().path("title").asText()).isEqualTo("Invalid search query");
        assertThat(ok("/api/search?q=escrow").path("totalHits").asInt()).isEqualTo(59);
    }

    @Test
    @DisplayName("Errors: wrong method and unknown routes use the same problem+json format")
    void errors_wrongMethodAndUnknownRoute() {
        // When
        ResponseEntity<JsonNode> wrongMethod = rest.postForEntity("/api/search?q=escrow", null, JsonNode.class);
        ResponseEntity<JsonNode> unknown = get("/api/does-not-exist");

        // Then
        assertThat(wrongMethod.getStatusCode()).isEqualTo(HttpStatus.METHOD_NOT_ALLOWED);
        assertThat(wrongMethod.getBody().path("status").asInt()).isEqualTo(405);
        assertThat(unknown.getStatusCode()).isEqualTo(HttpStatus.NOT_FOUND);
        assertThat(unknown.getHeaders().getContentType().isCompatibleWith(MediaType.APPLICATION_PROBLEM_JSON)).isTrue();
    }

    @Test
    @DisplayName("UI: the browser application and its assets are served by the same application")
    void ui_staticAssetsAreServed() {
        // When
        ResponseEntity<String> page = rest.getForEntity("/", String.class);
        ResponseEntity<String> script = rest.getForEntity("/app.js", String.class);
        ResponseEntity<String> styles = rest.getForEntity("/styles.css", String.class);

        // Then
        assertThat(page.getStatusCode()).isEqualTo(HttpStatus.OK);
        assertThat(page.getBody()).contains("Loan Package Search").contains("/app.js");
        assertThat(script.getStatusCode()).isEqualTo(HttpStatus.OK);
        assertThat(script.getBody()).contains("/api/search");
        assertThat(styles.getStatusCode()).isEqualTo(HttpStatus.OK);
    }

    // ================================================================ helpers

    private ResponseEntity<JsonNode> get(String url) {
        return rest.getForEntity(url, JsonNode.class);
    }

    private JsonNode ok(String url) {
        ResponseEntity<JsonNode> response = get(url);
        assertThat(response.getStatusCode().is2xxSuccessful()).as("GET %s -> %s", url, response.getStatusCode()).isTrue();
        return response.getBody();
    }

    private JsonNode search(String query) {
        ResponseEntity<JsonNode> response = rest.getForEntity("/api/search?size=100&q={q}", JsonNode.class, query);
        assertThat(response.getStatusCode()).as("search '%s'", query).isEqualTo(HttpStatus.OK);
        return response.getBody();
    }

    private String pageText(int page) {
        return ok("/api/page/" + page).path("text").asText();
    }

    private Map<String, JsonNode> documentsById() {
        Map<String, JsonNode> byId = new HashMap<>();
        asList(ok("/api/package").path("documents")).forEach(document -> byId.put(document.path("id").asText(), document));
        return byId;
    }

    private static JsonNode hitOnPage(JsonNode searchResult, int page) {
        return asList(searchResult.path("results")).stream().filter(hit -> hit.path("page").asInt() == page)
                .findFirst().orElseThrow(() -> new AssertionError("no hit on page " + page));
    }

    private static List<JsonNode> asList(JsonNode array) {
        List<JsonNode> items = new ArrayList<>();
        array.forEach(items::add);
        return items;
    }

    private static List<JsonNode> sortedByStartPage(List<JsonNode> documents) {
        return documents.stream().sorted(Comparator.comparingInt(d -> d.path("startPage").asInt())).toList();
    }

    private static List<Integer> pageList(JsonNode searchResult) {
        return asList(searchResult.path("results")).stream().map(hit -> hit.path("page").asInt()).toList();
    }

    private static Set<Integer> pagesOf(JsonNode searchResult) {
        return new LinkedHashSet<>(pageList(searchResult));
    }

    /** Reduces text to lower-case words separated by single spaces, which is what the analyzer indexes. */
    private static String normalised(String text) {
        return text.toLowerCase().replaceAll("[^\\p{L}\\p{N}]+", " ").trim();
    }

    private void editManifest(String from, String to) throws IOException {
        assertThat(ORIGINAL_MANIFEST).contains(from);
        sampleDataModified = true;
        write(MANIFEST, ORIGINAL_MANIFEST.replace(from, to));
    }

    // File mtimes can be too coarse to tell quick rewrites apart, so every write gets a strictly later one.
    private static void write(Path file, String content) throws IOException {
        Files.writeString(file, content, StandardCharsets.UTF_8);
        touch(file);
    }

    private static void touch(Path file) throws IOException {
        Files.setLastModifiedTime(file, FileTime.fromMillis(CLOCK.addAndGet(5_000)));
    }

    private static String readSample(String relativePath) {
        try {
            return Files.readString(Path.of(relativePath), StandardCharsets.UTF_8);
        } catch (IOException e) {
            throw new UncheckedIOException("The functional tests need the sample file " + relativePath
                    + " (run Maven from the project folder)", e);
        }
    }

    private static Path createWorkdir() {
        try {
            Path dir = Files.createTempDirectory("loan-functional");
            Files.createDirectories(dir.resolve("data"));
            write(dir.resolve("package.json"), ORIGINAL_MANIFEST);
            write(dir.resolve("data/package_seed20260911_layout ().txt"), ORIGINAL_OCR);
            return dir;
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }
}