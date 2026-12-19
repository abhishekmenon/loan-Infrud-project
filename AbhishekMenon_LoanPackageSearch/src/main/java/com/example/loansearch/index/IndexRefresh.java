package com.example.loansearch.index;

/** Outcome of making the index current: the resulting state and whether this call had to rebuild it. */
public record IndexRefresh(IndexState state, boolean rebuilt) {

    public static IndexRefresh unchanged(IndexState state) {
        return new IndexRefresh(state, false);
    }

    public static IndexRefresh rebuilt(IndexState state) {
        return new IndexRefresh(state, true);
    }

    /** Cold-search cost to report; a search served from an already-current index reports zero. */
    public long buildMillisForThisCall() {
        return rebuilt ? state.buildMillis() : 0;
    }
}