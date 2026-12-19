package com.example.loansearch.model;

import com.example.loansearch.model.PackageManifest.DocumentEntry;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;

import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;

class PackageManifestTest {

    private static DocumentEntry doc(String id, int start, int end) {
        return new DocumentEntry(id, "Title " + id, "Type", start, end, "1.0", "Current");
    }

    private static PackageManifest manifestOf(DocumentEntry... documents) {
        return new PackageManifest("pkg", "LN-1", "Jane", "Lender", "OCR.txt", "loan.pdf", List.of(documents));
    }

    @ParameterizedTest(name = "[{index}] page {0} belongs to {1}")
    @CsvSource({"1,first", "3,first", "4,second", "9,second"})
    @DisplayName("documentForPage: finds the owning document, including both ends of a range")
    void documentForPage_findsOwnerIncludingBoundaries(int page, String expectedId) {
        // Given
        PackageManifest manifest = manifestOf(doc("first", 1, 3), doc("second", 4, 9));

        // When
        var owner = manifest.documentForPage(page);

        // Then
        assertThat(owner).get().extracting(DocumentEntry::id).isEqualTo(expectedId);
    }

    @ParameterizedTest(name = "[{index}] page {0} has no owner")
    @CsvSource({"0", "-1", "4", "100"})
    @DisplayName("documentForPage: returns empty for a page no document claims")
    void documentForPage_emptyOutsideRanges(int page) {
        // Given
        PackageManifest manifest = manifestOf(doc("only", 1, 3));

        // When / Then
        assertThat(manifest.documentForPage(page)).isEmpty();
    }

    @Test
    @DisplayName("lastPage: is the highest end page regardless of document order")
    void lastPage_isHighestEndPage() {
        // Given
        PackageManifest manifest = manifestOf(doc("b", 10, 20), doc("a", 1, 9));

        // When / Then
        assertThat(manifest.lastPage()).isEqualTo(20);
    }

    @Test
    @DisplayName("lastPage: is zero when the manifest has no documents")
    void lastPage_zeroWithoutDocuments() {
        // Given / When / Then
        assertThat(manifestOf().lastPage()).isZero();
    }

    @ParameterizedTest(name = "[{index}] range 5-8 contains page {0}: {1}")
    @CsvSource({"4,false", "5,true", "8,true", "9,false"})
    @DisplayName("containsPage: is inclusive at both ends of the range")
    void containsPage_isInclusive(int page, boolean expected) {
        // Given
        DocumentEntry document = doc("d", 5, 8);

        // When / Then
        assertThat(document.containsPage(page)).isEqualTo(expected);
    }
}