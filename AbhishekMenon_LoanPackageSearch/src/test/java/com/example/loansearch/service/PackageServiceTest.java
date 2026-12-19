package com.example.loansearch.service;

import com.example.loansearch.exception.InvalidRequestException;
import com.example.loansearch.exception.ManifestException;
import com.example.loansearch.exception.ResourceNotFoundException;
import com.example.loansearch.model.PackageManifest;
import com.example.loansearch.model.PackageManifest.DocumentEntry;
import com.example.loansearch.repository.PackageFileRepository;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.ValueSource;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

import java.nio.file.Path;
import java.util.List;
import java.util.Optional;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.verifyNoMoreInteractions;
import static org.mockito.Mockito.when;

@ExtendWith(MockitoExtension.class)
class PackageServiceTest {

    private static final Path OCR_PATH = Path.of("/data/OCR.txt");
    private static final Path PDF_PATH = Path.of("/data/loan.pdf");
    private static final DocumentEntry DOC = new DocumentEntry("d1", "Doc One", "Disclosure", 1, 40, "1.0", "Current");

    @Mock private ManifestService manifests;
    @Mock private PackageFileRepository files;
    @InjectMocks private PackageService service;

    private static PackageManifest manifest() {
        return new PackageManifest("pkg-1", "LN-42", "Jane Doe", "ABC Mortgage", "OCR.txt", "loan.pdf", List.of(DOC));
    }

    private void givenOCRPages(List<String> pages) {
        when(manifests.get()).thenReturn(manifest());
        when(manifests.resolve("OCR.txt")).thenReturn(OCR_PATH);
        when(files.readOcrPages(OCR_PATH)).thenReturn(Optional.of(pages));
    }

    private void givenocrMissing() {
        when(manifests.get()).thenReturn(manifest());
        when(manifests.resolve("OCR.txt")).thenReturn(OCR_PATH);
        when(files.readOcrPages(OCR_PATH)).thenReturn(Optional.empty());
    }

    // ---------------------------------------------------------------- summary

    @Test
    @DisplayName("summary: returns the package metadata with the page count taken from the OCR file")
    void summary_usesOCRPageCount() {
        // Given
        givenOCRPages(List.of("a", "", "c"));

        // When
        PackageSummary summary = service.summary();

        // Then
        assertThat(summary.packageId()).isEqualTo("pkg-1");
        assertThat(summary.loanNumber()).isEqualTo("LN-42");
        assertThat(summary.borrower()).isEqualTo("Jane Doe");
        assertThat(summary.lender()).isEqualTo("ABC Mortgage");
        assertThat(summary.pageCount()).isEqualTo(3);
        assertThat(summary.documents()).containsExactly(DOC);
        verify(files).readOcrPages(OCR_PATH);
    }

    @Test
    @DisplayName("summary: falls back to the manifest's last page when the OCR file is missing")
    void summary_fallsBackToManifestWhenocrMissing() {
        // Given
        givenocrMissing();

        // When
        PackageSummary summary = service.summary();

        // Then
        assertThat(summary.pageCount()).isEqualTo(40);
    }

    @Test
    @DisplayName("summary: propagates a manifest failure without touching the OCR file")
    void summary_propagatesManifestFailure() {
        // Given
        when(manifests.get()).thenThrow(new ManifestException("Package manifest not found: /x"));

        // When / Then
        assertThatThrownBy(() -> service.summary())
                .isInstanceOf(ManifestException.class)
                .hasMessage("Package manifest not found: /x");
        verifyNoInteractions(files);
    }

    // ---------------------------------------------------------------- page

    @ParameterizedTest(name = "[{index}] page {0} -> \"{1}\"")
    @CsvSource({"1,first", "2,second", "3,third"})
    @DisplayName("page: returns the text of a one-based page, including the first and last")
    void page_returnsRequestedText(int number, String expected) {
        // Given
        givenOCRPages(List.of("first", "second", "third"));

        // When
        PageContent page = service.page(number);

        // Then
        assertThat(page.number()).isEqualTo(number);
        assertThat(page.text()).isEqualTo(expected);
        assertThat(page.available()).isTrue();
    }

    @ParameterizedTest(name = "[{index}] page {0} is unavailable")
    @ValueSource(ints = {4, 50, Integer.MAX_VALUE})
    @DisplayName("page: reports a page beyond the last one as unavailable with empty text")
    void page_beyondEndIsUnavailable(int number) {
        // Given
        givenOCRPages(List.of("first", "second", "third"));

        // When
        PageContent page = service.page(number);

        // Then
        assertThat(page).isEqualTo(PageContent.unavailable(number));
        assertThat(page.available()).isFalse();
    }

    @Test
    @DisplayName("page: reports a blank page as unavailable with empty text even though it exists in the OCR file")
    void page_blankPageIsUnavailable() {
        // Given
        givenOCRPages(List.of("first", "  \n", "third"));

        // When
        PageContent page = service.page(2);

        // Then
        assertThat(page).isEqualTo(PageContent.unavailable(2));
        assertThat(page.available()).isFalse();
    }

    @Test
    @DisplayName("page: degrades gracefully to unavailable when the OCR file is missing")
    void page_ocrMissing() {
        // Given
        givenocrMissing();

        // When
        PageContent page = service.page(1);

        // Then
        assertThat(page).isEqualTo(PageContent.unavailable(1));
    }

    @ParameterizedTest(name = "[{index}] page {0} is rejected")
    @ValueSource(ints = {0, -1, Integer.MIN_VALUE})
    @DisplayName("page: rejects page numbers below 1 before touching the manifest or any file")
    void page_rejectsBelowOne(int number) {
        // Given - no stubbing: the guard clause must fire first

        // When / Then
        assertThatThrownBy(() -> service.page(number))
                .isInstanceOf(InvalidRequestException.class)
                .hasMessage("page must be >= 1");
        verifyNoInteractions(manifests, files);
    }

    // ---------------------------------------------------------------- pdf

    @Test
    @DisplayName("pdf: returns the resolved path of the PDF when it exists")
    void pdf_returnsPathWhenPresent() {
        // Given
        when(manifests.get()).thenReturn(manifest());
        when(manifests.resolve("loan.pdf")).thenReturn(PDF_PATH);
        when(files.findFile(PDF_PATH)).thenReturn(Optional.of(PDF_PATH));

        // When / Then
        assertThat(service.pdf()).isEqualTo(PDF_PATH);
    }

    @Test
    @DisplayName("pdf: throws ResourceNotFoundException without leaking the file path when the PDF is absent")
    void pdf_missing() {
        // Given
        when(manifests.get()).thenReturn(manifest());
        when(manifests.resolve("loan.pdf")).thenReturn(PDF_PATH);
        when(files.findFile(PDF_PATH)).thenReturn(Optional.empty());

        // When / Then
        assertThatThrownBy(() -> service.pdf())
                .isInstanceOf(ResourceNotFoundException.class)
                .hasMessage("The original PDF is not available");
        verify(files).findFile(PDF_PATH);
        verifyNoMoreInteractions(files);
    }
}