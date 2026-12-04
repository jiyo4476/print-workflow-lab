package dev.yjimmy.printlab.steps;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.within;
import static org.junit.Assert.assertThrows;

import dev.yjimmy.printlab.testsupport.TestJobs;
import dev.yjimmy.printlab.workflow.Document;
import dev.yjimmy.printlab.workflow.Job;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import org.apache.pdfbox.Loader;
import org.apache.pdfbox.pdmodel.PDDocument;
import org.apache.pdfbox.pdmodel.PDPage;
import org.apache.pdfbox.pdmodel.PDPageContentStream;
import org.apache.pdfbox.pdmodel.font.PDType1Font;
import org.apache.pdfbox.pdmodel.font.Standard14Fonts;
import org.apache.pdfbox.text.PDFTextStripper;
import org.apache.pdfbox.text.TextPosition;
import org.junit.Before;
import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;

public class MarkReprintStepTest {

    @Rule
    public TemporaryFolder folder = new TemporaryFolder();

    private Path tmp;
    private Job job;

    @Before
    public void setUp() throws Exception {
        tmp = folder.getRoot().toPath();
        job = TestJobs.newJob(tmp, tmp.resolve("in.pdf"));
    }

    /** Writes a PDF with {@code pages} pages, each with the text "statement body". */
    static Path pdf(Path file, int pages) throws IOException {
        try (PDDocument doc = new PDDocument()) {
            for (int i = 0; i < pages; i++) {
                PDPage page = new PDPage();
                doc.addPage(page);
                try (PDPageContentStream content = new PDPageContentStream(doc, page)) {
                    content.beginText();
                    content.setFont(new PDType1Font(Standard14Fonts.FontName.HELVETICA), 12);
                    content.newLineAtOffset(72, 600);
                    content.showText("statement body");
                    content.endText();
                }
            }
            doc.save(file.toFile());
        }
        return file;
    }

    /** The text of each page of the PDF, in order. */
    static String[] pageTexts(Path file) throws IOException {
        try (PDDocument doc = Loader.loadPDF(file.toFile())) {
            String[] texts = new String[doc.getNumberOfPages()];
            for (int page = 1; page <= texts.length; page++) {
                PDFTextStripper stripper = new PDFTextStripper();
                stripper.setStartPage(page);
                stripper.setEndPage(page);
                texts[page - 1] = stripper.getText(doc);
            }
            return texts;
        }
    }

    private static int count(String text, String word) {
        return text.split(word, -1).length - 1;
    }

    @Test
    public void markIsOnEveryPageAndTheOriginalTextIsKept() throws Exception {
        job.documents().add(new Document(1, pdf(tmp.resolve("a.pdf"), 3), Map.of(), 1));

        new MarkReprintStep(Map.of()).execute(job);

        String[] pages = pageTexts(job.documents().get(0).file());
        assertThat(pages).hasSize(3);
        for (String page : pages) {
            assertThat(count(page, "REPRINT")).as("one mark per page").isEqualTo(1);
            assertThat(page).contains("statement body");
        }
    }

    @Test
    public void overlayStyleDoesNotMoveThePdfMark() throws Exception {
        Path original = pdf(tmp.resolve("a.pdf"), 1);
        job.documents().add(new Document(1, original, Map.of(), 1));
        new MarkReprintStep(Map.of()).execute(job);
        float[] byDefault = markStart(job.documents().get(0).file());
        assertThat(byDefault[0]).as("x, right-aligned: 8.5 in page less 2.5 in")
                .isCloseTo(432f, within(0.1f));
        assertThat(byDefault[1]).as("baseline, 0.2 inch plus the 12 pt size down")
                .isCloseTo(26.4f, within(0.1f));
        job.documents().set(0, new Document(1, original, Map.of(), 1));

        new MarkReprintStep(Map.<String, Object>of("mark", "overlay")).execute(job);

        assertThat(markStart(job.documents().get(0).file())).containsExactly(byDefault);
    }

    @Test
    public void explicitPositionPlacesThePdfMarkWhateverTheStyle() throws Exception {
        job.documents().add(new Document(1, pdf(tmp.resolve("a.pdf"), 1), Map.of(), 1));

        new MarkReprintStep(Map.<String, Object>of("mark", "overlay",
                "position", List.of("2", "3"))).execute(job);

        float[] start = markStart(job.documents().get(0).file());
        assertThat(start[0]).as("x, 2 inches in").isCloseTo(144f, within(0.1f));
        assertThat(start[1]).as("baseline, 3 inches plus the 12 pt size down")
                .isCloseTo(228f, within(0.1f));
    }

