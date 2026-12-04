package dev.yjimmy.printlab.pdf;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.TreeMap;

/**
 * Prints a PDF's structure for {@code App dump-pdf}:
 * <pre>
 * PDF       1.4
 * Trailer   &lt;&lt;/Size 12 /Root 1 0 R&gt;&gt;
 * Objects   11 in use, 1 free; xref at offset 0x00000A1B (2587)
 * Catalog   1 0 R  &lt;&lt;/Type /Catalog /Pages 2 0 R&gt;&gt;
 * Pages     2
 * Page 1    3 0 R
 *   MediaBox  [0 0 612 792]
 *   Fonts     /F1 Helvetica, /F2 Helvetica-Bold
 *   Contents  4 0 R  /FlateDecode, 412 bytes, 1035 decoded
 * </pre>
 * or, for one object, its dictionary one entry per line and its stream decoded when that gives
 * text. Strings are printed as PDF syntax ({@code (text)} or {@code <hex>}), so a file's bytes
 * never reach the terminal as control characters. A stream that can't be decoded is reported on
 * its line and the dump goes on. Lines end with {@code \n} on every platform, so the output can
 * be compared with a golden file.
 */
public final class PdfDump {

    /** Dumps the document: version, trailer, catalog and every page. */
    public void dump(PdfDocumentReader pdf, Appendable out) {
        line(out, "PDF       " + version(pdf));
        if (pdf.isEncrypted()) {
            line(out, "Encrypted yes: strings and streams are shown as stored, not decrypted");
        }
        line(out, "Trailer   " + pdf.trailer());
        XrefReader xref = pdf.xref();
        long inUse = xref.entries().stream().filter(XrefReader.Entry::inUse).count();
        long compressed = xref.entries().stream().filter(e -> e instanceof XrefReader.Compressed).count();
        XrefReader.Section section = xref.sections().get(xref.revision() - 1);
        line(out, String.format("Objects   %d in use%s, %d free; xref %sat offset 0x%08X (%d)", inUse,
                compressed > 0 ? " (" + compressed + " in object streams)" : "",
                xref.entries().size() - inUse, section.isStream() ? section.kind() + " " : "",
                xref.startxref(), xref.startxref()));
        if (xref.revisions() > 1) {
            line(out, "Revisions " + xref.revisions() + ", showing " + xref.revision()
                    + "; dump-pdf --xref lists what each update changed");
        }
        if (!pdf.isCatalogReadable()) {
            line(out, "Catalog   " + pdf.trailer().get("Root") + "  can't be read: the file is encrypted");
            return;
        }
        line(out, "Catalog   " + pdf.trailer().get("Root") + "  " + pdf.catalog());
        List<PdfPage> pages = pdf.pages();
        line(out, "Pages     " + pages.size());
        for (PdfPage page : pages) {
            line(out, String.format("%-9s %s", "Page " + page.number(),
                    page.reference() == null ? "(direct)" : page.reference()));
            line(out, "  MediaBox  " + page.mediaBox().map(Object::toString).orElse("none"));
            line(out, "  Fonts     " + fonts(pdf, page));
            List<PdfIndirectObject> contents = pdf.contentStreams(page);
            if (contents.isEmpty()) {
                line(out, "  Contents  none");
            }
            for (PdfIndirectObject content : contents) {
                line(out, "  Contents  " + content.reference() + "  "
                        + describe(pdf, (PdfStream) content.object()).summary());
            }
        }
    }

