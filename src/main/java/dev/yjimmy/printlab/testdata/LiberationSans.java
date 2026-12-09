package dev.yjimmy.printlab.testdata;

import dev.yjimmy.printlab.afp.TrueTypePageFont;
import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.UncheckedIOException;
import java.nio.ByteBuffer;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.EnumMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.TreeSet;
import org.apache.fontbox.ttf.CmapLookup;
import org.apache.fontbox.ttf.TTFParser;
import org.apache.fontbox.ttf.TTFSubsetter;
import org.apache.fontbox.ttf.TrueTypeFont;
import org.apache.pdfbox.cos.COSName;
import org.apache.pdfbox.io.RandomAccessReadBuffer;
import org.apache.pdfbox.pdmodel.PDDocument;
import org.apache.pdfbox.pdmodel.font.PDTrueTypeFont;
import org.apache.pdfbox.pdmodel.font.encoding.WinAnsiEncoding;

/**
 * Liberation Sans for the generated statements (PRD-11 FR-8): a free font (SIL Open Font License
 * 1.1, {@code fonts/LiberationSans-OFL-1.1.txt}) that is metric-compatible with Arial, and so with
 * Helvetica, so text keeps the positions it had when the generator drew Helvetica.
 *
 * <p>Each document gets a subset holding only the characters it draws, made in memory: the font
 * files on disk are the unmodified release files. The subset is embedded as a simple TrueType font
 * with {@code /WinAnsiEncoding} and {@code /Widths}, the kind of font the project's own text
 * extractor ({@code pdf/SimpleFont}) reads; a CID-keyed (Type0) font it does not.
 */
final class LiberationSans {

    /** The two faces the statement layout uses. */
    enum Face {
        REGULAR("LiberationSans-Regular.ttf"),
        BOLD("LiberationSans-Bold.ttf");

        private final String file;

        Face(String file) {
            this.file = file;
        }
    }

    private static final Map<Face, byte[]> PROGRAMS = new EnumMap<>(Face.class);

    /**
     * The tables kept in a subset: the ones ISO 32000-1 9.9 says an embedded TrueType program needs
     * (hinting included), plus {@code cmap}, {@code post}, {@code name} and {@code OS/2} for the
     * encoding, names and metrics. The layout tables ({@code GPOS}, {@code GSUB}, {@code kern},
     * about 85 KB per face) are left out: a PDF positions every glyph itself and never reads them.
     */
    private static final List<String> TABLES = List.of("head", "hhea", "loca", "maxp", "cvt ", "prep",
            "glyf", "hmtx", "fpgm", "cmap", "post", "name", "OS/2");

    private LiberationSans() {
    }

    /**
     * The face, subset to {@code characters} and embedded. Its name carries a subset tag
     * ({@code ABCDEF+LiberationSans}, ISO 32000-1 9.6.4) made from the face and the characters, so
     * the same text always gives the same bytes.
     */
    static PDTrueTypeFont embedded(PDDocument doc, Face face, Set<Integer> characters) throws IOException {
        return load(doc, face, characters, tag(face, characters) + "+");
    }

    /**
     * The face as a font a viewer has to supply: the dictionary and widths are there, but not the
     * font program. For the {@code formFont} preflight defect, which must fail the font check
     * whether or not Standard 14 fonts are allowed. No subset tag, since nothing is embedded.
     */
    static PDTrueTypeFont notEmbedded(PDDocument doc, Face face, Set<Integer> characters) throws IOException {
        PDTrueTypeFont font = load(doc, face, characters, null);
        // The program stream is then referenced by nothing, so it isn't written.
        font.getFontDescriptor().getCOSObject().removeItem(COSName.FONT_FILE2);
        return font;
    }

    private static PDTrueTypeFont load(PDDocument doc, Face face, Set<Integer> characters, String prefix)
            throws IOException {
        return PDTrueTypeFont.load(doc, new ByteArrayInputStream(subset(face, characters, prefix)),
                WinAnsiEncoding.INSTANCE);
    }

    private static byte[] subset(Face face, Set<Integer> characters, String prefix) throws IOException {
        try (TrueTypeFont ttf = new TTFParser().parse(new RandomAccessReadBuffer(program(face)))) {
            TTFSubsetter subsetter = new TTFSubsetter(ttf, TABLES);
            if (prefix != null) {
                subsetter.setPrefix(prefix);
            }
            subsetter.add(' ');
            subsetter.addAll(characters);
            ByteArrayOutputStream out = new ByteArrayOutputStream();
            subsetter.writeToStream(out);
            return out.toByteArray();
        }
    }

