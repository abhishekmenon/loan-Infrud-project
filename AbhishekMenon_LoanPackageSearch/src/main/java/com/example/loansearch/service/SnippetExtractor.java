package com.example.loansearch.service;

import org.springframework.stereotype.Component;

import java.util.Arrays;
import java.util.Locale;
import java.util.Set;
import java.util.regex.Pattern;
import java.util.stream.Stream;

/** Cuts a short excerpt of a page around the first search term that occurs in it. */
@Component
public class SnippetExtractor {

    private static final int SNIPPET_LENGTH = 220;
    private static final int LEAD_CHARACTERS = 90;
    private static final String ELLIPSIS = "…";
    private static final Pattern WHITESPACE = Pattern.compile("\\s+");
    private static final Pattern QUERY_SYNTAX = Pattern.compile("[+\\-!(){}\\[\\]^\"~*?:\\\\]");
    private static final Set<String> BOOLEAN_OPERATORS = Set.of("AND", "OR", "NOT");

    public String extract(String pageText, String query) {
        String text = WHITESPACE.matcher(pageText).replaceAll(" ").trim();
        int start = Math.max(0, positionOfFirstTerm(text, query) - LEAD_CHARACTERS);
        int end = Math.min(text.length(), start + SNIPPET_LENGTH);
        return (start > 0 ? ELLIPSIS : "") + text.substring(start, end) + (end < text.length() ? ELLIPSIS : "");
    }

    private static int positionOfFirstTerm(String text, String query) {
        String lowerCaseText = text.toLowerCase(Locale.ROOT);
        return termsOf(query)
                .mapToInt(lowerCaseText::indexOf)
                .filter(position -> position >= 0)
                .findFirst()
                .orElse(0);
    }

    private static Stream<String> termsOf(String query) {
        String withoutSyntax = QUERY_SYNTAX.matcher(query).replaceAll(" ");
        return Arrays.stream(WHITESPACE.split(withoutSyntax.trim()))
                .filter(term -> !term.isEmpty() && !BOOLEAN_OPERATORS.contains(term))
                .map(term -> term.toLowerCase(Locale.ROOT));
    }
}