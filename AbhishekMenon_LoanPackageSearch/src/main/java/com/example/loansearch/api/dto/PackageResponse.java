package com.example.loansearch.api.dto;

import com.example.loansearch.service.PackageSummary;

import java.util.List;

public record PackageResponse(String packageId, String loanNumber, String borrower, String lender,
                              int pageCount, List<DocumentResponse> documents) {

    public static PackageResponse from(PackageSummary summary) {
        return new PackageResponse(summary.packageId(), summary.loanNumber(), summary.borrower(), summary.lender(),
                summary.pageCount(), summary.documents().stream().map(DocumentResponse::from).toList());
    }
}