package dev.yjimmy.printlab.steps;

import static org.assertj.core.api.Assertions.assertThat;
import static org.junit.Assert.assertEquals;

import dev.yjimmy.printlab.testsupport.PdfBytes;
import java.nio.file.Files;
import java.nio.file.Path;
import org.apache.pdfbox.Loader;
import org.apache.pdfbox.cos.COSName;
import org.apache.pdfbox.pdmodel.PDDocument;
import org.apache.pdfbox.pdmodel.PDPage;
import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;

/** {@link PdfPages#importPage} drops the page entries that lead back into the source file. */
public class PdfPagesImportTest {

    private static final COSName B = COSName.getPDFName("B");
    private static final COSName PIECE_INFO = COSName.getPDFName("PieceInfo");

    @Rule
    public TemporaryFolder folder = new TemporaryFolder();

    @Test
    public void articleBeadsAreRemovedSoOtherPagesAreNotCopied() throws Exception {
        // Page 3's bead is threaded on to a bead on page 4.
        Path saved = importFirstPage("/B [5 0 R]");

        assertOnlyTheImportedPage(saved, B);
    }

    @Test
    public void pieceInfoIsRemovedSoOtherPagesAreNotCopied() throws Exception {
        // An application's private data that happens to point at the other page.
        Path saved = importFirstPage("/PieceInfo << /SomeApp << /Private 4 0 R >> >>");

        assertOnlyTheImportedPage(saved, PIECE_INFO);
    }

    /**
     * Writes a two-page source whose first page has {@code extra} entries, imports that page
     * alone into a new document and saves it.
     */
    private Path importFirstPage(String extra) throws Exception {
        Path source = folder.getRoot().toPath().resolve("source.pdf");
        Files.write(source, new PdfBytes("1.7")
                .object(1, "<< /Type /Catalog /Pages 2 0 R >>")
                .object(2, "<< /Type /Pages /Kids [3 0 R 4 0 R] /Count 2 >>")
                .object(3, "<< /Type /Page /Parent 2 0 R /MediaBox [0 0 612 792] " + extra + " >>")
                .object(4, "<< /Type /Page /Parent 2 0 R /MediaBox [0 0 612 792] >>")
                .object(5, "<< /Type /Bead /P 3 0 R /N 6 0 R /V 6 0 R >>")
                .object(6, "<< /Type /Bead /P 4 0 R /N 5 0 R /V 5 0 R >>")
                .build("/Root 1 0 R"));
        Path saved = folder.getRoot().toPath().resolve("out.pdf");
        try (PDDocument input = Loader.loadPDF(source.toFile());
                PDDocument target = new PDDocument()) {
            PDPage imported = PdfPages.importPage(target, input.getPage(0));

            assertThat(imported.getCOSObject().containsKey(B)).as("/B on the imported page")
                    .isFalse();
            assertThat(imported.getCOSObject().containsKey(PIECE_INFO))
                    .as("/PieceInfo on the imported page").isFalse();
            target.save(saved.toFile());
        }
        return saved;
    }

    private static void assertOnlyTheImportedPage(Path saved, COSName key) throws Exception {
        try (PDDocument output = Loader.loadPDF(saved.toFile())) {
            assertEquals("pages", 1, output.getNumberOfPages());
            assertEquals("page objects in the file (after /" + key.getName() + ")", 1,
                    output.getDocument().getObjectsByType(COSName.PAGE).size());
        }
    }
}