    /**
     * Dumps object {@code objectNumber} and returns true, or prints why it can't and returns
     * false (a free object, or one the table doesn't have).
     */
    public boolean dumpObject(PdfDocumentReader pdf, int objectNumber, Appendable out) {
        Optional<XrefReader.Entry> entry = pdf.xref().entry(objectNumber);
        if (entry.isEmpty()) {
            line(out, "Object " + objectNumber + " is not in the cross-reference table");
            return false;
        }
        if (!entry.get().inUse()) {
            line(out, "Object " + objectNumber + " is free");
            return false;
        }
        PdfReference ref = new PdfReference(objectNumber, entry.get().generation());
        PdfIndirectObject object = pdf.xref().indirectObject(ref).orElseThrow();
        if (entry.get() instanceof XrefReader.Compressed compressed) {
            line(out, String.format("%d %d obj  in object stream %d, index %d", ref.objectNumber(),
                    ref.generation(), compressed.streamNumber(), compressed.index()));
        } else {
            line(out, String.format("%d %d obj  at offset 0x%08X (%d)", ref.objectNumber(),
                    ref.generation(), object.offset(), object.offset()));
        }
        PdfObject value = object.object();
        if (value instanceof PdfStream stream) {
            dictionary(stream.dictionary(), out);
            Decoded decoded = describe(pdf, stream);
            if (decoded.data() != null && isText(decoded.data())) {
                line(out, "stream  " + decoded.summary() + ":");
                String text = new String(decoded.data(), StandardCharsets.ISO_8859_1)
                        .replace("\r\n", "\n").replace('\r', '\n');
                append(out, text.endsWith("\n") ? text : text + "\n");
                line(out, "endstream");
            } else {
                line(out, "stream  " + decoded.summary()
                        + (decoded.data() != null ? ", binary, not shown" : ""));
            }
        } else if (value instanceof PdfDictionary dictionary) {
            dictionary(dictionary, out);
        } else {
            line(out, value.toString());
        }
        return true;
    }

    /**
     * Lists the cross-reference sections, one per revision, oldest first:
     * <pre>
     * Revision 1  table at 0x000011DB (4571): 57 entries
     * Revision 2  stream 60 0 R at 0x00001A2B (6699): 3 entries, /Prev 4571
     *   Changed   2
     *   Added     58
     *   Freed     none
     * </pre>
     * An update's entries are sorted into objects it changed (in use before), added (new or
     * reused numbers) and freed (in use before, free now).
     */
    public void dumpXref(PdfDocumentReader pdf, Appendable out) {
        List<XrefReader.Section> sections = pdf.xref().sections();
        Map<Integer, XrefReader.Entry> before = new TreeMap<>();
        for (int i = 0; i < sections.size(); i++) {
            XrefReader.Section section = sections.get(i);
            long compressed = section.entries().values().stream()
                    .filter(e -> e instanceof XrefReader.Compressed).count();
            line(out, String.format("Revision %d  %s at 0x%08X (%d): %d entries%s%s", i + 1,
                    section.kind(), section.offset(), section.offset(), section.entries().size(),
                    compressed > 0 ? " (" + compressed + " in object streams)" : "",
                    section.trailer().get("Prev") != null ? ", /Prev " + section.trailer().get("Prev") : ""));
            if (i > 0) {
                List<String> changed = new ArrayList<>();
                List<String> added = new ArrayList<>();
                List<String> freed = new ArrayList<>();
                section.entries().forEach((number, entry) -> {
                    boolean wasInUse = before.get(number) != null && before.get(number).inUse();
                    if (entry.inUse()) {
                        (wasInUse ? changed : added).add(String.valueOf(number));
                    } else if (wasInUse) {
                        freed.add(String.valueOf(number));
                    }
                });
                line(out, "  Changed   " + list(changed));
                line(out, "  Added     " + list(added));
                line(out, "  Freed     " + list(freed));
            }
            before.putAll(section.entries());
        }
    }

    /** Where the descriptions start in {@link #dumpContent}, unless the operation is longer. */
    static final int COMMENT_COLUMN = 40;

