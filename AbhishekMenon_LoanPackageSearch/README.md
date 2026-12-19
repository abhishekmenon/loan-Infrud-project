# Loan Package Text Search

A Spring Boot + Apache Lucene application for searching a loan package at page granularity. The browser UI shows a document tree, ranked matches, snippets, timings, and an OCR page viewer. The PDF endpoint is available when the original PDF is placed in the configured location.

## Run it

Requires Java 21 and Maven 3.9+.

Maven uses `JAVA_HOME`, which can differ from the `java` executable on `PATH`. In PowerShell, if `java` on `PATH` is Java 21, point `JAVA_HOME` to that JDK for the current terminal and confirm Maven picked it up:

```powershell
$env:JAVA_HOME = Split-Path (Split-Path (Get-Command java).Source -Parent) -Parent
$env:Path = "$env:JAVA_HOME\bin;$env:Path"
mvn -version
mvn spring-boot:run
```

If `java -version` does not report Java 21, set `$env:JAVA_HOME` to your Java 21 installation directory instead.

Open [http://localhost:8080](http://localhost:8080). The included OCR file is `data/package_seed20260911_layout ().txt`. The assignment PDF is not included in this source archive; if you have it, copy it to `data/loan-package.pdf` to enable `/api/package/pdf`. The UI remains usable with OCR page text when the PDF is absent.

## Design

- **Search unit:** one Lucene document per non-empty OCR page. This makes page-level ranking and exact navigation straightforward and bounds the number of indexed documents to the number of non-empty pages in the package.
- **Search engine:** Apache Lucene 9.12 with `StandardAnalyzer` and BM25 ranking. QueryParser supports multi-term queries, quoted phrases, `AND` / `OR` / `NOT`, and trailing wildcards such as `sign*`. Unqualified multi-word terms default to `AND`.
- **Result model:** every hit carries the page number, document ID/title/type/version, relevance score, and a short text excerpt. Results are sorted by Lucene score. The excerpt is cut around the first search term that occurs in the page (`SnippetExtractor`); the UI highlights the terms.
- **Page viewer:** fetches the original OCR text for the selected page, preserving its page boundary. It marks query terms in the OCR text. Blank and out-of-range pages are reported as `available: false` with empty text. When the PDF is present, it is also served inline at `/api/package/pdf` for a PDF-capable client.
- **Package model:** `package.json` is the runtime package manifest, not a Node package manifest. It models a package with documents, each carrying version metadata and a page range. Document metadata is deliberately external to code.
- **Hot reload:** the manifest is re-read when its modification time changes. The next API request rebuilds the Lucene index if either the OCR file or manifest changes, so edited document ranges and labels are reflected without restarting the process.
- **Missing OCR:** if the OCR file is absent, search reports `OCR_MISSING` and returns an empty result set rather than failing application startup. Blank OCR pages are skipped; page numbering is never compacted, so later hits retain their original PDF page number.
- **Observability:** `/api/search` returns `indexBuildMs`, `parseMs`, `searchMs`, and `totalMs`. `/api/status` reports index state, indexed page count, last build duration, and the index memory bound.

## Architecture

Strict layering, constructor injection only, immutable records for every value that crosses a layer boundary:

| Package | Responsibility |
|---|---|
| `api` | `PackageController` (routing, `@Valid` request binding, mapping to DTOs only) and `ApiExceptionHandler` (every failure becomes an RFC 7807 `ProblemDetail`). |
| `api.dto` | Request/response records: `SearchRequest` (validated, with default paging), `SearchResponse`, `PackageResponse`, `PageResponse`, `IndexStatusResponse`. |
| `service` | Business logic: `PackageService` (summary, pages, PDF), `SearchService` (query, rank, page, time), `ManifestService` + `ManifestValidator` (hot-reloaded, validated manifest), `SnippetExtractor`. |
| `index` | The Lucene boundary: `SearchIndexManager` (in-memory index, staleness detection, read/write locking), `SearchQueryParser`, `PageDocuments`, `IndexFields`, and the `IndexState`/`IndexStatus`/`IndexRefresh` value types. |
| `repository` | `PackageFileRepository`: the only code that touches OCR/PDF files; missing files are returned as empty results. |
| `exception` | Sealed `LoanSearchException` hierarchy (`InvalidRequestException`, `InvalidSearchQueryException`, `ManifestException`, `ResourceNotFoundException`, `SearchIndexException`). |
| `config` | `LoanSearchProperties` (record bound from `loan.*`) and the shared `Analyzer` bean. |
| `model` | `PackageManifest` / `DocumentEntry` records. |

Notable decisions:

- **Sealed exceptions + exhaustive `switch`.** `ApiExceptionHandler` maps each exception subtype with a pattern-matching `switch` with no `default`, so a new exception type does not compile until its HTTP mapping is decided.
- **Server errors never leak internals.** 5xx responses are logged with their cause but only return a fixed title/detail (unexpected errors return a generic message).
- **Staleness is a value, not a hash.** The index remembers a `SourceStamp(ocrFileVersion, manifestStamp)` and compares it by equality, so there are no XOR collisions; a rebuild happens only when it differs.
- **Parallel reads, single rebuild.** Searches hold a read lock; a stale index is rebuilt under the write lock after a second staleness check, so concurrent callers trigger one rebuild (covered by a concurrency test).
- **An invalid manifest is never cached.** `ManifestService` validates before storing, so a bad edit is rejected on every request until it is fixed.

### Search request sequence

The diagram shows one search request end to end: the browser, the controller, the two services, the index manager and the file repository. The `alt` block is the "correctness under change" path — the index is rebuilt only when the OCR file or the manifest changed since the last build.

```mermaid
sequenceDiagram
    autonumber
    participant B as Browser (app.js)
    participant C as PackageController
    participant S as SearchService
    participant I as SearchIndexManager
    participant M as ManifestService
    participant F as PackageFileRepository

    B->>C: GET /api/search?q=...&page=0&size=20
    C->>C: @Valid SearchRequest (q, page, size)
    C->>S: search(q, page, size)

    S->>I: refresh()
    I->>M: get()  (re-reads package.json if its mtime changed)
    I->>F: versionOf(ocrFile)
    alt OCR file missing
        I-->>S: IndexState.OCR_MISSING
        S-->>C: empty result, status OCR_MISSING
    else index is current (stamp unchanged)
        I-->>S: IndexRefresh.unchanged (indexBuildMs = 0)
    else index is stale (OCR or manifest changed)
        I->>F: readOcrPages(ocrFile)
        I->>I: rebuild Lucene index (CREATE), swap reader
        I-->>S: IndexRefresh.rebuilt (indexBuildMs > 0)
    end

    S->>S: parse query (SearchQueryParser, default AND)
    S->>I: read(searcher -> count + search + page slice)
    I-->>S: ranked hits (page, document, score)
    S->>S: build snippet per hit (SnippetExtractor)
    S-->>C: SearchResult (hits + timings)
    C-->>B: SearchResponse (JSON)
```

The same path serves the other endpoints: `/api/package` and `/api/page/{n}` go through `PackageService` (which also uses `ManifestService` and `PackageFileRepository`), and `/api/status` reads `SearchIndexManager.state()` without touching any file.

## Sample package assumptions

The supplied OCR is split by form-feed. It has 560 page positions (pages 1–560) plus a trailing form-feed delimiter; the trailing empty split is not treated as a 561st page. **Only 280 of the 560 pages contain text; the other 280 are blank** (28 blank runs, the longest being pages 274–333). The manifest covers positions 1–560 without gaps or overlaps, so a range such as 89–333 spans many blank pages. Blank pages are not indexed and page numbers are never compacted, so a hit on page 361 is page 361 of the PDF.

The OCR sample itself indicates:

- Pages 1–18 contain two consecutive copies/versions of the Uniform Residential Loan Application (pages 1–9 and 10–18).
- Pages 19–26 contain the partial-payment policy, underwriting summary, and originator licensing disclosure.
- Pages 27–88 contain income/employment support and several borrower notices/disclosures.
- Pages 89–333 contain a long run of account statements. The OCR layout includes multiple statement starts and continuation pages; this implementation groups the run into one `Bank Statements and Statements of Account` document because account-level boundaries are not consistently represented in OCR text.
- Pages 334–357 contain brokerage quarterly transaction statements.
- Pages 358–560 contain privacy, escrow, credit, underwriting, flood, Loan Estimate, Closing Disclosure, appraisal, title, servicing, and electronic-consent material.

Document titles, types, versions, and statuses in `package.json` are best-effort classifications from OCR headings and visible form/version labels. In particular, repeated Loan Estimates and Closing Disclosures are grouped as multi-version documents rather than claiming a definitive legal supersession order. The page ranges are explicit and editable so a reviewer can refine them after inspecting the source PDF.

## Performance and memory

The index is built once on first search and reused for subsequent searches. A source or manifest modification triggers a rebuild. The in-memory Lucene directory stores at most one indexed document per non-empty OCR page (280 for this sample, out of 560 page positions), with the OCR page body stored for snippets and page navigation. A rebuild uses Lucene's `CREATE` mode and closes the previous reader after the replacement reader is opened; old segments can then be reclaimed. This is a package-scoped, single-process design, not a shared multi-instance index.

**Recorded service timings.** These are measurements from a prior run, not a guarantee; timings depend on hardware, JVM warm-up and system load. The packaged jar was run with `java -Xmx512m -jar target/loan-package-search-1.0.0.jar` on an Apple Silicon Mac with Java 21.0.10, indexing the supplied OCR (280 pages with text, 1.44 MB). Each run was a fresh JVM; the first request was a search for `"cash to close"` (19 hits). Numbers are the `timings` fields returned by `/api/search`, across three runs:

| | Run 1 | Run 2 | Run 3 |
|---|---|---|---|
| Application start (until `/api/status` responds) | 1.8 s | 1.8 s | 1.8 s |
| **Cold first search**: `indexBuildMs` | 341 ms | 386 ms | 386 ms |
| **Cold first search**: `totalMs` (index build + parse + search) | 401 ms | 443 ms | 443 ms |
| Warm search, `totalMs` median of 30 mixed queries | 3 ms | 3 ms | 3 ms |
| Warm search, `totalMs` p95 / max | 7 / 20 ms | 7 / 19 ms | 8 / 17 ms |
| Same query repeated, `totalMs` median | 1.5 ms | 1.5 ms | 1.0 ms |
| JVM resident memory after the run | 189 MB | 190 MB | 195 MB |

So the cold search is dominated by building the index (about 0.35–0.4 s, once per process or per source change), and every later search reports `indexBuildMs: 0` and is roughly 100× faster. The 30 warm queries mixed phrase, Boolean, `NOT`, wildcard and plain-term queries. These are single-machine measurements, not a benchmark; the first few warm requests are slower while the JVM warms up (hence the p95/max). Re-measure on the target hardware by restarting the app and comparing the first and second `/api/search` responses.

The included OCR file is 1,441,949 bytes and contains 560 page positions, of which 280 have text. The PDF is not included in this source archive, so its size is not verified here; the assignment materials describe it as approximately 144 MB.

The table above was measured before the service layer was split into the `index`/`repository` packages. Two fresh-JVM checks on the refactored code (Java 21.0.10, `"cash to close"` through the API and `escrow AND annual` through the UI) gave a cold `indexBuildMs` of 381 ms and 389 ms, in line with the table; the one warm request observed in the API check took 24 ms in total, which falls within the warm-up range the table's p95/max reflects.

## API

- `GET /api/package` — package metadata and document tree. `pageCount` is the number of page positions in the OCR file (falling back to the manifest's highest page if the OCR file is missing).
- `GET /api/search?q=...&page=0&size=20` — ranked page hits and timings. `q` is required; `page` is zero-based (>= 0); `size` is 1–100. Both paging parameters are optional.
- `GET /api/page/{page}` — OCR text for a one-based PDF page. `available` is `false`, with empty `text`, for blank pages and pages past the end.
- `GET /api/status` — `status` (`NOT_BUILT`, `READY`, `OCR_MISSING` or `ERROR`, with `detail` for the last two), `indexedPages`, `indexBuildMs`, `memoryBound`.
- `GET /api/package/pdf` — inline PDF when `pdfFile` exists, otherwise `404`.

**Errors** use RFC 7807 (`Content-Type: application/problem+json`):

```json
{ "type": "about:blank", "title": "Validation failed", "status": 400,
  "detail": "size must be between 1 and 100", "instance": "/api/search",
  "errors": [ { "field": "size", "message": "size must be between 1 and 100" } ] }
```

| Status | When | `title` |
|---|---|---|
| 400 | Missing/blank `q`, `page < 0`, `size` outside 1–100, non-numeric values | `Validation failed` |
| 400 | Malformed search expression (for example `escrow AND`) | `Invalid search query` |
| 400 | `page < 1` on `/api/page/{page}` | `Invalid request` |
| 404 | PDF not present | `Resource not found` |
| 405 / 404 | Unsupported method / unknown route | Spring MVC's own `ProblemDetail` |
| 503 | Manifest missing, unreadable or invalid; index cannot be built | `Package manifest unavailable` / `Search index unavailable` |
| 500 | Anything unexpected (details are logged, not returned) | `Internal server error` |

## Tests

`mvn test` runs 212 tests in 14 classes (JUnit 5, Mockito and AssertJ). There are three layers: unit tests, which start no Spring context (every class that has collaborators uses `@ExtendWith(MockitoExtension.class)`, `@Mock`/`@InjectMocks`, Given-When-Then comments and a `@DisplayName` per test); one integration test over real services; and one functional test that boots the whole application and drives it over real HTTP.

| Class | Tests | What it covers |
|---|---|---|
| `PackageControllerTest` | 8 | Mapping from service results to response DTOs, default paging, error propagation (services mocked). |
| `PackageControllerWebTest` | 27 | Standalone MockMvc (no Spring context, real `@Valid` binding): defaults, paging boundaries, every validation failure, `application/problem+json` bodies, 400/404/405/500/503 mappings, PDF streaming. |
| `ApiExceptionHandlerTest` | 8 | Status, title and safe detail for each exception type; field-level validation errors. |
| `PackageServiceTest` | 16 | Summary and page count (including the manifest fallback), page lookup edge cases, the page < 1 guard (`verifyNoInteractions`), PDF lookup. |
| `SearchServiceTest` | 18 | Hit mapping, ranking, pagination boundaries and overflow safety, timings, no-index result, error propagation. Index manager, parser and snippet extractor mocked; a tiny real Lucene index supplies the searcher. |
| `SearchIndexManagerTest` | 17 | Build, blank-page skipping, document tagging, no rebuild when current, rebuild on OCR or manifest change, `OCR_MISSING` and recovery, build/read failures and retry, and one rebuild under 8 concurrent callers. |
| `ManifestServiceTest` | 12 | Parsing, caching, reload on edit, never caching an invalid manifest, `resolve`, `manifestStamp` (validator mocked). |
| `ManifestValidatorTest` | 14 | Range boundaries, overlaps, missing documents. |
| `PackageFileRepositoryTest` | 16 | Page splitting rules, UTF-8, missing/undecodable files, file versions (real temp files). |
| `SearchQueryParserTest` | 13 | Phrase, wildcard (`sign*` becomes a `PrefixQuery`, `si*n` a `WildcardQuery`), Boolean, default-AND, blank and malformed input. |
| `SnippetExtractorTest` | 15 | Window placement, ellipses, query-syntax stripping, fallbacks. |
| `PackageManifestTest` | 14 | Page-to-document lookup and range helpers. |
| `SearchServiceIntegrationTest` | 10 | Real services on temp files: OCR and manifest edits take effect on the next search with no restart, missing OCR and recovery, repeated rejection of an invalid manifest. |
| **`LoanSearchFunctionalTest`** | 24 | **Functional.** `@SpringBootTest` on a random port, real HTTP, against a temporary copy of the real 560-page sample (so it can edit files "while running" without touching `data/`). Takes about 10–12 seconds on this environment; timings vary by machine. Organised by the assignment's requirements; see below. |

Classes with no collaborators to mock (the validator, repository, parser and model) are tested directly; `ManifestService` and `SearchIndexManager` are built by hand in `@BeforeEach` because a final properties record and a real `Analyzer` cannot be supplied by `@InjectMocks`.

**Functional tests, by requirement** (`LoanSearchFunctionalTest`, about 9 s):

| Assignment requirement | What is asserted over HTTP |
|---|---|
| Browse as a tree (type, versions, page counts) | 40 documents, each with type/version/status; ranges tile pages 1-560 with no gap or overlap; multi-version documents are labelled. |
| Multi-word, phrase, `AND`/`OR`/`NOT`, wildcard | `escrow annual` equals `escrow AND annual` (14 pages) in any word order; the 19 `"cash to close"` hits really contain the phrase (checked against each page's text); inclusion-exclusion holds for `OR`/`AND`/`NOT`; every `sign*` hit has a word starting with `sign`. |
| Ranked results with document, page and snippet | Scores never increase down the list; each hit's page lies inside its document's range; snippets contain the term; paging returns consecutive slices of one ranking. |
| Page viewer | Page text, blank pages and out-of-range pages; exactly 280 of 560 positions have text. |
| Degrade gracefully when text is missing | OCR file deleted while running: search, viewer and package endpoints answer normally but empty (`OCR_MISSING`), then recover; no PDF gives a 404 problem+json and search keeps working; a PDF added later is served inline. |
| Correctness under change | Renaming a document in `package.json`, replacing the OCR file, and an invalid (overlapping) manifest, all while the app runs: the next request reflects the edit, the invalid manifest gives 503 on every request, and fixing it restores service. |
| Repeat searches faster; per-stage timings | After a change, the first search reports a positive `indexBuildMs`; the repeat reports `0` and a lower `totalMs`; all four timing stages are present and `/api/status` agrees. |
| Bounded memory | Four forced rebuilds in a row: indexed pages stay at 280 and hit counts do not duplicate. |
| Concurrency | Eight simultaneous searches against a stale index all succeed with identical results. |
| API quality and UI | Invalid input gives 400 problem+json with a clear message; a malformed query does not break the service; 405 and 404 use the same format; the HTML, JS and CSS are served. |

These tests were checked for sensitivity as well as for passing: temporarily switching the parser's default operator from AND to OR made `search_multiWordQueriesAreAnded` fail, as intended.

The POM passes `-Dnet.bytebuddy.experimental=true` to the test JVM so Mockito also works when Maven is started on a JDK newer than the one its bundled ByteBuddy supports (the tests were run on both JDK 21 and JDK 26).

**Run the tests and coverage**

```bash
mvn test                                   # all tests; also writes the coverage report
mvn test -Dtest=SearchServiceTest          # one class
mvn test -Dtest=LoanSearchFunctionalTest   # only the functional suite (boots the app, ~10–12 s here)
mvn test -Dtest=SearchServiceTest#search_withoutUsableIndex   # one method
open target/site/jacoco/index.html         # coverage report (macOS; use xdg-open on Linux)
```

Coverage comes from JaCoCo, which `mvn test` attaches automatically; per-class numbers are also in `target/site/jacoco/jacoco.csv`. The current report shows 98% line and 98% branch coverage overall. Coverage can change as code and tests change; consult the generated report for the latest figures.

Note that Lucene's default-AND applies to bare terms, so `cash to close OR signature` means `cash AND to AND (close OR signature)`; use parentheses or quotes to group a phrase with `OR`.

## Limitations / next steps

1. Re-measure cold/warm timings on the target hardware (see the table above for this machine).
2. Refine bank statement account/document boundaries and version/supersession metadata using the page images and source PDF.
3. Add a test that searches while the index is being rebuilt (concurrent callers are tested, but not readers racing a rebuild), and run the functional suite against the assignment PDF when it is available.
4. Add robust HTML snippet highlighting with Lucene UnifiedHighlighter, and consider OCR coordinate extraction if visual word-level highlighting is required.
5. For multi-instance deployment, persist an immutable index snapshot or use a shared search service; this in-memory directory is intentionally process-local.
6. Add access control, audit logging, encryption-at-rest, and redaction controls before using real borrower data. Authentication is out of scope for this assignment.