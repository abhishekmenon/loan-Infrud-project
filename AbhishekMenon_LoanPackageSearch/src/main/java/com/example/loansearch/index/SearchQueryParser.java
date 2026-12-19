package com.example.loansearch.index;

import com.example.loansearch.exception.InvalidSearchQueryException;
import org.apache.lucene.analysis.Analyzer;
import org.apache.lucene.queryparser.classic.ParseException;
import org.apache.lucene.queryparser.classic.QueryParser;
import org.apache.lucene.search.Query;
import org.springframework.stereotype.Component;

/** Turns a user's search expression into a Lucene query. Bare terms are ANDed together. */
@Component
public class SearchQueryParser {

    private final Analyzer analyzer;

    public SearchQueryParser(Analyzer analyzer) {
        this.analyzer = analyzer;
    }

    public Query parse(String expression) {
        if (expression == null || expression.isBlank()) {
            throw new InvalidSearchQueryException("Search query must not be blank");
        }
        try {
            return newParser().parse(expression);
        } catch (ParseException e) {
            throw new InvalidSearchQueryException("Invalid search query: " + e.getMessage(), e);
        }
    }

    // QueryParser is not thread-safe, so every call gets its own instance.
    private QueryParser newParser() {
        var parser = new QueryParser(IndexFields.CONTENT, analyzer);
        parser.setDefaultOperator(QueryParser.Operator.AND);
        return parser;
    }
}