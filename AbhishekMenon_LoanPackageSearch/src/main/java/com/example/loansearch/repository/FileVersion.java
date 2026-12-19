package com.example.loansearch.repository;

/** Cheap fingerprint of a file's content: if either value changes, the file has been edited. */
public record FileVersion(long modifiedMillis, long sizeBytes) {
}