    /** Where the mark's first glyph starts: x and baseline y in points from the top-left. */
    private static float[] markStart(Path file) throws IOException {
        List<float[]> starts = new ArrayList<>();
        try (PDDocument doc = Loader.loadPDF(file.toFile())) {
            new PDFTextStripper() {
                @Override
                protected void writeString(String text, List<TextPosition> positions) {
                    if (text.startsWith("REPRINT")) {
                        starts.add(new float[] {positions.get(0).getXDirAdj(),
                                positions.get(0).getYDirAdj()});
                    }
                }
            }.getText(doc);
        }
        assertThat(starts).as("one mark").hasSize(1);
        return starts.get(0);
    }

    @Test
    public void markingAgainDoesNotStampTheDocumentTwice() throws Exception {
        job.documents().add(new Document(1, pdf(tmp.resolve("a.pdf"), 2), Map.of(), 1));
        MarkReprintStep step = new MarkReprintStep(Map.of());
        step.execute(job);
        Path once = job.documents().get(0).file();

        step.execute(job);

        assertThat(job.documents().get(0).file()).as("the marked copy is not replaced")
                .isEqualTo(once);
        assertThat(pageTexts(once)[0]).containsOnlyOnce("REPRINT");
    }

    @Test
    public void theOriginalFileIsNotWrittenOver() throws Exception {
        Path original = pdf(tmp.resolve("a.pdf"), 1);
        byte[] before = Files.readAllBytes(original);
        job.documents().add(new Document(1, original, Map.of(), 1));

        new MarkReprintStep(Map.of()).execute(job);

        assertThat(Files.readAllBytes(original)).isEqualTo(before);
        assertThat(job.documents().get(0).file()).isNotEqualTo(original);
    }

    @Test
    public void afpDocumentIsMarkedWithTheReprintTleAndAPagePerMark() throws Exception {
        Path afp = afpFile(tmp.resolve("a.afp"));
        byte[] original = Files.readAllBytes(afp);
        job.documents().add(new Document(1, afp, Map.of(), 1));
        job.properties().put("parentJobId", "job-parent");

        new MarkReprintStep(Map.of()).execute(job);

        Path marked = job.documents().get(0).file();
        assertThat(marked).isNotEqualTo(afp);
        assertThat(Files.readAllBytes(afp)).as("the original is not written over")
                .isEqualTo(original);
        assertThat(job.documents().get(0).property("reprintMarked")).isEqualTo("yes");
        assertThat(marked.getFileName().toString()).endsWith(".afp");
        long reprintTles = reprintTles(Files.readAllBytes(marked));
        assertThat(reprintTles).isEqualTo(1);
    }

    @Test
    public void afpDocumentWithOverlayStyleGetsTheReprintOverlayOnEveryPage() throws Exception {
        Path afp = afpFile(tmp.resolve("a.afp"));
        job.documents().add(new Document(1, afp, Map.of(), 1));
        job.properties().put("parentJobId", "job-parent");

        new MarkReprintStep(Map.<String, Object>of("mark", "overlay")).execute(job);

        byte[] marked = Files.readAllBytes(job.documents().get(0).file());
        List<dev.yjimmy.printlab.afp.StructuredField> fields = new ArrayList<>();
        try (dev.yjimmy.printlab.afp.AfpReader reader = new dev.yjimmy.printlab.afp.AfpReader(
                new java.io.ByteArrayInputStream(marked))) {
            reader.forEachRemaining(fields::add);
        }
        long pages = fields.stream()
                .filter(f -> f.type() == dev.yjimmy.printlab.afp.FieldType.BPG).count();
        long includes = fields.stream()
                .filter(f -> f.type() == dev.yjimmy.printlab.afp.FieldType.IPO
                        && dev.yjimmy.printlab.afp.OverlayWriter.isReprintName(f.data()))
                .count();
        assertThat(pages).isGreaterThan(0);
        assertThat(includes).as("overlay includes, one per page").isEqualTo(pages);
        assertThat(fields.stream().filter(f -> f.type() == dev.yjimmy.printlab.afp.FieldType.MPO)
                .count()).as("overlay maps, one per page").isEqualTo(pages);
        assertThat(fields.stream().filter(f -> f.type() == dev.yjimmy.printlab.afp.FieldType.BMO
                && dev.yjimmy.printlab.afp.OverlayWriter.isReprintName(f.data())).count())
                .as("overlay definitions").isEqualTo(1);
    }

