package com.example.loansearch.service;

import com.example.loansearch.config.LoanSearchProperties;
import com.example.loansearch.exception.ManifestException;
import com.example.loansearch.model.PackageManifest;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.springframework.stereotype.Service;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.NoSuchFileException;
import java.nio.file.Path;
import java.nio.file.attribute.FileTime;
import java.util.concurrent.TimeUnit;

/** Serves the package manifest, transparently re-reading it whenever the file on disk changes. */
@Service
public class ManifestService {

    private static final long MISSING_STAMP = -1L;

    private final ObjectMapper mapper;
    private final ManifestValidator validator;
    private final Path manifestPath;
    private PackageManifest cached;
    private FileTime loadedAt;

    public ManifestService(LoanSearchProperties properties, ManifestValidator validator, ObjectMapper mapper) {
        this.manifestPath = properties.packageManifest().toAbsolutePath().normalize();
        this.validator = validator;
        this.mapper = mapper;
    }

    public synchronized PackageManifest get() {
        FileTime modified = lastModified();
        if (cached == null || !modified.equals(loadedAt)) {
            // Assigned only after validation succeeds, so an invalid edit is rejected on every request.
            cached = load();
            loadedAt = modified;
        }
        return cached;
    }

    /** Changes whenever the manifest is rewritten; lets other components detect stale derived data. */
    public long manifestStamp() {
        try {
            return Files.getLastModifiedTime(manifestPath).to(TimeUnit.NANOSECONDS) ^ Files.size(manifestPath);
        } catch (IOException e) {
            return MISSING_STAMP;
        }
    }

    /** Relative paths in the manifest are relative to the manifest's own directory. */
    public Path resolve(String value) {
        Path path = Path.of(value);
        return (path.isAbsolute() ? path : manifestPath.getParent().resolve(path)).normalize();
    }

    private FileTime lastModified() {
        try {
            return Files.getLastModifiedTime(manifestPath);
        } catch (NoSuchFileException e) {
            throw new ManifestException("Package manifest not found: " + manifestPath, e);
        } catch (IOException e) {
            throw new ManifestException("Unable to read package manifest: " + e.getMessage(), e);
        }
    }

    private PackageManifest load() {
        PackageManifest manifest = readJson();
        validator.validate(manifest);
        return manifest;
    }

    private PackageManifest readJson() {
        try {
            return mapper.readValue(manifestPath.toFile(), PackageManifest.class);
        } catch (IOException e) {
            throw new ManifestException("Unable to load package.json: " + e.getMessage(), e);
        }
    }
}