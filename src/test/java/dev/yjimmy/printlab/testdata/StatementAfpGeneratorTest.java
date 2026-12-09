package dev.yjimmy.printlab.testdata;

import static org.assertj.core.api.Assertions.assertThat;
import static org.junit.Assert.assertArrayEquals;
import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertThrows;
import static org.junit.Assert.assertTrue;

import dev.yjimmy.printlab.afp.AfpDump;
import dev.yjimmy.printlab.afp.AfpReader;
import dev.yjimmy.printlab.afp.DataObjectFont;
import dev.yjimmy.printlab.afp.Ebcdic;
import dev.yjimmy.printlab.afp.FieldType;
import dev.yjimmy.printlab.afp.PageFont;
import dev.yjimmy.printlab.afp.StructuredField;
import dev.yjimmy.printlab.afp.Tle;
import dev.yjimmy.printlab.afp.TleDecoder;
import dev.yjimmy.printlab.afp.TrueTypePageFont;
import dev.yjimmy.printlab.testdata.StatementAfpGenerator.FontChoice;
import dev.yjimmy.printlab.testdata.StatementAfpGenerator.TleNames;
import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.nio.charset.Charset;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Deque;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.regex.Matcher;
import java.util.Set;
import java.util.regex.Pattern;
import org.apache.fontbox.ttf.TTFParser;
import org.apache.fontbox.ttf.TrueTypeFont;
import org.apache.pdfbox.Loader;
import org.apache.pdfbox.io.RandomAccessReadBuffer;
import org.apache.pdfbox.pdmodel.PDDocument;
import org.apache.pdfbox.text.PDFTextStripper;
import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;

public class StatementAfpGeneratorTest {

    private static final long SEED = 42;

    @Rule
    public TemporaryFolder tmp = new TemporaryFolder();

    @Test
    public void sameSeedProducesIdenticalBytes() throws IOException {
        Path first = tmp.getRoot().toPath().resolve("first.afp");
        Path second = tmp.getRoot().toPath().resolve("second.afp");

        new StatementAfpGenerator(SEED).generate(20, 4, first);
        new StatementAfpGenerator(SEED).generate(20, 4, second);

        assertArrayEquals(Files.readAllBytes(first), Files.readAllBytes(second));
    }

    @Test
    public void groupCountEqualsStatementCount() {
        List<StructuredField> fields = fields(new StatementDataGenerator(SEED).generate(25, 0));

        assertThat(fields).filteredOn(f -> f.type() == FieldType.BNG).hasSize(25);
        assertThat(fields).filteredOn(f -> f.type() == FieldType.ENG).hasSize(25);
    }

    @Test
    public void everyGroupHasAccountNumberNameAndZipTles() {
        List<Statement> statements = new StatementDataGenerator(SEED).generate(25, 0);

        List<Group> groups = groups(fields(statements));

        assertEquals("groups", statements.size(), groups.size());
        for (int i = 0; i < groups.size(); i++) {
            Statement statement = statements.get(i);
            assertEquals("group " + i + " TLEs", Map.of(
                    "accountNumber", statement.accountNumber(),
                    "name", statement.name(),
                    "zip", statement.zip()), groups.get(i).tles());
        }
    }

    @Test
    public void badAddressesBecomeAnEmptyNameOrAShortZipTle() {
        List<Group> groups = groups(fields(new StatementDataGenerator(SEED).generate(20, 4)));

        assertThat(groups).filteredOn(g -> g.tles().get("name").isEmpty()).hasSize(2);
        assertThat(groups).filteredOn(g -> g.tles().get("zip").length() == 4).hasSize(2);
        assertThat(groups).allSatisfy(g -> assertThat(g.tles()).containsOnlyKeys(
                "accountNumber", "name", "zip"));
    }