    @Test
    public void overlayStyleWithExplicitPositionUsesIt() throws Exception {
        Path afp = afpFile(tmp.resolve("a.afp"));
        job.documents().add(new Document(1, afp, Map.of(), 1));
        job.properties().put("parentJobId", "job-parent");

        new MarkReprintStep(Map.<String, Object>of("mark", "overlay",
                "position", List.of("2", "3"))).execute(job);

        byte[] marked = Files.readAllBytes(job.documents().get(0).file());
        dev.yjimmy.printlab.afp.OverlayWriter.Placement placement = firstPlacement(marked);
        assertThat(placement.x()).as("x, 2 inches in").isEqualTo(2880);
        assertThat(placement.y()).as("y, 3 inches down").isEqualTo(4320);
    }

    @Test
    public void afpTextStyleWithoutPositionUsesTheRightAlignedDefault() throws Exception {
        Path afp = afpFile(tmp.resolve("a.afp"));
        job.documents().add(new Document(1, afp, Map.of(), 1));
        job.properties().put("parentJobId", "job-parent");
        java.io.ByteArrayOutputStream expected = new java.io.ByteArrayOutputStream();
        try (java.io.InputStream in = Files.newInputStream(afp)) {
            dev.yjimmy.printlab.afp.AfpReprintMark.mark(in, expected, "job-parent", "REPRINT",
                    dev.yjimmy.printlab.afp.AfpReprintMark.Position.DEFAULT,
                    dev.yjimmy.printlab.afp.AfpReprintMark.Style.TEXT);
        }

        new MarkReprintStep(Map.of()).execute(job);

        assertThat(Files.readAllBytes(job.documents().get(0).file()))
                .as("the text mark at Position.DEFAULT, not the overlay default")
                .isEqualTo(expected.toByteArray());
    }

    @Test
    public void unknownMarkStyleFailsAtLoad() {
        IllegalArgumentException e = assertThrows(IllegalArgumentException.class,
                () -> new MarkReprintStep(Map.<String, Object>of("mark", "stamp")));

        assertThat(e.getMessage()).contains("'mark' must be 'text' or 'overlay'")
                .contains("stamp");
    }

    /** The placement of the first IPO in the AFP bytes. */
    private static dev.yjimmy.printlab.afp.OverlayWriter.Placement firstPlacement(byte[] afp)
            throws IOException {
        try (dev.yjimmy.printlab.afp.AfpReader reader = new dev.yjimmy.printlab.afp.AfpReader(
                new java.io.ByteArrayInputStream(afp))) {
            while (reader.hasNext()) {
                dev.yjimmy.printlab.afp.StructuredField field = reader.next();
                if (field.type() == dev.yjimmy.printlab.afp.FieldType.IPO) {
                    return dev.yjimmy.printlab.afp.OverlayWriter.readIncludePageOverlay(
                            field.data());
                }
            }
        }
        throw new AssertionError("no IPO in the document");
    }

    @Test
    public void overlayStyleWithoutPositionPlacesTheOverlayOneInchFromTopLeft() throws Exception {
        Path afp = afpFile(tmp.resolve("a.afp"));
        job.documents().add(new Document(1, afp, Map.of(), 1));
        job.properties().put("parentJobId", "job-parent");

        new MarkReprintStep(Map.<String, Object>of("mark", "overlay")).execute(job);

        byte[] marked = Files.readAllBytes(job.documents().get(0).file());
        dev.yjimmy.printlab.afp.OverlayWriter.Placement placement = null;
        try (dev.yjimmy.printlab.afp.AfpReader reader = new dev.yjimmy.printlab.afp.AfpReader(
                new java.io.ByteArrayInputStream(marked))) {
            while (reader.hasNext() && placement == null) {
                dev.yjimmy.printlab.afp.StructuredField field = reader.next();
                if (field.type() == dev.yjimmy.printlab.afp.FieldType.IPO) {
                    placement = dev.yjimmy.printlab.afp.OverlayWriter
                            .readIncludePageOverlay(field.data());
                }
            }
        }
        assertThat(placement).isNotNull();
        assertThat(placement.x()).as("x, 1 inch in at 1440 units per inch").isEqualTo(1440);
        assertThat(placement.y()).as("y, 1 inch down").isEqualTo(1440);
    }

