package com.example.loansearch.repository;

import org.springframework.stereotype.Repository;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.NoSuchFileException;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Optional;

/** All access to the package's files on disk (OCR text and PDF). Missing files are reported as empty results. */
@Repository
public class PackageFileRepository {

    private static final String PAGE_DELIMITER = "\f";

    /**
     * Splits the OCR file into pages. Page N of the PDF is element N-1, blank pages included, so page numbers are
     * never compacted. A final form feed terminates the last page rather than starting another one.
     */
    public Optional<List<String>> readOcrPages(Path ocrFile) {
        if (!Files.isRegularFile(ocrFile)) {
            return Optional.empty();
        }
        try {
            return Optional.of(splitIntoPages(Files.readString(ocrFile, StandardCharsets.UTF_8)));
        } catch (NoSuchFileException vanished) {
            return Optional.empty();
        } catch (IOException e) {
            throw new UncheckedIOException("Unable to read OCR file " + ocrFile.getFileName(), e);
        }
    }

    public Optional<FileVersion> versionOf(Path file) {
        if (!Files.isRegularFile(file)) {
            return Optional.empty();
        }
        try {
            return Optional.of(new FileVersion(Files.getLastModifiedTime(file).toMillis(), Files.size(file)));
        } catch (NoSuchFileException vanished) {
            return Optional.empty();
        } catch (IOException e) {
            throw new UncheckedIOException("Unable to stat " + file.getFileName(), e);
        }
    }

    public Optional<Path> findFile(Path file) {
        return Files.isRegularFile(file) ? Optional.of(file) : Optional.empty();
    }

    private static List<String> splitIntoPages(String content) {
        var pages = new ArrayList<>(Arrays.asList(content.split(PAGE_DELIMITER, -1)));
        if (pages.getLast().isBlank()) {
            pages.removeLast();
        }
        return List.copyOf(pages);
    }
}