    @Test
    public void legacyTleNamesOptionWritesProductionStyleNames() throws IOException {
        List<Statement> statements = new StatementDataGenerator(SEED).generate(5, 0);
        ByteArrayOutputStream out = new ByteArrayOutputStream();

        StatementAfpGenerator.write(statements, StatementAfpGenerator.TleNames.LEGACY, out);

        List<Group> groups = groups(AfpReader.readAll(new ByteArrayInputStream(out.toByteArray())));
        for (int i = 0; i < groups.size(); i++) {
            Statement statement = statements.get(i);
            assertEquals("group " + i + " TLEs", Map.of(
                    "ACCT_NO", statement.accountNumber(),
                    "CUST_NAME", statement.name(),
                    "ZIP_CODE", statement.zip()), groups.get(i).tles());
        }
        // Only the names differ: the pages are the same as with the default names.
        assertEquals(groups(fields(statements)).stream().map(Group::pages).toList(),
                groups.stream().map(Group::pages).toList());
        assertEquals(StatementAfpGenerator.TleNames.LEGACY,
                StatementAfpGenerator.TleNames.named("legacy"));
        assertEquals(StatementAfpGenerator.TleNames.PROPERTY_NAMES,
                StatementAfpGenerator.TleNames.named("property"));
        assertThat(assertThrows(IllegalArgumentException.class,
                () -> StatementAfpGenerator.TleNames.named("LEGACY")).getMessage())
                .contains("'property' or 'legacy'");
    }

    @Test
    public void beginsAndEndsAreBalanced() {
        List<StructuredField> fields = fields(new StatementDataGenerator(SEED).generate(10, 2));

        Deque<StructuredField> open = new ArrayDeque<>();
        for (StructuredField field : fields) {
            if (field.isBegin()) {
                open.push(field);
            } else if (field.isEnd()) {
                assertThat(open).as("Begin for %s", field).isNotEmpty();
                assertEquals(field + " closes the innermost Begin",
                        open.pop().matchingEndId(), field.typeId());
            }
        }
        assertThat(open).as("unclosed Begins").isEmpty();
        assertEquals("first field", FieldType.BDT, fields.get(0).type());
        assertEquals("last field", FieldType.EDT, fields.get(fields.size() - 1).type());
    }

    @Test
    public void dumpFindsNoProblems() {
        byte[] afp = bytes(new StatementDataGenerator(SEED).generate(10, 2));
        StringBuilder out = new StringBuilder();

        int problems = new AfpDump().dump(new ByteArrayInputStream(afp), out);

        assertEquals(out.toString(), 0, problems);
    }

    @Test
    public void everyPageHasAnEnvironmentAndText() {
        List<StructuredField> fields = fields(new StatementDataGenerator(SEED).generate(3, 0));

        List<FieldType> page = new ArrayList<>();
        for (StructuredField field : fields) {
            if (field.type() == FieldType.BPG) {
                page.clear();
            }
            page.add(field.type());
            if (field.type() == FieldType.EPG) {
                assertEquals(List.of(FieldType.BPG, FieldType.BAG, FieldType.MCF, FieldType.PGD,
                        FieldType.PTD, FieldType.EAG, FieldType.BPT, FieldType.PTX, FieldType.EPT,
                        FieldType.EPG), page);
            }
        }
    }

    @Test
    public void pageTextIsTheLayoutsTextAtItsPositions() {
        Statement statement = new StatementDataGenerator(SEED).generate(1, 0).get(0);

        List<Placed> placed = PtocaText.decode(StatementAfpGenerator.pageText(statement, 1));

        List<Placed> expected = StatementLayout.lines(statement, 1).stream()
                .map(l -> new Placed(l.x() * 20, l.y() * 20, l.text())).toList();
        assertEquals(expected, placed);
    }

