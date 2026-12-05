# PRD-07 — PDF object reader + dump tool

| Plan phase | Size | Depends on | Branch |
|---|---|---|---|
| PDF | L | 00 | `feature/07-pdf-object-reader` |

## Summary

Open a PDF without PDFBox: tokenize it, parse objects, find the cross-reference table, resolve
indirect objects, decode Flate streams and walk the page tree. `App dump-pdf` prints what it
finds. PDFBox stays in the project as the **test oracle**.

## Why

The skeleton uses PDFBox's high-level API, which hides how a PDF is built. Print workflow
engineers regularly debug PDFs that print wrong, and that means understanding objects,
references, the xref table and streams. Reading them directly, the same way PRD-03 reads AFP
structured fields, gives you the vocabulary to explain PDF's structure and how it differs from
AFP.

## Users and scenarios

- **Developer** runs `dump-pdf run.pdf` and sees the version, trailer, and each page's MediaBox,
  font names and content-stream length.
- **Developer** runs `dump-pdf run.pdf 12` to inspect object 12, with its decoded stream if
  it's text.

## Goals

- `PdfLexer` and `PdfParser` producing a sealed `PdfObject` hierarchy.
- `XrefReader` for the classic `xref` table and `trailer`, with lazy object resolution.
- `StreamDecoder` for `FlateDecode` and unfiltered streams.
- `PdfDocumentReader` walking catalog → page tree → pages, resolving inherited attributes.
- `dump-pdf` CLI.

## Non-goals

- Xref streams, object streams and incremental updates (PRD-08).
- Content-stream operators and text positions (PRD-09).
- Encryption (PRD-11 only detects it), repairing broken files, writing PDFs.
- Filters other than Flate. Others are reported as unsupported, not decoded.

## Requirements

**Functional**
- **FR-1** The lexer handles numbers (`42`, `-3`, `+7`, `3.14`, `-.5`, `4.`), names with `#xx`
  escapes, literal strings (nested parentheses; `\n`, `\)`, `\\` and octal escapes), hex strings
  (odd digit count pads with zero), arrays, dictionaries, keywords and comments.
- **FR-2** The parser tells `12 0 R` (a reference) apart from two numbers.
- **FR-3** Streams work with a direct `/Length` or one that is an indirect reference.
- **FR-4** `startxref` is found from the end of the file, tolerating `\n`, `\r\n` and a missing
  final newline. Multiple xref subsections parse; free entries resolve to null.
- **FR-5** An xref offset pointing at the wrong object fails with a message naming both object
  numbers.
- **FR-6** Page attributes `MediaBox` and `Resources` are inherited from ancestor page-tree
  nodes.
- **FR-7** Unknown filters are reported as unsupported; other objects stay readable.
- **FR-8** `dump-pdf <file>` prints header, trailer and page tree; `dump-pdf <file> <objNum>`
  prints one object.
- **FR-9** (7b) Every PDF version from 1.0 to 2.0 is accepted: the version comes from the
  `%PDF-x.y` header, overridden by the catalog's `/Version` when that is later (ISO 32000-1,
  7.7.2), and an unknown or later version is reported, never rejected. Text strings decode as
  PDF 2.0 allows: UTF-16BE with `FE FF`, **UTF-8 with `EF BB BF`** (ISO 32000-2, 7.9.2.2), or
  else PDFDocEncoding.

**Non-functional**
- **NFR-1** Objects resolve lazily via the xref; the reader doesn't parse every object up front.
- **NFR-2** Parse errors report the byte offset.
- **NFR-3** Malformed input fails with a `PdfFormatException`, never a JVM error: arrays and
  dictionaries nested deeper than 500 fail cleanly instead of overflowing the stack.

## PDF versions

The object syntax this PRD reads (section 7.2-7.3) is the same in every version from PDF 1.0
to PDF 2.0, so the lexer and parser don't depend on the version. What changes between versions,
and where this project handles it:

| Version | Change | Handled in |
|---|---|---|
| 1.4 | Catalog `/Version` can raise the header's version (set by an incremental update) | 7b (FR-9) |
| 1.5 | Cross-reference streams and object streams instead of a classic `xref` table | PR 8 |
| all | Incremental updates: several xref sections, chained by `/Prev` | PR 8 |
| 2.0 (ISO 32000-2) | Text strings may be UTF-8, marked `EF BB BF`, besides UTF-16BE (`FE FF`) and PDFDocEncoding | 7b (FR-9): `PdfString.text()` |
| 2.0 | Document parts (DPart), from PDF/VT, become part of the base spec (14.12) | PR 10 |

