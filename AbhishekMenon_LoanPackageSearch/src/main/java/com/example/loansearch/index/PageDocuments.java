package com.example.loansearch.index;

import com.example.loansearch.model.PackageManifest.DocumentEntry;
import org.apache.lucene.document.Document;
import org.apache.lucene.document.Field;
import org.apache.lucene.document.IntPoint;
import org.apache.lucene.document.StoredField;
import org.apache.lucene.document.StringField;
import org.apache.lucene.document.TextField;

/** Builds the Lucene document for one OCR page, tagged with the manifest document that owns it. */
public final class PageDocuments {

    static final String UNCLASSIFIED_ID = "unclassified";
    static final String UNCLASSIFIED_TITLE = "Unclassified pages";
    static final String UNCLASSIFIED_TYPE = "Other";
    static final String UNCLASSIFIED_VERSION = "unknown";

    private PageDocuments() {
    }

    public static Document classified(int pageNumber, String text, DocumentEntry owner) {
        return build(pageNumber, text, owner.id(), owner.title(), owner.type(), owner.version());
    }

    /** Pages outside every manifest range stay searchable rather than being silently dropped. */
    public static Document unclassified(int pageNumber, String text) {
        return build(pageNumber, text, UNCLASSIFIED_ID, UNCLASSIFIED_TITLE, UNCLASSIFIED_TYPE, UNCLASSIFIED_VERSION);
    }

    private static Document build(int pageNumber, String text, String id, String title, String type, String version) {
        var document = new Document();
        document.add(new StringField(IndexFields.PAGE, Integer.toString(pageNumber), Field.Store.YES));
        document.add(new IntPoint(IndexFields.PAGE_NUMBER, pageNumber));
        document.add(new TextField(IndexFields.CONTENT, text, Field.Store.YES));
        document.add(new StoredField(IndexFields.DOCUMENT_ID, id));
        document.add(new StoredField(IndexFields.DOCUMENT_TITLE, title));
        document.add(new StoredField(IndexFields.DOCUMENT_TYPE, type));
        document.add(new StoredField(IndexFields.VERSION, version));
        return document;
    }
}