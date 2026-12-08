package dev.yjimmy.printlab.steps;

import org.junit.rules.TemporaryFolder;
import org.junit.Rule;
import org.apache.pdfbox.Loader;
import org.apache.pdfbox.cos.COSName;
import org.apache.pdfbox.pdmodel.PDDocument;
import org.apache.pdfbox.pdmodel.PDPage;
import org.apache.pdfbox.pdmodel.common.PDRectangle;
import org.apache.pdfbox.pdmodel.interactive.annotation.PDAnnotationLink;
import org.apache.pdfbox.pdmodel.interactive.documentnavigation.destination.PDPageFitDestination;
import dev.yjimmy.printlab.testdata.StatementDataGenerator;
import dev.yjimmy.printlab.testdata.StatementPdfGenerator;
import java.nio.file.Path;
import dev.yjimmy.printlab.workflow.Job;
import dev.yjimmy.printlab.testsupport.TestJobs;
import java.nio.file.Files;
import java.nio.charset.StandardCharsets;
import dev.yjimmy.printlab.testsupport.PdfBytes;
import dev.yjimmy.printlab.testdata.StatementPdfGenerator;
import static org.assertj.core.api.Assertions.assertThat;
import static org.junit.Assert.assertThrows;

import java.util.List;
import java.util.Map;
import org.junit.Test;

/**
 * Config validation and edge cases. Splitting real PDFs is covered end to end by
 * {@code StatementWorkflowTest}.
 */
public class SplitPdfStepTest {

    private static final List<Integer> RECT = List.of(0, 0, 100, 20);

    @Rule
    public TemporaryFolder folder = new TemporaryFolder();

    @Test
    public void validConfigIsAccepted() {
        new SplitPdfStep(Map.of("splitOn", "account",
                "regions", Map.of("account", RECT, "zip", List.of("1.5", "2", "3", "4"))));
    }

    @Test
    public void splitOnMustBeOneOfTheRegions() {
        IllegalArgumentException e = assertThrows(IllegalArgumentException.class,
                () -> new SplitPdfStep(Map.of("splitOn", "account",
                        "regions", Map.of("zip", RECT))));

        assertThat(e.getMessage()).contains("splitOn 'account' must also be a region");
    }

    @Test
    public void regionMustBeFourNumbers() {
        for (Object bad : new Object[] {List.of(0, 0, 100), List.of(0, 0, 100, 20, 5), "0,0,1,1"}) {
            IllegalArgumentException e = assertThrows(String.valueOf(bad),
                    IllegalArgumentException.class, () -> new SplitPdfStep(Map.of(
                            "splitOn", "account", "regions", Map.of("account", bad))));

            assertThat(e.getMessage()).contains("Region 'account' must be [x, y, width, height]");
        }
    }

    @Test
    public void missingParamsAreNamed() {
        assertThat(assertThrows(IllegalArgumentException.class,
                () -> new SplitPdfStep(Map.of("regions", Map.of("a", RECT)))).getMessage())
                .contains("'splitOn'");
        assertThat(assertThrows(IllegalArgumentException.class,
                () -> new SplitPdfStep(Map.of("splitOn", "a"))).getMessage())
                .contains("'regions'");
    }

    @Test
    public void aPdfWithNoPagesFailsTheStep() throws Exception {
        Path tmp = folder.getRoot().toPath();
        Path input = tmp.resolve("empty.pdf");
        try (PDDocument doc = new PDDocument()) {
            doc.save(input.toFile());
        }
        Job job = TestJobs.newJob(tmp, input);
        SplitPdfStep step = new SplitPdfStep(Map.of("splitOn", "a", "regions", Map.of("a", RECT)));

        IllegalStateException e = assertThrows(IllegalStateException.class,
                () -> step.execute(job));

        assertThat(e.getMessage()).contains("no pages");
        assertThat(job.documents()).isEmpty();
    }

