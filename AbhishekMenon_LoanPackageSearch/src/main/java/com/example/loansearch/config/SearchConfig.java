package com.example.loansearch.config;

import org.apache.lucene.analysis.Analyzer;
import org.apache.lucene.analysis.standard.StandardAnalyzer;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

@Configuration
public class SearchConfig {

    /** Indexing and query parsing must tokenise identically, so both share this one (thread-safe) analyzer. */
    @Bean
    public Analyzer searchAnalyzer() {
        return new StandardAnalyzer();
    }
}