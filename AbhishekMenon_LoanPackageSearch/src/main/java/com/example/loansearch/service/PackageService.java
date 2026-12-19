package com.example.loansearch.service;

import com.example.loansearch.exception.InvalidRequestException;
import com.example.loansearch.exception.ResourceNotFoundException;
import com.example.loansearch.model.PackageManifest;
import com.example.loansearch.repository.PackageFileRepository;
import org.springframework.stereotype.Service;

import java.nio.file.Path;
import java.util.List;
import java.util.Optional;

/** Business logic for browsing the loan package: its summary, individual OCR pages, and the original PDF. */
@Service
public class PackageService {

    private static final int FIRST_PAGE = 1;

    private final ManifestService manifests;
    private final PackageFileRepository files;

    public PackageService(ManifestService manifests, PackageFileRepository files) {
        this.manifests = manifests;
        this.files = files;
    }

    public PackageSummary summary() {
        PackageManifest manifest = manifests.get();
        // The OCR file is the source of truth for the page count; the manifest only fills in when it is missing.
        int pageCount = pagesOf(manifest).map(List::size).orElseGet(manifest::lastPage);
        return new PackageSummary(manifest.packageId(), manifest.loanNumber(), manifest.borrower(),
                manifest.lender(), pageCount, manifest.documents());
    }

    public PageContent page(int pageNumber) {
        if (pageNumber < FIRST_PAGE) {
            throw new InvalidRequestException("page must be >= " + FIRST_PAGE);
        }
        return pagesOf(manifests.get())
                .filter(pages -> pageNumber <= pages.size())
                .map(pages -> pages.get(pageNumber - 1))
                .filter(text -> !text.isBlank())
                .map(text -> new PageContent(pageNumber, text))
                .orElseGet(() -> PageContent.unavailable(pageNumber));
    }

    public Path pdf() {
        Path pdf = manifests.resolve(manifests.get().pdfFile());
        return files.findFile(pdf)
                .orElseThrow(() -> new ResourceNotFoundException("The original PDF is not available"));
    }

    private Optional<List<String>> pagesOf(PackageManifest manifest) {
        return files.readOcrPages(manifests.resolve(manifest.ocrFile()));
    }
}