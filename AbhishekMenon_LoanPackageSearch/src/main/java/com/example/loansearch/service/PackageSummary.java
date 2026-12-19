package com.example.loansearch.service;

import com.example.loansearch.model.PackageManifest.DocumentEntry;

import java.util.List;

public record PackageSummary(String packageId, String loanNumber, String borrower, String lender,
                             int pageCount, List<DocumentEntry> documents) {
}