    @Test
    public void markingAfpAgainDoesNotMarkItTwice() throws Exception {
        job.documents().add(new Document(1, afpFile(tmp.resolve("a.afp")), Map.of(), 1));
        job.properties().put("parentJobId", "job-parent");
        MarkReprintStep step = new MarkReprintStep(Map.of());
        step.execute(job);
        Path once = job.documents().get(0).file();

        step.execute(job);

        assertThat(job.documents().get(0).file()).isEqualTo(once);
    }

    @Test
    public void afpReprintWithoutAParentJobFails() throws Exception {
        job.documents().add(new Document(1, afpFile(tmp.resolve("a.afp")), Map.of(), 1));

        IllegalStateException e = assertThrows(IllegalStateException.class,
                () -> new MarkReprintStep(Map.of()).execute(job));

        assertThat(e.getMessage()).contains("parent");
    }

    @Test
    public void documentThatIsNeitherPdfNorAfpIsRefused() throws Exception {
        job.documents().add(new Document(1, Files.writeString(tmp.resolve("a.txt"), "x"),
                Map.of(), 1));

        assertThrows(IllegalStateException.class,
                () -> new MarkReprintStep(Map.of()).execute(job));
    }

    /** How many Reprint TLEs the AFP bytes hold. */
    private static long reprintTles(byte[] afp) throws java.io.IOException {
        long count = 0;
        try (dev.yjimmy.printlab.afp.AfpReader reader = new dev.yjimmy.printlab.afp.AfpReader(
                new java.io.ByteArrayInputStream(afp))) {
            while (reader.hasNext()) {
                var field = reader.next();
                if (field.type() == dev.yjimmy.printlab.afp.FieldType.TLE
                        && dev.yjimmy.printlab.afp.TleDecoder.decode(field).name()
                                .equals("Reprint")) {
                    count++;
                }
            }
        }
        return count;
    }

    /** A one-statement AFP document, as the generator writes it. */
    private static Path afpFile(Path file) throws IOException {
        try (java.io.OutputStream out = Files.newOutputStream(file)) {
            dev.yjimmy.printlab.testdata.StatementAfpGenerator.write(
                    new dev.yjimmy.printlab.testdata.StatementDataGenerator(5).generate(1, 0), out);
        }
        return file;
    }

    @Test
    public void positionMustBeFiniteNumbers() {
        for (String bad : List.of("NaN", "Infinity", "-Infinity")) {
            IllegalArgumentException e = assertThrows(bad, IllegalArgumentException.class,
                    () -> new MarkReprintStep(Map.<String, Object>of("position",
                            List.of("1", bad))));
            assertThat(e.getMessage()).contains("'position'").contains("finite").contains(bad);
        }
        assertThrows(IllegalArgumentException.class,
                () -> new MarkReprintStep(Map.<String, Object>of("position",
                        List.of("NaN", "1"))));
    }

    @Test
    public void pdfMarkOffThePageFailsTheJobAndLeavesNoMarkedCopy() throws Exception {
        Path original = pdf(tmp.resolve("a.pdf"), 2);
        byte[] before = Files.readAllBytes(original);
        job.documents().add(new Document(1, original, Map.of(), 1));

        for (List<String> position : List.of(List.of("100", "1"), List.of("1", "100"))) {
            IllegalStateException e = assertThrows(IllegalStateException.class,
                    () -> new MarkReprintStep(Map.<String, Object>of("position", position))
                            .execute(job));

            assertThat(e.getMessage()).contains("falls off the page").contains("page 1")
                    .contains("document 1");
        }

        assertThat(job.documents().get(0).file()).as("the document is unchanged")
                .isEqualTo(original);
        assertThat(Files.readAllBytes(original)).isEqualTo(before);
        Path reprint = job.workDir().resolve("reprint");
        if (Files.exists(reprint)) {
            try (var files = Files.list(reprint)) {
                assertThat(files.toList()).as("no marked copy is left behind").isEmpty();
            }
        }
    }

