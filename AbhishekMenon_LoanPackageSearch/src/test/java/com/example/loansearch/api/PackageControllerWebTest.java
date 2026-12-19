package com.example.loansearch.api;

import com.example.loansearch.exception.InvalidRequestException;
import com.example.loansearch.exception.InvalidSearchQueryException;
import com.example.loansearch.exception.ManifestException;
import com.example.loansearch.exception.ResourceNotFoundException;
import com.example.loansearch.index.IndexState;
import com.example.loansearch.index.IndexStatus;
import com.example.loansearch.model.PackageManifest.DocumentEntry;
import com.example.loansearch.service.PackageService;
import com.example.loansearch.service.PackageSummary;
import com.example.loansearch.service.PageContent;
import com.example.loansearch.service.SearchHit;
import com.example.loansearch.service.SearchResult;
import com.example.loansearch.service.SearchService;
import com.example.loansearch.service.SearchTimings;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.ValueSource;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;
import org.springframework.validation.beanvalidation.LocalValidatorFactoryBean;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;

import static org.hamcrest.Matchers.containsString;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.content;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * HTTP-level behaviour (binding, {@code @Valid}, RFC 7807 bodies) through a standalone MockMvc. No Spring
 * application context is started; the services behind the controller are mocked.
 */
@ExtendWith(MockitoExtension.class)
class PackageControllerWebTest {

    private static final DocumentEntry DOC = new DocumentEntry("d1", "Doc One", "Disclosure", 1, 3, "1.0", "Current");

    @Mock private PackageService packages;
    @Mock private SearchService search;
    @InjectMocks private PackageController controller;

    @TempDir private Path tmp;

    private MockMvc mvc;

    @BeforeEach
    void setUp() {
        var validator = new LocalValidatorFactoryBean();
        validator.afterPropertiesSet();
        mvc = MockMvcBuilders.standaloneSetup(controller)
                .setControllerAdvice(new ApiExceptionHandler())
                .setValidator(validator)
                .build();
    }

    private static SearchResult resultFor(String query) {
        var hit = new SearchHit(362, "d1", "Doc One", "Disclosure", "1.0", 1.403, "snippet");
        return new SearchResult(query, 59, 0, 20, List.of(hit), IndexStatus.READY, new SearchTimings(0, 1, 2, 5));
    }

    // ---------------------------------------------------------------- /api/search

    @Test
    @DisplayName("GET /api/search: with only q, searches page 0 of size 20 and returns the JSON result")
    void search_usesDefaultsAndReturnsJson() throws Exception {
        // Given
        when(search.search("escrow", 0, 20)).thenReturn(resultFor("escrow"));

        // When / Then
        mvc.perform(get("/api/search").param("q", "escrow"))
                .andExpect(status().isOk())
                .andExpect(content().contentTypeCompatibleWith(MediaType.APPLICATION_JSON))
                .andExpect(jsonPath("$.query").value("escrow"))
                .andExpect(jsonPath("$.totalHits").value(59))
                .andExpect(jsonPath("$.status").value("READY"))
                .andExpect(jsonPath("$.results[0].page").value(362))
                .andExpect(jsonPath("$.results[0].documentTitle").value("Doc One"))
                .andExpect(jsonPath("$.timings.totalMs").value(5));
        verify(search).search("escrow", 0, 20);
    }

    @ParameterizedTest(name = "[{index}] page={0}, size={1} is accepted")
    @CsvSource({"0,1", "0,100", "7,20"})
    @DisplayName("GET /api/search: accepts the boundary paging values")
    void search_acceptsBoundaryPaging(int page, int size) throws Exception {
        // Given
        when(search.search("q", page, size)).thenReturn(resultFor("q"));

        // When / Then
        mvc.perform(get("/api/search").param("q", "q").param("page", "" + page).param("size", "" + size))
                .andExpect(status().isOk());
        verify(search).search("q", page, size);
    }

    @Test
    @DisplayName("GET /api/search: rejects a missing q with a 400 problem+json that names the field")
    void search_missingQueryIsProblemDetail() throws Exception {
        mvc.perform(get("/api/search"))
                .andExpect(status().isBadRequest())
                .andExpect(content().contentTypeCompatibleWith(MediaType.APPLICATION_PROBLEM_JSON))
                .andExpect(jsonPath("$.status").value(400))
                .andExpect(jsonPath("$.title").value("Validation failed"))
                .andExpect(jsonPath("$.detail").value("q is required"))
                .andExpect(jsonPath("$.errors[0].field").value("q"))
                .andExpect(jsonPath("$.errors[0].message").value("q is required"));
        verifyNoInteractions(search, packages);
    }