    @Test
    public void contentMatchesPdfGeneratorForSameSeed() throws IOException {
        Path pdf = tmp.getRoot().toPath().resolve("run.pdf");
        Path afp = tmp.getRoot().toPath().resolve("run.afp");
        new StatementPdfGenerator(SEED).generate(15, 4, pdf);
        new StatementAfpGenerator(SEED).generate(15, 4, afp);

        List<Group> groups = groups(AfpReader.readAll(Files.newInputStream(afp)));
        List<List<String>> pdfStatements = pdfStatements(pdf);

        assertEquals("statements", pdfStatements.size(), groups.size());
        for (int i = 0; i < groups.size(); i++) {
            Group group = groups.get(i);
            List<String> pages = pdfStatements.get(i);
            Map<String, String> tles = group.tles();
            assertEquals("statement " + i + " pages", pages.size(), group.pages().size());
            for (int p = 0; p < pages.size(); p++) {
                assertThat(pages.get(p)).as("PDF statement %d page %d", i, p + 1)
                        .contains(tles.get("accountNumber"));
                // PDFBox joins text on one baseline into a line, and the AFP writes each piece
                // separately, so compare the text in drawing order without the whitespace.
                assertEquals("statement " + i + " page " + (p + 1) + " text",
                        withoutWhitespace(pages.get(p)),
                        withoutWhitespace(String.join("", group.pages().get(p))));
            }
            assertThat(pages.get(0)).contains(tles.get("zip"));
            if (!tles.get("name").isEmpty()) {
                assertThat(pages.get(0)).contains(tles.get("name"));
            }
        }
    }

    // --- TrueType fonts --------------------------------------------------------------------------

    @Test
    public void embeddedTrueTypeRunCarriesASubsetOnceBeforeTheDocument() throws IOException {
        List<Statement> run = new StatementDataGenerator(SEED).generate(10, 2);
        TrueTypePageFont font = (TrueTypePageFont) FontChoice.EMBED.pageFont(run);

        List<StructuredField> fields = fields(run, font);

        List<FieldType> types = types(fields);
        int bdt = types.indexOf(FieldType.BDT);
        assertEquals("print file level resources",
                List.of(FieldType.BRG, FieldType.BRS, FieldType.BOC),
                types.subList(0, 3));
        assertEquals("then the font file, then the ends", List.of(FieldType.EOC, FieldType.ERS,
                FieldType.ERG), types.subList(bdt - 3, bdt));
        assertThat(types.subList(3, bdt - 3)).isNotEmpty().containsOnly(FieldType.OCD);
        assertThat(types).as("one resource group").containsOnlyOnce(FieldType.BRG);
        assertThat(font.fullName()).matches("[A-Z]{6}\\+Liberation Sans");
        assertThat(fields.get(1).data()).as("BRS names the subset")
                .containsSequence(font.fullName().getBytes(StandardCharsets.UTF_16BE));
    }

    @Test
    public void embeddedSubsetIsATrueTypeFontWithEveryCharacterOfTheRun() throws IOException {
        List<Statement> run = new StatementDataGenerator(SEED).generate(10, 2);
        PageFont font = FontChoice.EMBED.pageFont(run);

        ByteArrayOutputStream program = new ByteArrayOutputStream();
        fields(run, font).stream().filter(f -> f.type() == FieldType.OCD)
                .forEach(f -> program.writeBytes(f.data()));

        Set<Integer> characters = StatementAfpGenerator.characters(run);
        // "Account:", "Transaction" and the dates are on every statement, in any locale. (Not
        // '.': amounts use the default locale's decimal separator.)
        assertThat(characters).contains((int) 'A', (int) '0', (int) ':', (int) 'T');
        try (TrueTypeFont ttf = new TTFParser().parse(
                new RandomAccessReadBuffer(program.toByteArray()))) {
            for (int c : characters) {
                assertThat(ttf.getUnicodeCmapLookup().getGlyphId(c))
                        .as("glyph for U+%04X", c).isPositive();
            }
            assertEquals("a subset leaves out what the run doesn't use", 0,
                    ttf.getUnicodeCmapLookup().getGlyphId('\u00C6'));
            // The MDR and BRS name the font by its full name: the font must call itself that too.
            assertEquals("full name (ID 4) in the font file",
                    ((TrueTypePageFont) font).fullName(), ttf.getNaming().getName(4, 3, 1, 0x409));
            assertEquals("family name unchanged", "Liberation Sans",
                    ttf.getNaming().getName(1, 3, 1, 0x409));
        }
        assertThat(program.size()).as("a subset, not the 400 KB face").isLessThan(100_000);
    }

