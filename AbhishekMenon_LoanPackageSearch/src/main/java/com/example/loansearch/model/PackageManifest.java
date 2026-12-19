package com.example.loansearch.model;

import java.util.List;
import java.util.Optional;

public record PackageManifest(String packageId, String loanNumber, String borrower, String lender,
                              String ocrFile, String pdfFile, List<DocumentEntry> documents) {

    public Optional<DocumentEntry> documentForPage(int page) {
        return documents.stream().filter(document -> document.containsPage(page)).findFirst();
    }

    /** The highest page any document claims; used when the OCR file is unavailable to size the package. */
    public int lastPage() {
        return documents.stream().mapToInt(DocumentEntry::endPage).max().orElse(0);
    }

    public record DocumentEntry(String id, String title, String type, int startPage, int endPage,
                                String version, String status) {

        public boolean containsPage(int page) {
            return page >= startPage && page <= endPage;
        }
    }
}