    @Test
    public void aPasswordProtectedPdfFailsWithAPlainMessage() throws Exception {
        Path tmp = folder.getRoot().toPath();
        Path input = tmp.resolve("encrypted.pdf");
        StatementPdfGenerator.write(new StatementDataGenerator(42).generate(2, 0), input, false,
                new StatementPdfGenerator.Defects(false, true, false));
        Job job = TestJobs.newJob(tmp, input);

        IllegalStateException e = assertThrows(IllegalStateException.class,
                () -> byAccountNumber().execute(job));

        assertThat(e.getMessage()).isEqualTo("The input file is encrypted, so it cannot be printed"
                + " as supplied: it needs a password to open, so SplitPdf can't split it");
        assertThat(job.documents()).isEmpty();
    }

    // Pages must not carry the rest of the source file into the output.

    private static SplitPdfStep byAccountNumber() {
        return new SplitPdfStep(Map.of("splitOn", "accountNumber",
                "regions", Map.of("accountNumber", List.of(395, 28, 130, 18))));
    }

    /** True if {@code document} (an output file) has no DPart entries or link annotations. */
    private static void assertSelfContained(Path file) throws Exception {
        try (PDDocument output = Loader.loadPDF(file.toFile())) {
            for (PDPage page : output.getPages()) {
                assertThat(page.getCOSObject().containsKey(COSName.getPDFName("DPart")))
                        .as("page /DPart in " + file.getFileName()).isFalse();
                assertThat(page.getAnnotations())
                        .as("annotations in " + file.getFileName()).isEmpty();
            }
            // A few pages are a few dozen objects; other pages reached through a back-pointer
            // would bring hundreds.
            assertThat(output.getDocument().getXrefTable().size())
                    .as("objects in " + file.getFileName()).isLessThan(60);
        }
    }

    @Test
    public void outputDocumentsDoNotCarryTheDocumentPartTree() throws Exception {
        Path tmp = folder.getRoot().toPath();
        Path input = tmp.resolve("run.pdf");
        StatementPdfGenerator.write(new StatementDataGenerator(9).generate(40, 0), input, true);
        Job job = TestJobs.newJob(tmp, input);

        byAccountNumber().execute(job);

        assertThat(job.documents()).hasSize(40);
        for (var document : job.documents()) {
            assertSelfContained(document.file());
        }
    }

    @Test
    public void linkAnnotationsDoNotDragOtherPagesIntoTheOutput() throws Exception {
        Path tmp = folder.getRoot().toPath();
        Path plain = tmp.resolve("plain.pdf");
        StatementPdfGenerator.write(new StatementDataGenerator(9).generate(40, 0), plain);
        Path input = tmp.resolve("linked.pdf");
        try (PDDocument document = Loader.loadPDF(plain.toFile())) {
            PDPage last = document.getPage(document.getNumberOfPages() - 1);
            for (PDPage page : document.getPages()) {
                // A link to the last page: through its /Parent it reaches every page of the file.
                PDAnnotationLink link = new PDAnnotationLink();
                link.setRectangle(new PDRectangle(10, 10, 50, 20));
                PDPageFitDestination destination = new PDPageFitDestination();
                destination.setPage(last);
                link.setDestination(destination);
                page.setAnnotations(List.of(link));
            }
            document.save(input.toFile());
        }
        Job job = TestJobs.newJob(tmp, input);

        byAccountNumber().execute(job);

        assertThat(job.documents()).hasSize(40);
        for (var document : job.documents()) {
            assertSelfContained(document.file());
        }
    }

