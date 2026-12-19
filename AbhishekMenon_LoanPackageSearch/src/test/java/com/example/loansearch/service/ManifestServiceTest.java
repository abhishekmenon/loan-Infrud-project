package com.example.loansearch.service;

import com.example.loansearch.config.LoanSearchProperties;
import com.example.loansearch.exception.ManifestException;
import com.example.loansearch.model.PackageManifest;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.junit.jupiter.api.io.TempDir;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

import java.nio.file.Files;
import java.nio.file.NoSuchFileException;
import java.nio.file.Path;
import java.nio.file.attribute.FileTime;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.doNothing;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;

@ExtendWith(MockitoExtension.class)
class ManifestServiceTest {

    @Mock private ManifestValidator validator;
    @TempDir private Path tmp;

    private Path manifestFile;
    private ManifestService service;
    private long clock = System.currentTimeMillis();

    private static final String VALID_JSON = """
            {"packageId":"pkg-1","loanNumber":"LN-42","borrower":"Jane","lender":"ABC",
             "ocrFile":"data/OCR.txt","pdfFile":"data/loan.pdf",
             "documents":[{"id":"a","title":"A","type":"T","startPage":1,"endPage":5,"version":"1.0","status":"Current"}]}
            """;

    @BeforeEach
    void setUp() {
        manifestFile = tmp.resolve("package.json");
        // Built by hand because the properties record is a final value object that @InjectMocks cannot supply.
        service = new ManifestService(new LoanSearchProperties(manifestFile), validator, new ObjectMapper());
    }

    /** Rewrites the manifest with a distinct modification time, since quick rewrites can share an mtime. */
    private void write(String content) throws Exception {
        Files.writeString(manifestFile, content);
        Files.setLastModifiedTime(manifestFile, FileTime.fromMillis(clock += 5_000));
    }

    // ---------------------------------------------------------------- get

    @Test
    @DisplayName("get: parses the manifest, validates it and returns it")
    void get_parsesAndValidates() throws Exception {
        // Given
        write(VALID_JSON);

        // When
        PackageManifest manifest = service.get();

        // Then
        assertThat(manifest.packageId()).isEqualTo("pkg-1");
        assertThat(manifest.loanNumber()).isEqualTo("LN-42");
        assertThat(manifest.ocrFile()).isEqualTo("data/OCR.txt");
        assertThat(manifest.documents()).singleElement().satisfies(document -> {
            assertThat(document.id()).isEqualTo("a");
            assertThat(document.startPage()).isEqualTo(1);
            assertThat(document.endPage()).isEqualTo(5);
        });
        verify(validator).validate(manifest);
    }

    @Test
    @DisplayName("get: serves the cached manifest without re-reading or re-validating while the file is unchanged")
    void get_cachesWhileUnchanged() throws Exception {
        // Given
        write(VALID_JSON);
        PackageManifest first = service.get();

        // When
        PackageManifest second = service.get();

        // Then
        assertThat(second).isSameAs(first);
        verify(validator, times(1)).validate(any());
    }

    @Test
    @DisplayName("get: reloads and re-validates when the file is modified")
    void get_reloadsWhenModified() throws Exception {
        // Given
        write(VALID_JSON);
        PackageManifest before = service.get();

        // When
        write(VALID_JSON.replace("pkg-1", "pkg-2"));
        PackageManifest after = service.get();

        // Then
        assertThat(before.packageId()).isEqualTo("pkg-1");
        assertThat(after.packageId()).isEqualTo("pkg-2");
        verify(validator, times(2)).validate(any());
    }

    @Test
    @DisplayName("get: fails with 'Package manifest not found' when the file does not exist")
    void get_failsWhenFileMissing() {
        // Given - no file written

        // When / Then
        assertThatThrownBy(() -> service.get())
                .isInstanceOf(ManifestException.class)
                .hasMessageStartingWith("Package manifest not found: ")
                .hasCauseInstanceOf(NoSuchFileException.class);
        verifyNoInteractions(validator);
    }

    @Test
    @DisplayName("get: fails with 'Unable to load package.json' for malformed JSON and skips validation")
    void get_failsForMalformedJson() throws Exception {
        // Given
        write("{ this is not json");

        // When / Then
        assertThatThrownBy(() -> service.get())
                .isInstanceOf(ManifestException.class)
                .hasMessageStartingWith("Unable to load package.json:");
        verifyNoInteractions(validator);
    }

    @Test
    @DisplayName("get: propagates a validation failure and re-validates on every call instead of caching the invalid manifest")
    void get_neverCachesAnInvalidManifest() throws Exception {
        // Given
        write(VALID_JSON);
        doThrow(new ManifestException("Overlapping document page ranges at b")).when(validator).validate(any());

        // When / Then
        assertThatThrownBy(() -> service.get()).isInstanceOf(ManifestException.class)
                .hasMessage("Overlapping document page ranges at b");
        assertThatThrownBy(() -> service.get()).isInstanceOf(ManifestException.class);
        verify(validator, times(2)).validate(any());
    }

    @Test
    @DisplayName("get: rejects an invalid edit made after a valid load, then recovers once the file is fixed")
    void get_rejectsInvalidEditAfterValidLoadAndRecovers() throws Exception {
        // Given - a valid manifest is loaded and cached
        write(VALID_JSON);
        service.get();

        // When - an edit breaks the manifest
        write(VALID_JSON.replace("pkg-1", "broken"));
        doThrow(new ManifestException("Invalid page range for a")).when(validator).validate(any());

        // Then - every request is rejected rather than served from the stale cache
        assertThatThrownBy(() -> service.get()).isInstanceOf(ManifestException.class);
        assertThatThrownBy(() -> service.get()).isInstanceOf(ManifestException.class);

        // When - the file is fixed
        write(VALID_JSON.replace("pkg-1", "fixed"));
        doNothing().when(validator).validate(any());

        // Then
        assertThat(service.get().packageId()).isEqualTo("fixed");
    }

    // ---------------------------------------------------------------- resolve

    @Test
    @DisplayName("resolve: resolves a relative path against the manifest's directory")void resolve_relativePath() {
        assertThat(service.resolve("data/OCR.txt"))
                .isEqualTo(tmp.toAbsolutePath().normalize().resolve("data/OCR.txt"));
    }

    @Test
    @DisplayName("resolve: returns an absolute path unchanged")
    void resolve_absolutePath() {
        // Given
        Path absolute = tmp.resolve("elsewhere/OCR.txt").toAbsolutePath();

        // When / Then
        assertThat(service.resolve(absolute.toString())).isEqualTo(absolute);
    }

    @Test
    @DisplayName("resolve: normalizes '..' segments")
    void resolve_normalizesParentSegments() {
        assertThat(service.resolve("data/../OCR.txt")).isEqualTo(tmp.toAbsolutePath().normalize().resolve("OCR.txt"));
    }

    // ---------------------------------------------------------------- manifestStamp

    @Test
    @DisplayName("manifestStamp: changes when the manifest is rewritten")
    void manifestStamp_changesWhenRewritten() throws Exception {
        // Given
        write(VALID_JSON);
        long before = service.manifestStamp();

        // When
        write(VALID_JSON + " ");
        long after = service.manifestStamp();

        // Then
        assertThat(after).isNotEqualTo(before);
    }

    @Test
    @DisplayName("manifestStamp: is -1 when the manifest file does not exist")
    void manifestStamp_missingFile() {
        assertThat(service.manifestStamp()).isEqualTo(-1L);
    }
}