package com.example.loansearch.index;

import com.example.loansearch.exception.InvalidSearchQueryException;
import org.apache.lucene.analysis.standard.StandardAnalyzer;
import org.apache.lucene.queryparser.classic.ParseException;
import org.apache.lucene.search.BooleanClause.Occur;
import org.apache.lucene.search.BooleanQuery;
import org.apache.lucene.search.PhraseQuery;
import org.apache.lucene.search.PrefixQuery;
import org.apache.lucene.search.TermQuery;
import org.apache.lucene.search.WildcardQuery;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.NullSource;
import org.junit.jupiter.params.provider.ValueSource;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/** The parser's only dependency is the (stateless) analyzer, so the real one is used rather than a mock. */
class SearchQueryParserTest {

    private SearchQueryParser parser;

    @BeforeEach
    void setUp() {
        parser = new SearchQueryParser(new StandardAnalyzer());
    }

    @Test
    @DisplayName("parse: a quoted expression becomes a phrase query")
    void parse_quotedPhrase() {
        assertThat(parser.parse("\"cash to close\"")).isInstanceOf(PhraseQuery.class);
    }

    @Test
    @DisplayName("parse: a trailing-only wildcard becomes a PrefixQuery and a mid-term wildcard a WildcardQuery")
    void parse_wildcards() {
        assertThat(parser.parse("sign*")).isInstanceOf(PrefixQuery.class);
        assertThat(parser.parse("si*n")).isInstanceOf(WildcardQuery.class);
    }

    @Test
    @DisplayName("parse: AND, OR and NOT build boolean queries")
    void parse_booleanOperators() {
        assertThat(parser.parse("escrow AND annual")).isInstanceOf(BooleanQuery.class);
        assertThat(parser.parse("appraisal OR valuation")).isInstanceOf(BooleanQuery.class);
        assertThat(parser.parse("escrow NOT annual")).isInstanceOf(BooleanQuery.class);
    }

    @Test
    @DisplayName("parse: bare terms are combined with AND, so every term is required")
    void parse_bareTermsAreAnded() {
        // When
        var query = (BooleanQuery) parser.parse("cash close");

        // Then
        assertThat(query.clauses()).hasSize(2)
                .allSatisfy(clause -> assertThat(clause.getOccur()).isEqualTo(Occur.MUST));
    }

    @Test
    @DisplayName("parse: a single term is a plain term query on the content field")
    void parse_singleTerm() {
        // When
        var query = parser.parse("Escrow");

        // Then
        assertThat(query).isInstanceOf(TermQuery.class);
        assertThat(((TermQuery) query).getTerm().field()).isEqualTo(IndexFields.CONTENT);
        assertThat(((TermQuery) query).getTerm().text()).isEqualTo("escrow");
    }

    @ParameterizedTest(name = "[{index}] \"{0}\" is rejected as blank")
    @NullSource
    @ValueSource(strings = {"", " ", "\t\n"})
    @DisplayName("parse: rejects a null or blank expression")
    void parse_rejectsBlank(String expression) {
        assertThatThrownBy(() -> parser.parse(expression))
                .isInstanceOf(InvalidSearchQueryException.class)
                .hasMessage("Search query must not be blank");
    }

    @ParameterizedTest(name = "[{index}] \"{0}\" is rejected as malformed")
    @ValueSource(strings = {"escrow AND", "(unbalanced", "\"unterminated phrase", "field:[a TO"})
    @DisplayName("parse: wraps a syntax error in an InvalidSearchQueryException that keeps the cause")
    void parse_rejectsMalformed(String expression) {
        assertThatThrownBy(() -> parser.parse(expression))
                .isInstanceOf(InvalidSearchQueryException.class)
                .hasMessageStartingWith("Invalid search query:")
                .hasCauseInstanceOf(ParseException.class);
    }
}