    /**
     * Prints page {@code pageNumber}'s operators, one per line, indented inside {@code q}/{@code Q},
     * {@code BT}/{@code ET} and marked content, each with what it does:
     * <pre>
     * Page 1 of 6  3 0 R
     *   Contents  10 0 R  /FlateDecode, 474 bytes, 1817 decoded
     * BT                                      % begin text
     *   /F1 14 Tf                             % font and size: Helvetica-Bold
     *   72 752 Td                             % next line, offset by tx ty
     *   (Front Range Credit Union) Tj         % show text
     * ET                                      % end text
     * 118 operations
     * </pre>
     * An inline image is one line with its size; {@code Do} names the XObject's subtype, and a
     * form XObject's own content isn't followed. An unmatched {@code Q}, {@code ET} or
     * {@code EMC} and an operator Annex A doesn't list are noted on their line, and the dump
     * stops, with a note, at content that can't be parsed.
     *
     * @return false if there's no such page or its content can't be decoded or parsed
     */
    public boolean dumpContent(PdfDocumentReader pdf, int pageNumber, Appendable out) {
        List<PdfPage> pages = pdf.pages();
        if (pageNumber < 1 || pageNumber > pages.size()) {
            line(out, "Page " + pageNumber + " is not in the document (it has " + pages.size()
                    + (pages.size() == 1 ? " page)" : " pages)"));
            return false;
        }
        PdfPage page = pages.get(pageNumber - 1);
        line(out, "Page " + pageNumber + " of " + pages.size() + "  "
                + (page.reference() == null ? "(direct)" : page.reference()));
        List<PdfIndirectObject> streams = pdf.contentStreams(page);
        if (streams.isEmpty()) {
            line(out, "  Contents  none");
        }
        List<byte[]> parts = new ArrayList<>();
        long size = 0;
        for (PdfIndirectObject stream : streams) {
            Decoded decoded = describe(pdf, (PdfStream) stream.object());
            if (decoded.data() != null) {
                size = pdf.contentSize(page, stream, size, parts.size(), decoded.data());
            }
            parts.add(decoded.data());
            line(out, "  Contents  " + stream.reference() + "  " + decoded.summary());
        }
        if (parts.contains(null)) {
            line(out, "% the content can't be shown: a stream above can't be decoded");
            return false;
        }
        ContentStreamParser parser = new ContentStreamParser(PdfDocumentReader.join(parts));
        Map<String, Integer> open = new TreeMap<>();
        int depth = 0;
        int compatibility = 0;
        int count = 0;
        while (true) {
            Operation op;
            try {
                op = parser.next();
            } catch (PdfFormatException e) {
                line(out, "% stopped: " + e.getMessage());
                return false;
            }
            if (op == null) {
                break;
            }
            count++;
            String operator = op.operator();
            String note = null;
            String closes = switch (operator) {
                case "Q" -> "q";
                case "ET" -> "BT";
                case "EMC" -> "BMC";
                default -> null;
            };
            if (closes != null) {
                if (open.getOrDefault(closes, 0) > 0) {
                    open.merge(closes, -1, Integer::sum);
                    depth--;
                } else {
                    note = operator + " without a " + (closes.equals("BMC") ? "BMC or BDC" : closes) + " before it";
                }
            }
            if (operator.equals("EX")) {
                compatibility = Math.max(0, compatibility - 1);
            }
            String description = note != null ? note : description(pdf, page, op, compatibility > 0);
            String text = "  ".repeat(depth) + op;
            line(out, text.length() < COMMENT_COLUMN
                    ? String.format("%-" + COMMENT_COLUMN + "s%% %s", text, description)
                    : text + "  % " + description);
            String opens = switch (operator) {
                case "q" -> "q";
                case "BT" -> "BT";
                case "BMC", "BDC" -> "BMC";
                default -> null;
            };
            if (opens != null) {
                open.merge(opens, 1, Integer::sum);
                depth++;
            }
            if (operator.equals("BX")) {
                compatibility++;
            }
        }
        line(out, count + (count == 1 ? " operation" : " operations"));
        open.forEach((operator, left) -> {
            if (left > 0) {
                String closer = switch (operator) {
                    case "q" -> "Q";
                    case "BT" -> "ET";
                    default -> "EMC";
                };
                line(out, "% " + left + " " + (operator.equals("BMC") ? "BMC/BDC" : operator)
                        + " not closed by " + closer);
            }
        });
        return true;
    }