Nothing rejects a version: a PDF 2.0 file's objects parse the same as a PDF 1.4 file's, and a
version later than 2.0 is read as 2.0 and reported by `dump-pdf`.
`PdfDocumentReaderTest.pdf20FileReads` reads a PDF 2.0 file PDFBox wrote (header and catalog
both 2.0) with a UTF-8 `/Title` in its `/Info` dictionary.

## Design notes

- Package `dev.yjimmy.printlab.pdf`. Java 21 sealed interfaces and records for `PdfObject`.
- Test fixtures are saved with PDFBox `CompressParameters.NO_COMPRESSION`, so they use a classic
  xref table.

## Acceptance criteria

| # | Criterion | Verified by |
|---|---|---|
| AC-1 | All token forms lex correctly | `PdfLexerTest` (parameterized) |
| AC-2 | Nested structures, references vs numbers, and both `/Length` forms parse; bad input fails with offset | `PdfParserTest.*` |
| AC-3 | xref edge cases handled; a wrong offset gives a clear error | `XrefReaderTest.*` |
| AC-4 | Flate round-trips; unknown filters are reported, not crashed on | `StreamDecoderTest.*` |
| AC-5 | Page count, MediaBoxes, font names and decoded content match PDFBox | `PdfReaderVsPdfBoxTest` |
| AC-6 | Dump output matches the golden file | `DumpPdfTest` |

## Test plan

- Unit — `PdfObjectTest` (7a): equality, text forms, constructor checks
- Unit — `PdfParserTest` (7a review): `deeplyNestedArraysFailWithOffset`,
  `nestingUpToTheLimitParsesAndTheCountResetsAfterEachObject`,
  `blanksBeforeTheEndOfLineAfterStreamAreSkipped`, `siblingDictionariesDoNotCountAsNesting`,
  `dictionaryEntriesCountTowardsTheItemBudget`
- 7b: `PdfStringTest.utf8TextStringWithBomDecodes`, `PdfDocumentReaderTest.versionFromHeader`,
  `catalogVersionOverridesAnEarlierHeader`, `pdf20FileReads` (FR-9)
- Differential — `PdfParserVsPdfBoxTest` (7a): every object parsed at PDFBox's xref offsets
  equals PDFBox's object; the first page's content stream is given an indirect `/Length` first,
  since PDFBox otherwise writes them all directly
- Unit — `PdfLexerTest` (parameterized numbers, `nameWithHexEscapeDecodes`,
  `literalStringWithNestedParentheses`, `literalStringEscapes`,
  `hexStringWithOddDigitCountPadsZero`, `commentsAreSkipped`, `keywordsAreRecognized`)
- Unit — `PdfParserTest`: `nestedDictionariesAndArrays`, `indirectReferenceVsTwoNumbers`,
  `streamWithDirectLength`, `streamWithIndirectLength`, `unterminatedDictionaryFailsWithOffset`
- Unit — `XrefReaderTest`: `findsStartxrefWithTrailingWhitespaceVariants`,
  `parsesMultipleSubsections`, `freeEntriesResolveToNull`,
  `offsetPointingAtWrongObjectFailsWithMessage`, plus `streamWhoseLengthIsItselfFailsCleanly`,
  `crossReferenceStreamWithTooLittleDataFails`, `prevMustBeAnOffsetInTheFile` (PR 8 renamed
  the two "reported as PR 8" tests when it read those files),
  `objectsAreReadOnlyWhenResolvedAndThenKept`
- Unit — `StreamDecoderTest`: `flateRoundTrip`, `unknownFilterReportedAsUnsupported`,
  `flateWithAPredictorIsReportedAsUnsupported`, `truncatedFlateDataFails`,
  `decodingStopsPastTheSizeLimit`
- Unit — `PdfDocumentReaderTest`: `pagesInheritMediaBoxAndResourcesFromTheirAncestors`,
  `pageTreeLoopFails`, `contentsMayBeOneStreamOrAnArray`
- Unit — `PdfStringTest.pdfDocEncodingMatchesPdfBoxForEveryDefinedByte`
- Differential — `PdfReaderVsPdfBoxTest` (several seeds), including
  `decodedContentStreamsMatchPdfBoxByteForByte`