    @Test
    public void trueTypePagesMapTheFontWithAnMdrAndWriteUtf16Text() throws IOException {
        List<Statement> run = new StatementDataGenerator(SEED).generate(3, 0);
        TrueTypePageFont font = (TrueTypePageFont) FontChoice.EMBED.pageFont(run);

        List<StructuredField> fields = fields(run, font);

        List<FieldType> page = new ArrayList<>();
        for (StructuredField field : fields) {
            if (field.type() == FieldType.BPG) {
                page.clear();
            }
            page.add(field.type());
            if (field.type() == FieldType.MDR) {
                assertArrayEquals("MDR", DataObjectFont.mapDataResource(font.fullName(), 1,
                        StatementAfpGenerator.TRUETYPE_POINT_SIZE), field.data());
            }
            if (field.type() == FieldType.EPG) {
                assertEquals(List.of(FieldType.BPG, FieldType.BAG, FieldType.MDR, FieldType.PGD,
                        FieldType.PTD, FieldType.EAG, FieldType.BPT, FieldType.PTX, FieldType.EPT,
                        FieldType.EPG), page);
            }
        }
        Statement statement = run.get(0);
        List<Placed> expected = StatementLayout.lines(statement, 1).stream()
                .map(l -> new Placed(l.x() * 20, l.y() * 20, l.text())).toList();
        assertEquals(expected, PtocaText.decode(StatementAfpGenerator.pageText(statement, 1, font),
                StandardCharsets.UTF_16BE));
    }

    @Test
    public void referencedTrueTypeRunCarriesNoFontAndNamesTheInstalledFace() throws IOException {
        List<Statement> run = new StatementDataGenerator(SEED).generate(3, 0);
        TrueTypePageFont font = (TrueTypePageFont) FontChoice.REFERENCE.pageFont(run);

        List<StructuredField> fields = fields(run, font);

        assertEquals("full name from the font's name table", "Liberation Sans", font.fullName());
        assertEquals("first field", FieldType.BDT, fields.get(0).type());
        assertThat(types(fields)).doesNotContain(FieldType.BRG, FieldType.OCD, FieldType.MCF);
        assertThat(fields).filteredOn(f -> f.type() == FieldType.MDR)
                .hasSize(count(fields, FieldType.BPG))
                .allSatisfy(f -> assertArrayEquals(DataObjectFont.mapDataResource(
                        "Liberation Sans", 1, StatementAfpGenerator.TRUETYPE_POINT_SIZE),
                        f.data()));
    }

    @Test
    public void trueTypeRunsHaveTheSameStatementsAsTheCodedRun() throws IOException {
        List<Statement> run = new StatementDataGenerator(SEED).generate(12, 3);

        List<Group> coded = groups(fields(run));
        for (FontChoice choice : List.of(FontChoice.EMBED, FontChoice.REFERENCE)) {
            assertEquals(choice + " TLEs and page text", coded,
                    groups(fields(run, choice.pageFont(run)), StandardCharsets.UTF_16BE));
        }
    }

    @Test
    public void trueTypeRunsAreByteIdenticalForASeedAndDumpCleanly() throws IOException {
        for (FontChoice choice : List.of(FontChoice.EMBED, FontChoice.REFERENCE)) {
            Path first = tmp.getRoot().toPath().resolve(choice + "-1.afp");
            Path second = tmp.getRoot().toPath().resolve(choice + "-2.afp");
            new StatementAfpGenerator(SEED).generate(8, 2, TleNames.PROPERTY_NAMES, choice, first);
            new StatementAfpGenerator(SEED).generate(8, 2, TleNames.PROPERTY_NAMES, choice, second);

            assertArrayEquals(choice.toString(), Files.readAllBytes(first),
                    Files.readAllBytes(second));
            StringBuilder out = new StringBuilder();
            int problems = new AfpDump().dump(
                    new ByteArrayInputStream(Files.readAllBytes(first)), out);
            assertEquals(choice + ": " + out, 0, problems);
        }
    }

