package com.example.loansearch.service;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;

import static org.assertj.core.api.Assertions.assertThat;

class SnippetExtractorTest {

    private final SnippetExtractor extractor = new SnippetExtractor();

    private static final String ELLIPSIS = "…";

    @Test
    @DisplayName("extract: returns short text unchanged apart from whitespace normalisation")
    void extract_shortTextIsReturnedWhole() {
        // Given
        String text = "Escrow   account\n\nterms apply.";

        // When
        String snippet = extractor.extract(text, "escrow");

        // Then
        assertThat(snippet).isEqualTo("Escrow account terms apply.");
    }

    @Test
    @DisplayName("extract: centres a window on the first matching term and marks both truncated ends")
    void extract_windowAroundTermWithEllipses() {
        // Given
        String text = "x".repeat(300) + " escrow " + "y".repeat(300);

        // When
        String snippet = extractor.extract(text, "escrow");

        // Then
        assertThat(snippet).startsWith(ELLIPSIS).endsWith(ELLIPSIS).contains("escrow");
        assertThat(snippet).hasSize(220 + 2 * ELLIPSIS.length());
    }

    @Test
    @DisplayName("extract: omits the leading ellipsis when the term is near the start")
    void extract_noLeadingEllipsisNearStart() {
        // Given
        String text = "escrow " + "y".repeat(400);

        // When
        String snippet = extractor.extract(text, "escrow");

        // Then
        assertThat(snippet).startsWith("escrow").endsWith(ELLIPSIS);
    }

    @Test
    @DisplayName("extract: omits the trailing ellipsis when the window reaches the end of the text")
    void extract_noTrailingEllipsisAtEnd() {
        // Given
        String text = "x".repeat(300) + " escrow";

        // When
        String snippet = extractor.extract(text, "escrow");

        // Then
        assertThat(snippet).startsWith(ELLIPSIS).endsWith("escrow");
    }

    @ParameterizedTest(name = "[{index}] query [{0}] finds the term in the text")
    @CsvSource(delimiter = '|', value = {
            "ESCROW                    ",   // case-insensitive
            "\"annual escrow\"         ",   // quoted phrase: the quotes must not hide the term
            "escrow AND annual         ",   // operators are not terms
            "NOT annual OR escrow      ",   // leading operators are skipped
            "(escrow)                  ",   // grouping characters are stripped
            "escr*                     "    // wildcard characters are stripped
    })
    @DisplayName("extract: ignores query syntax and boolean operators when locating the term")
    void extract_ignoresQuerySyntax(String query) {
        // Given
        String text = "p".repeat(300) + " the escrow account " + "q".repeat(300);

        // When
        String snippet = extractor.extract(text, query.strip());

        // Then
        assertThat(snippet).contains("escrow account").startsWith(ELLIPSIS);
    }

    @ParameterizedTest(name = "[{index}] query [{0}] falls back to the start of the text")
    @CsvSource(delimiter = '|', value = {"zzzz", "AND OR NOT", "\"\"", "'   '"})
    @DisplayName("extract: falls back to the start of the page when no term occurs in it")
    void extract_fallsBackToStartOfText(String query) {
        // Given
        String text = "Beginning of the page. " + "filler ".repeat(100);

        // When
        String snippet = extractor.extract(text, query);

        // Then
        assertThat(snippet).startsWith("Beginning of the page.").endsWith(ELLIPSIS);
    }

    @Test
    @DisplayName("extract: returns an empty snippet for empty page text")
    void extract_emptyText() {
        assertThat(extractor.extract("", "escrow")).isEmpty();
    }
}