    /**
     * Annotations a split keeps (notes, form widgets) point back at their page through /P, and a
     * widget reaches its field's other widgets through /Parent. Each output must still hold only
     * its own page: no other page object, and none of the other pages' text.
     */
    @Test
    public void keptAnnotationsDoNotDragOtherPagesIntoTheOutput() throws Exception {
        Path tmp = folder.getRoot().toPath();
        Path input = tmp.resolve("annotated.pdf");
        PdfBytes pdf = new PdfBytes("1.4")
                .object(1, "<< /Type /Catalog /Pages 2 0 R /AcroForm << /Fields [20 0 R] >> >>")
                .object(2, "<< /Type /Pages /Kids [3 0 R 4 0 R 5 0 R] /Count 3 >>")
                .object(9, "<< /Type /Font /Subtype /Type1 /BaseFont /Helvetica >>")
                .object(20, "<< /FT /Tx /T (signature) /Kids [21 0 R 22 0 R 23 0 R] >>");
        for (int i = 0; i < 3; i++) {
            int page = 3 + i;
            int content = 6 + i;
            int note = 10 + i;
            int widget = 21 + i;
            pdf.object(page, "<< /Type /Page /Parent 2 0 R /MediaBox [0 0 612 792] /Contents "
                    + content + " 0 R /Resources << /Font << /F1 9 0 R >> >> /Annots [" + note
                    + " 0 R " + widget + " 0 R] >>")
                    .stream(content, "", ("BT /F1 12 Tf 10 770 Td (SECRET-" + (i + 1) + ") Tj ET")
                            .getBytes(StandardCharsets.US_ASCII))
                    .object(note, "<< /Type /Annot /Subtype /Text /Rect [10 10 30 30]"
                            + " /Contents (note " + (i + 1) + ") /P " + page + " 0 R >>")
                    .object(widget, "<< /Type /Annot /Subtype /Widget /Rect [40 10 90 30]"
                            + " /Parent 20 0 R /P " + page + " 0 R /AA << /E << /S /GoTo /D ["
                            + (3 + (i + 1) % 3) + " 0 R /Fit] >> >> >>");
        }
        Files.write(input, pdf.build("/Root 1 0 R"));
        Job job = TestJobs.newJob(tmp, input);
        SplitPdfStep step = new SplitPdfStep(Map.of("splitOn", "account",
                "regions", Map.of("account", List.of(0, 0, 200, 40))));

        step.execute(job);

        assertThat(job.documents()).hasSize(3);
        for (int i = 0; i < 3; i++) {
            Path file = job.documents().get(i).file();
            String ownNote = "note " + (i + 1);
            String raw = new String(Files.readAllBytes(file), StandardCharsets.ISO_8859_1);
            try (PDDocument output = Loader.loadPDF(file.toFile())) {
                long pageObjects = 0;
                for (var object : output.getDocument().getObjectsByType(COSName.PAGE)) {
                    pageObjects++;
                }
                assertThat(pageObjects).as("page objects in " + file.getFileName()).isEqualTo(1);
                assertThat(new org.apache.pdfbox.text.PDFTextStripper().getText(output).strip())
                        .isEqualTo("SECRET-" + (i + 1));
                assertThat(output.getPage(0).getAnnotations()).as("the note is kept")
                        .anySatisfy(a -> assertThat(a.getContents()).isEqualTo(ownNote));
            }
            for (int other = 1; other <= 3; other++) {
                if (other != i + 1) {
                    assertThat(raw).as(file.getFileName() + " mentions note " + other)
                            .doesNotContain("note " + other);
                }
            }
        }
    }

    @Test
    public void aHeapBelowTheRecommendationDoesNotStopAFileThatFits() throws Exception {
        Path tmp = folder.getRoot().toPath();
        Path input = tmp.resolve("run.pdf");
        new StatementPdfGenerator(7).generate(3, input);
        Job job = TestJobs.newJob(tmp, input);
        // Pretend the JVM was started with 1 MB of heap: below the recommendation (it warns), but
        // the step is what knows whether the file fits, and here it does.
        SplitPdfStep step = new SplitPdfStep(Map.of("splitOn", "accountNumber",
                "regions", Map.of("accountNumber", List.of(395, 28, 130, 18))), () -> 1024 * 1024);

        step.execute(job);

        assertThat(job.documents()).hasSize(3);
    }

    @Test
    public void recordsTheTotalSizeOfTheDocuments() throws Exception {
        Path tmp = folder.getRoot().toPath();
        Path input = tmp.resolve("run.pdf");
        new StatementPdfGenerator(7).generate(3, input);
        Job job = TestJobs.newJob(tmp, input);
        SplitPdfStep step = new SplitPdfStep(Map.of("splitOn", "accountNumber",
                "regions", Map.of("accountNumber", List.of(395, 28, 130, 18))));

        step.execute(job);

        assertThat(job.documents()).hasSize(3);
        long total = 0;
        for (var document : job.documents()) {
            total += Files.size(document.file());
        }
        assertThat(job.properties()).containsEntry("documentBytes", String.valueOf(total));
        assertThat(total).isPositive();
    }