    /**
     * Liberation Sans Regular as the TrueType font of a generated AFP print file whose text uses
     * {@code characters}, at {@code pointSize}. The font's full name comes from its own name table
     * (name ID 4, Windows English: {@code Liberation Sans}).
     *
     * <p>Embedded, the print file carries a subset holding only {@code characters}, once in its
     * resource group: the whole face is about 400 KB, and {@code SplitAfp} copies the resource
     * group into every document it writes. The subset's name gets a tag made from its characters
     * ({@code ABCDEF+Liberation Sans}, as in the PDF), so a printer that keeps fonts by name
     * never mistakes one subset for another or for the installed face. The tagged name is also
     * the subset's own full name (name ID 4, via {@link SfntNames}), so the MDR, the BRS and the
     * font file agree. Referenced, the pages name
     * the installed face, {@code Liberation Sans}, and the file carries no font.
     *
     * @throws IllegalArgumentException if the face has no glyph for one of the characters
     */
    static TrueTypePageFont afpFont(boolean embed, int pointSize, Set<Integer> characters)
            throws IOException {
        Face face = Face.REGULAR;
        Set<Integer> covered = new TreeSet<>();
        String fullName;
        try (TrueTypeFont ttf = new TTFParser().parse(new RandomAccessReadBuffer(program(face)))) {
            fullName = ttf.getNaming().getName(NAME_FULL_FONT_NAME, PLATFORM_WINDOWS,
                    ENCODING_UNICODE_BMP, LANGUAGE_EN_US);
            if (fullName == null) {
                throw new IllegalStateException(face.file + " has no Windows English full name");
            }
            CmapLookup cmap = ttf.getUnicodeCmapLookup();
            for (int c : characters) {
                if (cmap.getGlyphId(c) == 0) {
                    // Fail here, before the writer has put a resource group in the file.
                    throw new IllegalArgumentException(String.format(Locale.ROOT,
                            "the font \"%s\" has no glyph for U+%04X", fullName, c));
                }
                covered.add(c);
            }
        }
        if (!embed) {
            return TrueTypePageFont.referenced(fullName, pointSize, covered::contains);
        }
        String tag = subsetTag(face, covered);
        String subsetName = tag + "+" + fullName;
        // TTFSubsetter tags only the PostScript name (ID 6); the AFP names the font by its full
        // name (ID 4), so that one gets the tag too, or the subset would call itself the face.
        return TrueTypePageFont.embedded(subsetName, pointSize, covered::contains,
                SfntNames.withFullName(subset(face, covered, tag + "+"), subsetName));
    }

    // The name table record the full font name is read from (OpenType 'name' table).
    private static final int NAME_FULL_FONT_NAME = 4;
    private static final int PLATFORM_WINDOWS = 3;
    private static final int ENCODING_UNICODE_BMP = 1;
    private static final int LANGUAGE_EN_US = 0x0409;

    /**
     * The AFP subset's tag: six capital letters from a SHA-256 of the face and its characters, in
     * order. A printer may keep embedded fonts by name across print runs, so two runs whose
     * characters differ must not share a name; six letters can't promise that for every pair of
     * sets, but SHA-256 makes a collision about one in 309 million per pair, where {@link #tag}'s
     * polynomial hash collides on simple pairs such as {192, 255} and {193, 224}. ({@link #tag}
     * stays as it is for the PDF, whose subsets are per document and whose fixtures it names.)
     */
    static String subsetTag(Face face, Set<Integer> characters) {
        MessageDigest sha;
        try {
            sha = MessageDigest.getInstance("SHA-256");
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException("every Java platform has SHA-256", e);
        }
        sha.update((byte) face.ordinal());
        for (int c : new TreeSet<>(characters)) {
            sha.update(new byte[] {(byte) (c >> 24), (byte) (c >> 16), (byte) (c >> 8), (byte) c});
        }
        long rest = Long.remainderUnsigned(ByteBuffer.wrap(sha.digest()).getLong(), 308_915_776L);
        StringBuilder tag = new StringBuilder();
        for (int i = 0; i < 6; i++) {
            tag.append((char) ('A' + rest % 26));
            rest /= 26;
        }
        return tag.toString();
    }

    /** Six capital letters from the face and its characters (a tag only has to tell subsets apart). */
    static String tag(Face face, Set<Integer> characters) {
        long hash = 17;
        hash = hash * 31 + face.ordinal();
        for (int c : new TreeSet<>(characters)) {
            hash = hash * 31 + c;
        }
        StringBuilder tag = new StringBuilder();
        long rest = Math.floorMod(hash, 308_915_776L); // 26^6
        for (int i = 0; i < 6; i++) {
            tag.append((char) ('A' + rest % 26));
            rest /= 26;
        }
        return tag.toString();
    }

    /** The unmodified font file, read from the classpath once. */
    private static synchronized byte[] program(Face face) {
        return PROGRAMS.computeIfAbsent(face, f -> {
            String path = "/fonts/" + f.file;
            try (InputStream in = LiberationSans.class.getResourceAsStream(path)) {
                if (in == null) {
                    throw new IllegalStateException("Font " + path + " is missing from the classpath");
                }
                return in.readAllBytes();
            } catch (IOException e) {
                throw new UncheckedIOException("Can't read font " + path, e);
            }
        });
    }
}