    /**
     * Prints the glyphs page {@code pageNumber} draws, one per line in drawing order, with where
     * each starts (points from the top-left of the crop box, on its baseline), its width and the
     * font size:
     * <pre>
     * Page 1 of 6  3 0 R
     * text              x        y    width    size
     * "F"           72.00    40.00     8.55   14.00
     * "r"           80.55    40.00     5.45   14.00
     * 919 glyphs
     * </pre>
     * The text is quoted, with {@code "} and the backslash escaped and anything that isn't a
     * printable character written {@code &#92;uXXXX}, so a file's text never reaches the terminal
     * raw. The text column widens to fit the longest text on the page. A page the built-in
     * extraction can't read (a CID or symbolic font, a rotated page or rotated text, more than
     * the content or glyph limits) or whose content can't be decoded or parsed stops the dump
     * with a note.
     *
     * @return false if there's no such page or its text can't be read
     */
    public boolean dumpText(PdfDocumentReader pdf, int pageNumber, Appendable out) {
        List<PdfPage> pages = pdf.pages();
        if (pageNumber < 1 || pageNumber > pages.size()) {
            line(out, "Page " + pageNumber + " is not in the document (it has " + pages.size()
                    + (pages.size() == 1 ? " page)" : " pages)"));
            return false;
        }
        PdfPage page = pages.get(pageNumber - 1);
        line(out, "Page " + pageNumber + " of " + pages.size() + "  "
                + (page.reference() == null ? "(direct)" : page.reference()));
        List<Glyph> glyphs;
        try {
            glyphs = new TextPositionExtractor(pdf).glyphs(page);
        } catch (UnsupportedContentException | UnsupportedFilterException | PdfFormatException e) {
            line(out, "% stopped: " + e.getMessage());
            return false;
        }
        List<String> texts = glyphs.stream().map(glyph -> quoted(glyph.text())).toList();
        int width = Math.max(10, texts.stream().mapToInt(String::length).max().orElse(0));
        line(out, String.format(Locale.ROOT, "%-" + width + "s %8s %8s %8s %7s", "text", "x", "y", "width", "size"));
        for (int i = 0; i < glyphs.size(); i++) {
            Glyph glyph = glyphs.get(i);
            line(out, String.format(Locale.ROOT, "%-" + width + "s %8.2f %8.2f %8.2f %7.2f", texts.get(i),
                    glyph.x(), glyph.y(), glyph.width(), glyph.fontSize()));
        }
        line(out, glyphs.size() + (glyphs.size() == 1 ? " glyph" : " glyphs"));
        return true;
    }

    /**
     * Text in double quotes as it can be shown: {@code "} and the backslash are escaped, and
     * control, format, private-use, unassigned, separator (every space but U+0020), combining
     * mark and lone surrogate characters are written {@code &#92;uXXXX} (one per UTF-16 unit),
     * so nothing invisible, look-alike or joined to the quote reaches the terminal.
     */
    static String quoted(String text) {
        StringBuilder quoted = new StringBuilder(text.length() + 2).append('"');
        text.codePoints().forEach(c -> {
            if (c == '"' || c == '\\') {
                quoted.append('\\').appendCodePoint(c);
            } else if (printable(c)) {
                quoted.appendCodePoint(c);
            } else {
                for (char unit : Character.toChars(c)) {
                    quoted.append(String.format(Locale.ROOT, "\\u%04X", (int) unit));
                }
            }
        });
        return quoted.append('"').toString();
    }

    private static boolean printable(int c) {
        return switch (Character.getType(c)) {
            case Character.CONTROL, Character.FORMAT, Character.PRIVATE_USE, Character.SURROGATE,
                    Character.UNASSIGNED, Character.LINE_SEPARATOR, Character.PARAGRAPH_SEPARATOR,
                    Character.NON_SPACING_MARK, Character.ENCLOSING_MARK, Character.COMBINING_SPACING_MARK -> false;
            case Character.SPACE_SEPARATOR -> c == ' ';
            default -> true;
        };
    }

    private static String description(PdfDocumentReader pdf, PdfPage page, Operation op, boolean compatibility) {
        String operator = op.operator();
        if (!ContentOperators.isKnown(operator)) {
            return compatibility ? "not a PDF operator; ignored inside BX/EX" : "not a PDF operator";
        }
        String description = ContentOperators.describe(operator).orElseThrow();
        List<PdfObject> operands = op.operands();
        if (operator.equals("Tf") && !operands.isEmpty() && operands.get(0) instanceof PdfName name
                && resource(pdf, page, "Font", name) instanceof PdfDictionary font
                && pdf.resolve(font.get("BaseFont")) instanceof PdfName base) {
            return description + ": " + PdfLexer.printable(base.name());
        }
        if (operator.equals("Do") && !operands.isEmpty() && operands.get(0) instanceof PdfName name) {
            if (!(resource(pdf, page, "XObject", name) instanceof PdfStream xobject)) {
                return description + ": not in the page's /XObject resources";
            }
            PdfDictionary dictionary = xobject.dictionary();
            if (pdf.resolve(dictionary.get("Subtype")) instanceof PdfName subtype) {
                if (subtype.name().equals("Image")) {
                    return description + ": image " + size(pdf.resolve(dictionary.get("Width")),
                            pdf.resolve(dictionary.get("Height")));
                }
                if (subtype.name().equals("Form")) {
                    return description + ": form, its content not shown here";
                }
                return description + ": " + PdfLexer.printable(subtype.name());
            }
        }
        if (op.isInlineImage()) {
            PdfDictionary parameters = ((PdfStream) operands.get(0)).dictionary();
            PdfObject width = parameters.get("W") != null ? parameters.get("W") : parameters.get("Width");
            PdfObject height = parameters.get("H") != null ? parameters.get("H") : parameters.get("Height");
            return description + ": " + size(width, height);
        }
        return description;
    }

