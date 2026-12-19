package com.example.loansearch.config;

import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.boot.context.properties.bind.DefaultValue;

import java.nio.file.Path;

/** Externalised settings, bound from {@code loan.*} (for example {@code loan.package-manifest}). */
@ConfigurationProperties(prefix = "loan")
public record LoanSearchProperties(@DefaultValue("./package.json") Path packageManifest) {
}