    @Test
    public void codedIsTheDefaultOfTheMethodsWithoutAFont() throws IOException {
        Path plain = tmp.getRoot().toPath().resolve("plain.afp");
        Path coded = tmp.getRoot().toPath().resolve("coded.afp");
        new StatementAfpGenerator(SEED).generate(5, 1, plain);
        new StatementAfpGenerator(SEED).generate(5, 1, TleNames.PROPERTY_NAMES, FontChoice.CODED,
                coded);

        assertArrayEquals(Files.readAllBytes(plain), Files.readAllBytes(coded));
    }

    @Test
    public void characterTheFontLacksFailsBeforeAnythingIsWritten() {
        // U+6F22 (a CJK ideograph) isn't in Liberation Sans: the run fails while the font is
        // chosen, before a resource group or a page is written, embedded or referenced.
        for (boolean embed : List.of(true, false)) {
            assertThat(assertThrows(IllegalArgumentException.class,
                    () -> LiberationSans.afpFont(embed, 10, Set.of((int) 'A', 0x6F22)))
                    .getMessage()).as("embed " + embed)
                    .contains("U+6F22").contains("Liberation Sans");
        }
    }

    @Test
    public void subsetTagsTellApartSetsTheOldHashConfused() {
        // 31 * 192 + 255 == 31 * 193 + 224: the polynomial tag gives both the same name.
        Set<Integer> first = Set.of(192, 255);
        Set<Integer> second = Set.of(193, 224);
        assertEquals("the PDF's tag collides",
                LiberationSans.tag(LiberationSans.Face.REGULAR, first),
                LiberationSans.tag(LiberationSans.Face.REGULAR, second));

        String a = LiberationSans.subsetTag(LiberationSans.Face.REGULAR, first);
        String b = LiberationSans.subsetTag(LiberationSans.Face.REGULAR, second);

        assertThat(a).as("AFP tags differ").isNotEqualTo(b).matches("[A-Z]{6}");
        assertEquals("same set, same tag", a,
                LiberationSans.subsetTag(LiberationSans.Face.REGULAR, Set.of(255, 192)));
    }

    @Test
    public void fontOptionNamesTheChoices() {
        assertEquals(FontChoice.EMBED, FontChoice.named("embed"));
        assertEquals(FontChoice.REFERENCE, FontChoice.named("reference"));
        assertEquals(FontChoice.CODED, FontChoice.named("coded"));
        assertThat(assertThrows(IllegalArgumentException.class,
                () -> FontChoice.named("ttf")).getMessage())
                .contains("'embed', 'reference' or 'coded'");
    }

    private static int count(List<StructuredField> fields, FieldType type) {
        return (int) fields.stream().filter(f -> f.type() == type).count();
    }

    // --- helpers -------------------------------------------------------------------------------

    /** A page group as read back: its TLEs, and the text of each page in PTOCA order. */
    private record Group(Map<String, String> tles, List<List<String>> pages) {
    }

    record Placed(int x, int y, String text) {
    }

    private static byte[] bytes(List<Statement> statements) {
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        try {
            StatementAfpGenerator.write(statements, out);
        } catch (IOException e) {
            throw new AssertionError(e);
        }
        return out.toByteArray();
    }

    private static List<StructuredField> fields(List<Statement> statements) {
        return AfpReader.readAll(new ByteArrayInputStream(bytes(statements)));
    }

