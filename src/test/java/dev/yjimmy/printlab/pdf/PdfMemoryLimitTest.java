package dev.yjimmy.printlab.pdf;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import dev.yjimmy.printlab.testsupport.PdfBytes;
import java.nio.charset.StandardCharsets;
import java.util.Map;
import org.junit.Test;

/** The limits on how much of a file is held at once. Tests pass small limits. */
public class PdfMemoryLimitTest {

    private static final String CATALOG = "<< /Type /Catalog /Pages 2 0 R >>";

    @Test
    public void decodedObjectStreamsAreLimitedInTotal() {
        byte[] pdf = new PdfBytes("1.5")
                .objectStream(3, Map.of(4, "(" + "a".repeat(600) + ")"))
                .objectStream(5, Map.of(6, "(" + "b".repeat(600) + ")"))
                .buildWithXrefStream(7, "/Root 1 0 R");
        XrefReader xref = new XrefReader(pdf, new XrefReader.Limits(1000, 100, 100));
        xref.resolve(new PdfReference(4, 0));
        assertThatThrownBy(() -> xref.resolve(new PdfReference(6, 0)))
                .isInstanceOf(PdfFormatException.class)
                .hasMessageContaining("object streams decode to more than 1000 bytes in total");
    }

    @Test
    public void aCompressedObjectsItemsAreLimited() {
        byte[] pdf = new PdfBytes("1.5")
                .objectStream(3, Map.of(4, "[[0 0 0] [0 0 0]]", 5, "[0 0 0 0 0]"))
                .buildWithXrefStream(6, "/Root 1 0 R");
        XrefReader xref = new XrefReader(pdf, new XrefReader.Limits(10_000, 100, 6));
        assertThat(((PdfArray) xref.resolve(new PdfReference(5, 0))).size()).isEqualTo(5);
        assertThatThrownBy(() -> xref.resolve(new PdfReference(4, 0)))
                .as("six items in all is the limit, however they're nested")
                .isInstanceOf(PdfFormatException.class)
                .hasMessageContaining("more than 6 items");
    }

    @Test
    public void crossReferenceEntriesAreLimitedAcrossSections() {
        PdfBytes pdf = new PdfBytes("1.4")
                .object(1, CATALOG)
                .object(2, "<< /Type /Pages /Kids [] /Count 0 >>");
        pdf.build("/Root 1 0 R");
        byte[] updated = pdf.object(1, CATALOG).object(2, "<< /Type /Pages /Kids [] /Count 0 >>")
                .update("/Root 1 0 R");
        assertThat(new XrefReader(updated, new XrefReader.Limits(10_000, 5, 100)).revisions()).isEqualTo(2);
        assertThatThrownBy(() -> new XrefReader(updated, new XrefReader.Limits(10_000, 4, 100)))
                .isInstanceOf(PdfFormatException.class)
                .hasMessageContaining("more than 4 cross-reference entries");
    }

    @Test
    public void contentStopsAtTheFirstStreamPastTheLimit() {
        byte[] part = "q Q ".repeat(20).getBytes(StandardCharsets.US_ASCII);
        byte[] pdf = new PdfBytes("1.4")
                .object(1, CATALOG)
                .object(2, "<< /Type /Pages /Kids [3 0 R] /Count 1 >>")
                .object(3, "<< /Type /Page /Parent 2 0 R /Contents [4 0 R 4 0 R 5 0 R] >>")
                .stream(4, "", part)
                .stream(5, "/Filter /FlateDecode", part) // not Flate: decoding it would fail
                .build("/Root 1 0 R");
        PdfDocumentReader reader = new PdfDocumentReader(pdf, 100);
        PdfPage page = reader.pages().get(0);
        assertThatThrownBy(() -> reader.content(page))
                .isInstanceOf(PdfFormatException.class)
                .hasMessageContaining("content is more than 100 bytes decoded");
        assertThatThrownBy(() -> new PdfDump().dumpContent(reader, 1, new StringBuilder()))
                .isInstanceOf(PdfFormatException.class)
                .hasMessageContaining("content is more than 100 bytes decoded");
    }
}