    @ParameterizedTest(name = "[{index}] q=\"{0}\" is rejected")
    @ValueSource(strings = {"", " ", "   ", "\t"})
    @DisplayName("GET /api/search: rejects a blank q")
    void search_blankQueryIsRejected(String q) throws Exception {
        mvc.perform(get("/api/search").param("q", q))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.detail").value("q is required"));
        verifyNoInteractions(search);
    }

    @ParameterizedTest(name = "[{index}] size={0} is rejected")
    @ValueSource(strings = {"0", "-5", "101", "1000"})
    @DisplayName("GET /api/search: rejects a size outside 1..100")
    void search_invalidSizeIsRejected(String size) throws Exception {
        mvc.perform(get("/api/search").param("q", "escrow").param("size", size))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.detail").value("size must be between 1 and 100"))
                .andExpect(jsonPath("$.errors[0].field").value("size"));
        verifyNoInteractions(search);
    }

    @Test
    @DisplayName("GET /api/search: rejects a negative page")
    void search_negativePageIsRejected() throws Exception {
        mvc.perform(get("/api/search").param("q", "escrow").param("page", "-1"))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.detail").value("page must be >= 0"));
        verifyNoInteractions(search);
    }

    @Test
    @DisplayName("GET /api/search: reports every violated field at once")
    void search_reportsAllViolations() throws Exception {
        mvc.perform(get("/api/search").param("q", " ").param("size", "500").param("page", "-2"))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.errors.length()").value(3))
                .andExpect(jsonPath("$.detail").value(containsString("q is required")))
                .andExpect(jsonPath("$.detail").value(containsString("size must be between 1 and 100")))
                .andExpect(jsonPath("$.detail").value(containsString("page must be >= 0")));
    }

    @Test
    @DisplayName("GET /api/search: rejects a non-numeric page with a 400 problem+json")
    void search_nonNumericPageIsRejected() throws Exception {
        mvc.perform(get("/api/search").param("q", "escrow").param("page", "abc"))
                .andExpect(status().isBadRequest())
                .andExpect(content().contentTypeCompatibleWith(MediaType.APPLICATION_PROBLEM_JSON));
        verifyNoInteractions(search);
    }

    @Test
    @DisplayName("GET /api/search: rejects an unsupported HTTP method with a 405 problem+json")
    void search_wrongMethod() throws Exception {
        mvc.perform(post("/api/search").param("q", "escrow"))
                .andExpect(status().isMethodNotAllowed())
                .andExpect(content().contentTypeCompatibleWith(MediaType.APPLICATION_PROBLEM_JSON))
                .andExpect(jsonPath("$.status").value(405));
        verifyNoInteractions(search);
    }

    // ---------------------------------------------------------------- /api/page