    private static List<StructuredField> fields(List<Statement> statements, PageFont font) {
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        try {
            StatementAfpGenerator.write(statements, TleNames.PROPERTY_NAMES, font, out);
        } catch (IOException e) {
            throw new AssertionError(e);
        }
        return AfpReader.readAll(new ByteArrayInputStream(out.toByteArray()));
    }

    private static List<FieldType> types(List<StructuredField> fields) {
        return fields.stream().map(StructuredField::type).toList();
    }

    private static List<Group> groups(List<StructuredField> fields) {
        return groups(fields, Ebcdic.IBM037);
    }

    private static List<Group> groups(List<StructuredField> fields, Charset text) {
        List<Group> groups = new ArrayList<>();
        Map<String, String> tles = null;
        List<List<String>> pages = null;
        for (StructuredField field : fields) {
            switch (field.type()) {
                case BNG -> {
                    tles = new LinkedHashMap<>();
                    pages = new ArrayList<>();
                }
                case TLE -> {
                    Tle tle = TleDecoder.decode(field);
                    assertTrue("duplicate TLE " + tle.name(),
                            tles.put(tle.name(), tle.value()) == null);
                }
                case PTX -> pages.add(PtocaText.decode(field.data(), text).stream()
                        .map(Placed::text).toList());
                case ENG -> groups.add(new Group(tles, pages));
                default -> {
                }
            }
        }
        return groups;
    }

    /** The PDF's text, one string per page, grouped into statements by "Page 1 of". */
    private static List<List<String>> pdfStatements(Path pdf) throws IOException {
        List<List<String>> statements = new ArrayList<>();
        try (PDDocument doc = Loader.loadPDF(pdf.toFile())) {
            PDFTextStripper stripper = new PDFTextStripper();
            for (int p = 1; p <= doc.getNumberOfPages(); p++) {
                stripper.setStartPage(p);
                stripper.setEndPage(p);
                String text = stripper.getText(doc);
                Matcher page = Pattern.compile("Page (\\d+) of \\d+").matcher(text);
                assertTrue("page " + p + " has a page number", page.find());
                if (page.group(1).equals("1")) {
                    statements.add(new ArrayList<>());
                }
                statements.get(statements.size() - 1).add(text);
            }
        }
        return statements;
    }

    private static String withoutWhitespace(String text) {
        return text.replaceAll("\\s+", "");
    }

    /** Decodes the PTOCA this generator writes: SCFL, then AMB/AMI/TRN chains. */
    static final class PtocaText {

        static List<Placed> decode(byte[] ptx) {
            return decode(ptx, Ebcdic.IBM037);
        }

        /** As {@link #decode(byte[])}, with the TRN text in {@code text}. */
        static List<Placed> decode(byte[] ptx, Charset text) {
            List<Placed> placed = new ArrayList<>();
            int x = 0;
            int y = 0;
            int i = 0;
            boolean chained = false;
            while (i < ptx.length) {
                if (!chained) {
                    assertEquals("escape at " + i, 0x2B, ptx[i] & 0xFF);
                    assertEquals("escape at " + (i + 1), 0xD3, ptx[i + 1] & 0xFF);
                    i += 2;
                }
                int length = ptx[i] & 0xFF;
                int type = ptx[i + 1] & 0xFF;
                chained = (type & 1) == 1;
                switch (type & 0xFE) {
                    case 0xF0 -> assertEquals("font local ID", 1, ptx[i + 2]);
                    case 0xD2 -> y = ((ptx[i + 2] & 0xFF) << 8) | (ptx[i + 3] & 0xFF);
                    case 0xC6 -> x = ((ptx[i + 2] & 0xFF) << 8) | (ptx[i + 3] & 0xFF);
                    case 0xDA -> placed.add(new Placed(x, y,
                            Ebcdic.decode(ptx, i + 2, length - 2, text)));
                    default -> throw new AssertionError(String.format(
                            "unexpected control sequence %02X at %d", type, i));
                }
                i += length;
            }
            assertTrue("the last control sequence ends its chain", !chained);
            return placed;
        }
    }
}