    @Test
    public void pdfMarkOnTheSecondPageOffTheCropBoxFailsNamingThatPage() throws Exception {
        Path file = tmp.resolve("narrow.pdf");
        try (PDDocument doc = new PDDocument()) {
            doc.addPage(new PDPage());
            PDPage small = new PDPage();
            small.setCropBox(new org.apache.pdfbox.pdmodel.common.PDRectangle(200, 200));
            doc.addPage(small);
            doc.save(file.toFile());
        }
        job.documents().add(new Document(1, file, Map.of(), 1));

        IllegalStateException e = assertThrows(IllegalStateException.class,
                () -> new MarkReprintStep(Map.<String, Object>of("position",
                        List.of("4", "1"))).execute(job));

        assertThat(e.getMessage()).contains("page 2");
    }

    @Test
    public void pdfMarkAtTheDefaultAndInsideThePageStillWorks() throws Exception {
        job.documents().add(new Document(1, pdf(tmp.resolve("a.pdf"), 1), Map.of(), 1));
        job.documents().add(new Document(2, pdf(tmp.resolve("b.pdf"), 1), Map.of(), 2));

        new MarkReprintStep(Map.of()).execute(job);
        new MarkReprintStep(Map.<String, Object>of("position", List.of("1", "1")))
                .execute(job);

        assertThat(pageTexts(job.documents().get(0).file())[0]).containsOnlyOnce("REPRINT");
        assertThat(pageTexts(job.documents().get(1).file())[0]).containsOnlyOnce("REPRINT");
    }

    /** A one-page PDF {@code points} wide and high. */
    private static Path squarePdf(Path file, float points) throws IOException {
        try (PDDocument doc = new PDDocument()) {
            PDPage page = new PDPage();
            page.setCropBox(new org.apache.pdfbox.pdmodel.common.PDRectangle(points, points));
            doc.addPage(page);
            doc.save(file.toFile());
        }
        return file;
    }

    @Test
    public void defaultPositionOnAPageTooNarrowForItFailsSayingSo() throws Exception {
        job.documents().add(new Document(1, squarePdf(tmp.resolve("a.pdf"), 100), Map.of(), 1));

        IllegalStateException e = assertThrows(IllegalStateException.class,
                () -> new MarkReprintStep(Map.of()).execute(job));

        assertThat(e.getMessage()).contains("default position").contains("falls off the page");
    }

    @Test
    public void markStartingOnTheRightOrBottomEdgeIsOffThePage() throws Exception {
        job.documents().add(new Document(1, squarePdf(tmp.resolve("a.pdf"), 72), Map.of(), 1));

        for (List<String> position : List.of(List.of("1", "0.5"), List.of("0.5", "1"))) {
            IllegalStateException e = assertThrows(position.toString(),
                    IllegalStateException.class,
                    () -> new MarkReprintStep(Map.<String, Object>of("position", position))
                            .execute(job));

            assertThat(e.getMessage()).contains("falls off the page")
                    .doesNotContain("default position");
        }
    }

    @Test
    public void markStartingJustInsideTheEdgesIsAccepted() throws Exception {
        Path original = squarePdf(tmp.resolve("a.pdf"), 72);
        job.documents().add(new Document(1, original, Map.of(), 1));

        new MarkReprintStep(Map.<String, Object>of("position", List.of("0.99", "0.99")))
                .execute(job);

        assertThat(job.documents().get(0).file()).isNotEqualTo(original);
    }

    @Test
    public void failureOnALaterDocumentLeavesNoCopyOfAnEarlierOne() throws Exception {
        Path first = pdf(tmp.resolve("a.pdf"), 1);
        job.documents().add(new Document(1, first, Map.of(), 1));
        job.documents().add(new Document(2, squarePdf(tmp.resolve("b.pdf"), 200), Map.of(), 2));

        IllegalStateException e = assertThrows(IllegalStateException.class,
                () -> new MarkReprintStep(Map.<String, Object>of("position",
                        List.of("4", "1"))).execute(job));

        assertThat(e.getMessage()).contains("document 2");
        assertThat(job.documents().get(0).file()).isEqualTo(first);
        try (var files = Files.list(job.workDir().resolve("reprint"))) {
            assertThat(files.toList()).as("no marked copy is left behind").isEmpty();
        }
    }

    @Test
    public void positionMustBeTwoNonNegativeNumbers() {
        assertThrows(IllegalArgumentException.class,
                () -> new MarkReprintStep(Map.<String, Object>of("position", List.of("1"))));
        assertThrows(IllegalArgumentException.class,
                () -> new MarkReprintStep(Map.<String, Object>of("position", List.of("-1", "4"))));
    }
}