    @Test
    @DisplayName("GET /api/page/{n}: returns the page text and availability")
    void page_returnsContent() throws Exception {
        // Given
        when(packages.page(2)).thenReturn(new PageContent(2, "page two"));

        // When / Then
        mvc.perform(get("/api/page/2"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.page").value(2))
                .andExpect(jsonPath("$.available").value(true))
                .andExpect(jsonPath("$.text").value("page two"));
    }

    @Test
    @DisplayName("GET /api/page/{n}: maps the service's business-rule error to a 400 problem+json")
    void page_invalidNumberIsProblemDetail() throws Exception {
        // Given
        when(packages.page(0)).thenThrow(new InvalidRequestException("page must be >= 1"));

        // When / Then
        mvc.perform(get("/api/page/0"))
                .andExpect(status().isBadRequest())
                .andExpect(content().contentTypeCompatibleWith(MediaType.APPLICATION_PROBLEM_JSON))
                .andExpect(jsonPath("$.title").value("Invalid request"))
                .andExpect(jsonPath("$.detail").value("page must be >= 1"));
    }

    @Test
    @DisplayName("GET /api/page/{n}: rejects a non-numeric page number with a 400 problem+json")
    void page_nonNumericIsRejected() throws Exception {
        mvc.perform(get("/api/page/abc"))
                .andExpect(status().isBadRequest())
                .andExpect(content().contentTypeCompatibleWith(MediaType.APPLICATION_PROBLEM_JSON));
        verifyNoInteractions(packages);
    }

    // ---------------------------------------------------------------- /api/package, /api/status, /api/package/pdf

    @Test
    @DisplayName("GET /api/package: returns the package metadata and documents")
    void packageInfo_returnsJson() throws Exception {
        // Given
        when(packages.summary()).thenReturn(new PackageSummary("pkg-1", "LN-42", "Jane", "ABC", 560, List.of(DOC)));

        // When / Then
        mvc.perform(get("/api/package"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.packageId").value("pkg-1"))
                .andExpect(jsonPath("$.pageCount").value(560))
                .andExpect(jsonPath("$.documents[0].id").value("d1"))
                .andExpect(jsonPath("$.documents[0].endPage").value(3));
    }

    @Test
    @DisplayName("GET /api/package: maps an unavailable manifest to a 503 problem+json")
    void packageInfo_manifestUnavailable() throws Exception {
        // Given
        when(packages.summary()).thenThrow(new ManifestException("Overlapping document page ranges at b"));

        // When / Then
        mvc.perform(get("/api/package"))
                .andExpect(status().isServiceUnavailable())
                .andExpect(content().contentTypeCompatibleWith(MediaType.APPLICATION_PROBLEM_JSON))
                .andExpect(jsonPath("$.title").value("Package manifest unavailable"))
                .andExpect(jsonPath("$.detail").value("Overlapping document page ranges at b"));
    }

    @Test
    @DisplayName("GET /api/package: hides the cause of an unexpected failure behind a generic 500")
    void packageInfo_unexpectedFailure() throws Exception {
        // Given
        when(packages.summary()).thenThrow(new IllegalStateException("internal detail that must not leak"));

        // When / Then
        mvc.perform(get("/api/package"))
                .andExpect(status().isInternalServerError())
                .andExpect(jsonPath("$.detail").value("An unexpected error occurred."));
    }

    @Test
    @DisplayName("GET /api/status: returns the index status as an enum name")
    void status_returnsIndexState() throws Exception {
        // Given
        when(search.status()).thenReturn(IndexState.ready(280, 350));

        // When / Then
        mvc.perform(get("/api/status"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.status").value("READY"))
                .andExpect(jsonPath("$.indexedPages").value(280))
                .andExpect(jsonPath("$.indexBuildMs").value(350))
                .andExpect(jsonPath("$.detail").doesNotExist());
    }

    @Test
    @DisplayName("GET /api/package/pdf: serves the PDF inline when it exists")
    void pdf_served() throws Exception {
        // Given
        Path pdf = Files.writeString(tmp.resolve("loan.pdf"), "%PDF-1.4 fake");
        when(packages.pdf()).thenReturn(pdf);

        // When / Then
        mvc.perform(get("/api/package/pdf"))
                .andExpect(status().isOk())
                .andExpect(content().contentType(MediaType.APPLICATION_PDF))
                .andExpect(content().string("%PDF-1.4 fake"));
    }

    @Test
    @DisplayName("GET /api/package/pdf: answers 404 problem+json when there is no PDF")
    void pdf_missing() throws Exception {
        // Given
        when(packages.pdf()).thenThrow(new ResourceNotFoundException("The original PDF is not available"));

        // When / Then
        mvc.perform(get("/api/package/pdf"))
                .andExpect(status().isNotFound())
                .andExpect(content().contentTypeCompatibleWith(MediaType.APPLICATION_PROBLEM_JSON))
                .andExpect(jsonPath("$.title").value("Resource not found"));
    }

    @Test
    @DisplayName("GET /api/search: an invalid query expression from the service is a 400 problem+json")
    void search_invalidExpression() throws Exception {
        // Given
        when(search.search(anyString(), anyInt(), anyInt()))
                .thenThrow(new InvalidSearchQueryException("Invalid search query: bad"));

        // When / Then
        mvc.perform(get("/api/search").param("q", "escrow AND"))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.title").value("Invalid search query"))
                .andExpect(jsonPath("$.detail").value("Invalid search query: bad"));
    }
}