package com.example.loansearch.api;

import com.example.loansearch.api.dto.IndexStatusResponse;
import com.example.loansearch.api.dto.PackageResponse;
import com.example.loansearch.api.dto.PageResponse;
import com.example.loansearch.api.dto.SearchRequest;
import com.example.loansearch.api.dto.SearchResponse;
import com.example.loansearch.exception.InvalidRequestException;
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
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.junit.jupiter.api.io.TempDir;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.core.io.FileSystemResource;
import org.springframework.core.io.Resource;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

/** The controller only routes and maps, so its collaborators are mocked and the assertions are about mapping. */
@ExtendWith(MockitoExtension.class)
class PackageControllerTest {

    private static final DocumentEntry DOC = new DocumentEntry("d1", "Doc One", "Disclosure", 1, 3, "1.0", "Current");

    @Mock private PackageService packages;
    @Mock private SearchService search;
    @InjectMocks private PackageController controller;

    @TempDir private Path tmp;

    @Test
    @DisplayName("packageInfo: maps the package summary and its documents to the response")
    void packageInfo_mapsSummary() {
        // Given
        when(packages.summary()).thenReturn(new PackageSummary("pkg-1", "LN-42", "Jane Doe", "ABC", 560, List.of(DOC)));

        // When
        PackageResponse response = controller.packageInfo();

        // Then
        assertThat(response.packageId()).isEqualTo("pkg-1");
        assertThat(response.loanNumber()).isEqualTo("LN-42");
        assertThat(response.borrower()).isEqualTo("Jane Doe");
        assertThat(response.lender()).isEqualTo("ABC");
        assertThat(response.pageCount()).isEqualTo(560);
        assertThat(response.documents()).singleElement().satisfies(document -> {
            assertThat(document.id()).isEqualTo("d1");
            assertThat(document.title()).isEqualTo("Doc One");
            assertThat(document.type()).isEqualTo("Disclosure");
            assertThat(document.startPage()).isEqualTo(1);
            assertThat(document.endPage()).isEqualTo(3);
            assertThat(document.version()).isEqualTo("1.0");
            assertThat(document.status()).isEqualTo("Current");
        });
        verifyNoInteractions(search);
    }

    @Test
    @DisplayName("search: passes the validated request to the search service and maps hits and timings")
    void search_delegatesAndMaps() {
        // Given
        var hit = new SearchHit(362, "d1", "Doc One", "Disclosure", "1.0", 1.403, "…snippet…");
        when(search.search("escrow", 2, 50)).thenReturn(new SearchResult("escrow", 59, 2, 50, List.of(hit),
                IndexStatus.READY, new SearchTimings(0, 1, 2, 5)));

        // When
        SearchResponse response = controller.search(new SearchRequest("escrow", 2, 50));

        // Then
        assertThat(response.query()).isEqualTo("escrow");
        assertThat(response.totalHits()).isEqualTo(59);
        assertThat(response.page()).isEqualTo(2);
        assertThat(response.size()).isEqualTo(50);
        assertThat(response.status()).isEqualTo(IndexStatus.READY);
        assertThat(response.results()).containsExactly(
                new SearchResponse.Hit(362, "d1", "Doc One", "Disclosure", "1.0", 1.403, "…snippet…"));
        assertThat(response.timings()).isEqualTo(new SearchResponse.Timings(0, 1, 2, 5));
        verifyNoInteractions(packages);
    }

    @Test
    @DisplayName("search: applies the default paging when the request omits page and size")
    void search_usesDefaultPaging() {
        // Given
        when(search.search("escrow", 0, 20)).thenReturn(new SearchResult("escrow", 0, 0, 20, List.of(),
                IndexStatus.READY, new SearchTimings(0, 0, 0, 0)));

        // When
        controller.search(new SearchRequest("escrow", null, null));

        // Then
        verify(search).search("escrow", 0, 20);
    }

    @Test
    @DisplayName("page: maps the page content, including the availability flag")
    void page_mapsContent() {
        // Given
        when(packages.page(3)).thenReturn(new PageContent(3, "page text"));
        when(packages.page(4)).thenReturn(PageContent.unavailable(4));

        // When / Then
        assertThat(controller.page(3)).isEqualTo(new PageResponse(3, true, "page text"));
        assertThat(controller.page(4)).isEqualTo(new PageResponse(4, false, ""));
    }

    @Test
    @DisplayName("page: lets a business-rule violation from the service reach the exception handler")
    void page_propagatesInvalidRequest() {
        // Given
        when(packages.page(0)).thenThrow(new InvalidRequestException("page must be >= 1"));

        // When / Then
        assertThatThrownBy(() -> controller.page(0))
                .isInstanceOf(InvalidRequestException.class)
                .hasMessage("page must be >= 1");
    }

    @Test
    @DisplayName("status: maps the index state, including the failure detail")
    void status_mapsState() {
        // Given
        when(search.status()).thenReturn(IndexState.failed("boom"));

        // When
        IndexStatusResponse response = controller.status();

        // Then
        assertThat(response.status()).isEqualTo(IndexStatus.ERROR);
        assertThat(response.detail()).isEqualTo("boom");
        assertThat(response.indexedPages()).isZero();
        assertThat(response.memoryBound()).isNotBlank();
        verifyNoInteractions(packages);
    }

    @Test
    @DisplayName("pdf: streams the file inline with the PDF content type")
    void pdf_returnsInlinePdf() throws Exception {
        // Given
        Path pdf = Files.writeString(tmp.resolve("loan.pdf"), "%PDF-1.4 fake");
        when(packages.pdf()).thenReturn(pdf);

        // When
        ResponseEntity<Resource> response = controller.pdf();

        // Then
        assertThat(response.getStatusCode().value()).isEqualTo(200);
        assertThat(response.getHeaders().getContentType()).isEqualTo(MediaType.APPLICATION_PDF);
        assertThat(response.getHeaders().getFirst(HttpHeaders.CONTENT_DISPOSITION))
                .startsWith("inline").contains("loan-package.pdf");
        assertThat(response.getBody()).isInstanceOf(FileSystemResource.class);
        assertThat(response.getBody().getFile().toPath()).isEqualTo(pdf);
    }

    @Test
    @DisplayName("pdf: lets a missing PDF reach the exception handler instead of building a response")
    void pdf_propagatesNotFound() {
        // Given
        when(packages.pdf()).thenThrow(new ResourceNotFoundException("The original PDF is not available"));

        // When / Then
        assertThatThrownBy(() -> controller.pdf())
                .isInstanceOf(ResourceNotFoundException.class)
                .hasMessage("The original PDF is not available");
    }
}