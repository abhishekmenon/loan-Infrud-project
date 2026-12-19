package com.example.loansearch.repository;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;

import java.io.UncheckedIOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.attribute.FileTime;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/** The repository's only collaborator is the file system, so real temporary files are the faithful test double. */
class PackageFileRepositoryTest {

    @TempDir private Path tmp;
    private PackageFileRepository repository;

    @BeforeEach
    void setUp() {
        repository = new PackageFileRepository();
    }

    private Path write(String name, String content) throws Exception {
        return Files.writeString(tmp.resolve(name), content);
    }

    // ---------------------------------------------------------------- readOcrPages

    @ParameterizedTest(name = "[{index}] {1} pages")
    @CsvSource(delimiter = '|', value = {
            "'a\fb\fc\f'    | 3",   // final form feed terminates the last page, it does not start another
            "'a\fb\fc'      | 3",   // no final form feed
            "'a\f\fc\f'     | 3",   // blank pages keep their position
            "'only\f'       | 1",
            "''             | 0",   // empty file has no pages
            "'a\f \f'       | 2"    // a whitespace-only page before the final delimiter is still a (blank) page
    })
    @DisplayName("readOcrPages: counts page positions without counting the trailing delimiter")
    void readOcrPages_countsPagePositions(String content, int expectedPages) throws Exception {
        // Given
        Path OCR = write("OCR.txt", content);

        // When
        var pages = repository.readOcrPages(OCR);

        // Then
        assertThat(pages).isPresent();
        assertThat(pages.get()).hasSize(expectedPages);
    }

    @Test
    @DisplayName("readOcrPages: keeps page order, blank pages and UTF-8 text intact")
    void readOcrPages_preservesOrderBlanksAndUtf8() throws Exception {
        // Given
        Path OCR = write("OCR.txt", "first — page\f\fthird é\f");

        // When
        List<String> pages = repository.readOcrPages(OCR).orElseThrow();

        // Then
        assertThat(pages).containsExactly("first — page", "", "third é");
    }

    @Test
    @DisplayName("readOcrPages: returns an immutable list")
    void readOcrPages_returnsImmutableList() throws Exception {
        // Given
        List<String> pages = repository.readOcrPages(write("OCR.txt", "a\f")).orElseThrow();

        // When / Then
        assertThatThrownBy(() -> pages.add("x")).isInstanceOf(UnsupportedOperationException.class);
    }

    @Test
    @DisplayName("readOcrPages: returns empty when the file does not exist")
    void readOcrPages_emptyWhenMissing() {
        // When / Then
        assertThat(repository.readOcrPages(tmp.resolve("absent.txt"))).isEmpty();
    }

    @Test
    @DisplayName("readOcrPages: returns empty when the path is a directory")
    void readOcrPages_emptyForDirectory() {
        // When / Then
        assertThat(repository.readOcrPages(tmp)).isEmpty();
    }

    @Test
    @DisplayName("readOcrPages: reports undecodable content as an UncheckedIOException naming the file")
    void readOcrPages_failsForInvalidUtf8() throws Exception {
        // Given
        Path OCR = tmp.resolve("bad.txt");
        Files.write(OCR, new byte[] {(byte) 0xC3, 0x28});

        // When / Then
        assertThatThrownBy(() -> repository.readOcrPages(OCR))
                .isInstanceOf(UncheckedIOException.class)
                .hasMessageContaining("bad.txt");
    }

    // ---------------------------------------------------------------- versionOf

    @Test
    @DisplayName("versionOf: reports the modification time and size of an existing file")
    void versionOf_reportsModifiedTimeAndSize() throws Exception {
        // Given
        Path file = write("OCR.txt", "12345");
        Files.setLastModifiedTime(file, FileTime.fromMillis(1_700_000_000_000L));

        // When
        var version = repository.versionOf(file);

        // Then
        assertThat(version).contains(new FileVersion(1_700_000_000_000L, 5));
    }

    @Test
    @DisplayName("versionOf: differs after the file is rewritten")
    void versionOf_changesWhenFileRewritten() throws Exception {
        // Given
        Path file = write("OCR.txt", "one");
        FileVersion before = repository.versionOf(file).orElseThrow();

        // When
        Files.writeString(file, "longer content");
        Files.setLastModifiedTime(file, FileTime.fromMillis(before.modifiedMillis() + 5_000));

        // Then
        assertThat(repository.versionOf(file)).isPresent().get().isNotEqualTo(before);
    }

    @Test
    @DisplayName("versionOf: returns empty for a missing file and for a directory")
    void versionOf_emptyForMissingFileAndDirectory() {
        // When / Then
        assertThat(repository.versionOf(tmp.resolve("absent.txt"))).isEmpty();
        assertThat(repository.versionOf(tmp)).isEmpty();
    }

    // ---------------------------------------------------------------- findFile

    @Test
    @DisplayName("findFile: returns the path of an existing regular file")
    void findFile_existingFile() throws Exception {
        // Given
        Path pdf = write("loan.pdf", "%PDF");

        // When / Then
        assertThat(repository.findFile(pdf)).contains(pdf);
    }

    @Test
    @DisplayName("findFile: returns empty for a missing file and for a directory")
    void findFile_emptyForMissingFileAndDirectory() {
        // When / Then
        assertThat(repository.findFile(tmp.resolve("absent.pdf"))).isEmpty();
        assertThat(repository.findFile(tmp)).isEmpty();
    }
}