- Golden-file — `DumpPdfTest` (`fixtures/pdf/two-statements.pdf`): the whole-file dump, one
  content stream's object dump, and a check that `ClassicPdf` still writes the fixture's bytes
- Manual: compare `dump-pdf` with `qpdf --qdf` or `mutool show` on a real-world PDF.

## Risks and open questions

- Size **L**: if it runs long, split the PR into (a) lexer + parser and (b) xref + document
  reader + dump. Each half has its own tests. **Decided: split.** 7a is FR-1 to FR-3 and NFR-2
  (AC-1, AC-2). Until 7b's `XrefReader`, its differential test takes object offsets from
  PDFBox's cross-reference table. 7b is the rest.

**Decided in 7a**
- The whole file is read into a byte array: the lexer needs random access (`seek`), and a mapped
  file can come later if large PDFs need it.
- A dictionary entry whose value is `null` is dropped, since the spec says it's the same as no
  entry; a repeated key keeps its last value.
- `/A#20B` is decoded one byte per `char` (ISO-8859-1), so no byte is lost.
- After `stream`, CR LF or LF ends the line, and a lone CR is accepted too (the spec forbids
  it, but some writers emit it). Spaces or tabs before that end of line are skipped, as PDFBox
  does. `/Length`, not the word `endstream`, decides where the data ends.
- Arrays and dictionaries may nest at most 500 deep (`PdfParser.MAX_NESTING`, NFR-3), found in
  review: 200,000 `[` overflowed the stack.
- `0 0 R` parses as a reference even though object 0 is always free; 7b's `XrefReader`
  resolves it to null, like any free entry.

**Decided in 7b**
- One classic `xref` section is read. A trailer with `/Prev` (an incremental update) or
  `/XRefStm` (a hybrid file), or `startxref` pointing at an object (a cross-reference stream),
  fails with a message naming PR 8, rather than reading the wrong objects. (PR 8 reads all
  three.)
- `startxref` is the last one in the file, found by searching backward from the end, so
  `\n`, `\r\n`, a lone CR and a missing final newline all work (FR-4).
- A free entry, an object number the table doesn't have, and a reference with a different
  generation all resolve to `PdfNull` (7.3.10). Objects are read when first resolved, then kept
  (NFR-1). An object whose stream `/Length` refers to itself fails instead of recursing, and so
  does a chain of more than 32 reads nested through indirect lengths (found in review: 20,000
  chained streams overflowed the stack). Only the outermost read adds its context to the error.
- An xref offset at the wrong object names both (`the xref entry for object 2 0 R points at
  offset 73, but object 1 0 R is there`, FR-5); one in the middle of an object names the
  object being read.
- The header may follow other bytes within the first 1024 (Annex H); offsets are still from the
  start of the file. The catalog's `/Version` only raises the version (7.7.2).
- PDFDocEncoding is the full Annex D table, checked against PDFBox for every defined byte; the
  three undefined codes (`7F`, `9F`, `AD`) read as U+FFFD.
- A page inherits all four inheritable attributes (Table 30): `Resources`, `MediaBox`,
  `CropBox` and `Rotate`, resolved. The tree is walked with a stack, not recursion, and a node
  that appears twice fails, so a looping tree can't hang or overflow the stack.
- Flate with a `/Predictor` (xref streams, PNG images) is reported as unsupported until PR 8
  (which adds the PNG predictors).
  Truncated or corrupt Flate data fails (PDFBox is more lenient). One stream may decode to at
  most 256 MiB, so a small stream can't exhaust memory.
- An encrypted file is reported (`/Encrypt` in the trailer), not decrypted (PRD-11 detects it).
  One whose catalog is inside an object stream can't have its catalog or pages read; it still
  opens and is reported as encrypted.
- A reference to a free or missing object is the same as no entry (7.3.10): a page inherits the
  attribute, and missing `/Contents` is no content. An object that is itself a reference is
  followed, and a loop fails.
- Names print with `#xx` escapes and strings as `(...)` or `<hex>`, so file bytes can't put
  control characters on the terminal. Dictionary keys, font and filter names, and text quoted in
  error messages are escaped the same way.
- `generate` now saves a classic xref table (`CompressParameters.NO_COMPRESSION`), so
  `dump-pdf` reads its runs; content streams are still Flate-compressed. PR 8 returned it to
  PDFBox's default compressed save once those files read.

## Definition of done

- Shared DoD, plus: README "Run it" shows `dump-pdf`.
