package com.example.loansearch.service;

/** Where the time went: indexBuildMs is non-zero only for the request that had to (re)build the index. */
public record SearchTimings(long indexBuildMs, long parseMs, long searchMs, long totalMs) {
}