    /** {@code 2 x 1}, or {@code size unknown} when either is missing. */
    private static String size(PdfObject width, PdfObject height) {
        return width == null || height == null ? "size unknown" : width + " x " + height;
    }

    /** {@code /Resources /<kind> /<name>}, resolved; null if it isn't there. */
    private static PdfObject resource(PdfDocumentReader pdf, PdfPage page, String kind, PdfName name) {
        if (pdf.resolve(page.resources().get(kind)) instanceof PdfDictionary resources) {
            PdfObject value = resources.get(name.name());
            return value == null ? null : pdf.resolve(value);
        }
        return null;
    }

    private static String list(List<String> numbers) {
        return numbers.isEmpty() ? "none" : String.join(", ", numbers);
    }

    private static String version(PdfDocumentReader pdf) {
        PdfVersion version = pdf.version();
        StringBuilder text = new StringBuilder(version.toString());
        if (!version.equals(pdf.headerVersion())) {
            text.append(" (header ").append(pdf.headerVersion()).append(", raised by the catalog's /Version)");
        }
        if (!version.isKnown()) {
            text.append(" (not a version this reader knows; read as PDF ")
                    .append(PdfVersion.LATEST_KNOWN).append(")");
        }
        return text.toString();
    }

    /** {@code /F1 Helvetica, /F2 Helvetica-Bold}: each font resource's name and base font. */
    private static String fonts(PdfDocumentReader pdf, PdfPage page) {
        if (!(pdf.resolve(page.resources().get("Font")) instanceof PdfDictionary fonts)
                || fonts.entries().isEmpty()) {
            return "none";
        }
        List<String> names = new ArrayList<>();
        for (Map.Entry<String, PdfObject> font : fonts.entries().entrySet()) {
            String name = new PdfName(font.getKey()).toString();
            if (pdf.resolve(font.getValue()) instanceof PdfDictionary dictionary
                    && pdf.resolve(dictionary.get("BaseFont")) instanceof PdfName base) {
                name += " " + PdfLexer.printable(base.name());
            }
            names.add(name);
        }
        return String.join(", ", names);
    }

    /** A stream's decoded data (null if it couldn't be decoded) and a one-line summary. */
    private record Decoded(byte[] data, String summary) {
    }

    private static Decoded describe(PdfDocumentReader pdf, PdfStream stream) {
        StringBuilder summary = new StringBuilder();
        try {
            List<String> filters;
            try {
                filters = pdf.filters(stream);
            } catch (PdfFormatException e) {
                return new Decoded(null, stream.length() + " bytes, can't decode: " + e.getMessage());
            }
            for (String filter : filters) {
                summary.append(new PdfName(filter)).append(", ");
            }
            summary.append(stream.length()).append(" bytes");
            byte[] data = pdf.decode(stream);
            if (!filters.isEmpty()) {
                summary.append(", ").append(data.length).append(" decoded");
            }
            return new Decoded(data, summary.toString());
        } catch (UnsupportedFilterException e) {
            return new Decoded(null, summary + ", not decoded: " + e.getMessage());
        } catch (PdfFormatException e) {
            return new Decoded(null, summary + ", can't decode: " + e.getMessage());
        }
    }

    /** True when every byte is printable ASCII, tab, CR or LF. */
    static boolean isText(byte[] data) {
        for (byte b : data) {
            if ((b < 0x20 || b > 0x7E) && b != '\t' && b != '\r' && b != '\n') {
                return false;
            }
        }
        return true;
    }

    /** One entry per line, so a page or font dictionary is easy to read. */
    private static void dictionary(PdfDictionary dictionary, Appendable out) {
        if (dictionary.entries().isEmpty()) {
            line(out, "<<>>");
            return;
        }
        line(out, "<<");
        dictionary.entries().forEach((key, value) -> line(out, "  " + new PdfName(key) + " " + value));
        line(out, ">>");
    }

    private static void line(Appendable out, String text) {
        append(out, text + "\n");
    }

    private static void append(Appendable out, String text) {
        try {
            out.append(text);
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }
}
