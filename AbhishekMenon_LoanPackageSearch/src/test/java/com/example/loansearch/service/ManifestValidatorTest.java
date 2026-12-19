package com.example.loansearch.service;

import com.example.loansearch.exception.ManifestException;
import com.example.loansearch.model.PackageManifest;
import com.example.loansearch.model.PackageManifest.DocumentEntry;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;

import java.util.List;

import static org.assertj.core.api.Assertions.assertThatCode;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/** Pure validation logic with no collaborators. */
class ManifestValidatorTest {

    private final ManifestValidator validator = new ManifestValidator();

    private static DocumentEntry doc(String id, int start, int end) {
        return new DocumentEntry(id, "Title " + id, "Type", start, end, "1.0", "Current");
    }

    private static PackageManifest manifestOf(List<DocumentEntry> documents) {
        return new PackageManifest("pkg", "LN-1", "Jane", "Lender", "OCR.txt", "loan.pdf", documents);
    }

    @ParameterizedTest(name = "[{index}] {0}-{1} and {2}-{3} are accepted")
    @CsvSource({"1,5,6,9", "1,1,2,2", "6,9,1,5", "1,5,100,200"})
    @DisplayName("validate: accepts adjacent, single-page, unsorted and gapped non-overlapping ranges")
    void validate_acceptsValidRanges(int s1, int e1, int s2, int e2) {
        // Given
        PackageManifest manifest = manifestOf(List.of(doc("a", s1, e1), doc("b", s2, e2)));

        // When / Then
        assertThatCode(() -> validator.validate(manifest)).doesNotThrowAnyException();
    }

    @Test
    @DisplayName("validate: accepts an empty documents list")
    void validate_acceptsEmptyDocuments() {
        assertThatCode(() -> validator.validate(manifestOf(List.of()))).doesNotThrowAnyException();
    }

    @Test
    @DisplayName("validate: rejects a manifest without a documents list")
    void validate_rejectsMissingDocuments() {
        assertThatThrownBy(() -> validator.validate(manifestOf(null)))
                .isInstanceOf(ManifestException.class)
                .hasMessage("documents is required");
    }

    @ParameterizedTest(name = "[{index}] range {0}-{1} is rejected")
    @CsvSource({"0,5", "-3,2", "5,4", "10,1"})
    @DisplayName("validate: rejects a range that starts before page 1 or ends before it starts")
    void validate_rejectsInvalidRange(int start, int end) {
        // Given
        PackageManifest manifest = manifestOf(List.of(doc("bad", start, end)));

        // When / Then
        assertThatThrownBy(() -> validator.validate(manifest))
                .isInstanceOf(ManifestException.class)
                .hasMessage("Invalid page range for bad");
    }

    @ParameterizedTest(name = "[{index}] {0}-{1} overlaps {2}-{3}")
    @CsvSource({"1,5,5,9", "1,10,3,4", "1,5,1,5", "4,9,1,4"})
    @DisplayName("validate: rejects overlapping ranges, including ranges that share a single page")
    void validate_rejectsOverlap(int s1, int e1, int s2, int e2) {
        // Given
        PackageManifest manifest = manifestOf(List.of(doc("a", s1, e1), doc("b", s2, e2)));

        // When / Then
        assertThatThrownBy(() -> validator.validate(manifest))
                .isInstanceOf(ManifestException.class)
                .hasMessageStartingWith("Overlapping document page ranges at ");
    }
}