    @Test
    public void invalidNewDocumentWhenFailsAtLoad() {
        IllegalArgumentException e = assertThrows(IllegalArgumentException.class,
                () -> new SplitPdfStep(Map.of("splitOn", "a", "regions", Map.of("a", RECT),
                        "newDocumentWhen", Map.of("property", "a", "operator", "bogus"))));

        assertThat(e.getMessage()).contains("'newDocumentWhen'").contains("bogus");
    }

    @Test
    public void extractorMustBePdfboxOrBuiltin() {
        new SplitPdfStep(Map.of("splitOn", "a", "regions", Map.of("a", RECT), "extractor", "builtin"));

        IllegalArgumentException e = assertThrows(IllegalArgumentException.class,
                () -> new SplitPdfStep(Map.of("splitOn", "a", "regions", Map.of("a", RECT), "extractor", "ocr")));

        assertThat(e.getMessage()).isEqualTo("extractor must be pdfbox or builtin, not 'ocr'");
    }

    @Test
    public void aRegionValueTooLongToStoreMarksIndexError() throws Exception {
        Path tmp = folder.getRoot().toPath();
        Path input = tmp.resolve("long.pdf");
        String longText = "9".repeat(2050);
        Files.write(input, new PdfBytes("1.4")
                .object(1, "<< /Type /Catalog /Pages 2 0 R >>")
                .object(2, "<< /Type /Pages /Kids [3 0 R] /Count 1 >>")
                .object(3, "<< /Type /Page /Parent 2 0 R /MediaBox [0 0 612 792] /Contents 4 0 R"
                        + " /Resources << /Font << /F1 5 0 R >> >> >>")
                .stream(4, "", ("BT /F1 0.25 Tf 10 780 Td (" + longText + ") Tj ET")
                        .getBytes(StandardCharsets.US_ASCII))
                .object(5, "<< /Type /Font /Subtype /Type1 /BaseFont /Helvetica >>")
                .build("/Root 1 0 R"));
        Job job = TestJobs.newJob(tmp, input);
        SplitPdfStep step = new SplitPdfStep(Map.of("splitOn", "account",
                "regions", Map.of("account", List.of(0, 0, 612, 40))));

        step.execute(job);

        assertThat(job.documents()).hasSize(1);
        assertThat(job.documents().get(0).property("account")).isEqualTo(longText);
        assertThat(job.documents().get(0).property("indexError"))
                .isEqualTo("too long: account (2050 characters)");
    }

    /** A CID font fails the job with the page number, instead of indexing the page with wrong text. */
    @Test
    public void builtinExtractorFailsOnAPageItCantRead() throws Exception {
        Path tmp = folder.getRoot().toPath();
        Path input = tmp.resolve("cid.pdf");
        Files.write(input, new PdfBytes("1.4")
                .object(1, "<< /Type /Catalog /Pages 2 0 R >>")
                .object(2, "<< /Type /Pages /Kids [3 0 R] /Count 1 >>")
                .object(3, "<< /Type /Page /Parent 2 0 R /MediaBox [0 0 612 792] /Contents 4 0 R"
                        + " /Resources << /Font << /F1 5 0 R >> >> >>")
                .stream(4, "", "BT /F1 10 Tf 100 700 Td <0041> Tj ET".getBytes(StandardCharsets.US_ASCII))
                .object(5, "<< /Type /Font /Subtype /Type0 /BaseFont /MSGothic /Encoding /Identity-H >>")
                .build("/Root 1 0 R"));
        Job job = TestJobs.newJob(tmp, input);
        SplitPdfStep step = new SplitPdfStep(Map.of("splitOn", "a", "regions", Map.of("a", RECT),
                "extractor", "builtin"));

        IllegalStateException e = assertThrows(IllegalStateException.class, () -> step.execute(job));

        assertThat(e.getMessage()).startsWith("Page 1: unsupported font MSGothic");
        assertThat(job.documents()).isEmpty();
    }
}
