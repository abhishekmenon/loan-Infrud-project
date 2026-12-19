package com.example.loansearch.api;

import com.example.loansearch.api.dto.IndexStatusResponse;
import com.example.loansearch.api.dto.PackageResponse;
import com.example.loansearch.api.dto.PageResponse;
import com.example.loansearch.api.dto.SearchRequest;
import com.example.loansearch.api.dto.SearchResponse;
import com.example.loansearch.service.PackageService;
import com.example.loansearch.service.SearchService;
import jakarta.validation.Valid;
import org.springframework.core.io.FileSystemResource;
import org.springframework.core.io.Resource;
import org.springframework.http.ContentDisposition;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/** HTTP surface only: routing, request validation and mapping to response DTOs. */
@RestController
@RequestMapping("/api")
public class PackageController {

    private static final String PDF_FILENAME = "loan-package.pdf";

    private final PackageService packages;
    private final SearchService search;

    public PackageController(PackageService packages, SearchService search) {
        this.packages = packages;
        this.search = search;
    }

    @GetMapping("/package")
    public PackageResponse packageInfo() {
        return PackageResponse.from(packages.summary());
    }

    @GetMapping("/search")
    public SearchResponse search(@Valid SearchRequest request) {
        return SearchResponse.from(search.search(request.q(), request.page(), request.size()));
    }

    @GetMapping("/page/{page}")
    public PageResponse page(@PathVariable int page) {
        return PageResponse.from(packages.page(page));
    }

    @GetMapping("/status")
    public IndexStatusResponse status() {
        return IndexStatusResponse.from(search.status());
    }

    @GetMapping("/package/pdf")
    public ResponseEntity<Resource> pdf() {
        return ResponseEntity.ok()
                .contentType(MediaType.APPLICATION_PDF)
                .header(HttpHeaders.CONTENT_DISPOSITION, ContentDisposition.inline().filename(PDF_FILENAME).build().toString())
                .body(new FileSystemResource(packages.pdf()));
    }
}