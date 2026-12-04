package dev.yjimmy.printlab.pdf;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import dev.yjimmy.printlab.testsupport.PdfBytes;
import java.nio.charset.StandardCharsets;
import java.util.Map;
import org.junit.Test;

/** Corners of ISO 32000-1 that real files rarely use. */
public class PdfSpecEdgeTest {

    private static final String CATALOG = "<< /Type /Catalog /Pages 2 0 R >>";

    private static byte[] ascii(String text) {
        return text.getBytes(StandardCharsets.US_ASCII);
    }

    @Test
    public void aReferenceToNoObjectIsAnAbsentEntry() {
        byte[] pdf = new PdfBytes("1.4")
                .object(1, CATALOG)
                .object(2, "<< /Type /Pages /Kids [3 0 R 4 0 R] /Count 2 /MediaBox [0 0 612 792] >>")
                .object(3, "<< /Type /Page /Parent 2 0 R /MediaBox 99 0 R /Contents 98 0 R >>")
                .object(4, "<< /Type /Page /Parent 2 0 R /Contents [97 0 R 5 0 R] >>")
                .stream(5, "", ascii("q Q"))
                .build("/Root 1 0 R");
        PdfDocumentReader reader = new PdfDocumentReader(pdf);
        PdfPage first = reader.pages().get(0);
        assertThat(first.mediaBox().orElseThrow().toString()).isEqualTo("[0 0 612 792]");
        assertThat(reader.contentStreams(first)).isEmpty();
        assertThat(reader.content(reader.pages().get(1))).isEqualTo(ascii("q Q"));
    }

    @Test
    public void indirectTypeAndObjectStreamEntriesAreResolved() {
        byte[] tree = new PdfBytes("1.4")
                .object(1, CATALOG)
                .object(2, "<< /Type 5 0 R /Kids [3 0 R] /Count 1 >>")
                .object(3, "<< /Type /Page /Parent 2 0 R >>")
                .object(5, "/Pages")
                .build("/Root 1 0 R");
        assertThat(new PdfDocumentReader(tree).pages()).extracting(PdfPage::reference)
                .containsExactly(new PdfReference(3, 0));

        byte[] objectStream = new PdfBytes("1.5")
                .object(5, "/ObjStm")
                .object(6, "1")
                .object(7, "4")
                .stream(3, "/Type 5 0 R /N 6 0 R /First 7 0 R", ascii("4 0 (hi)"))
                .inObjectStream(4, 3, 0)
                .object(1, "<< /Type /Catalog >>")
                .buildWithXrefStream(8, "/Root 1 0 R");
        assertThat(new XrefReader(objectStream).resolve(new PdfReference(4, 0)))
                .isEqualTo(new PdfString(ascii("hi")));
    }

    @Test
    public void anObjectThatIsOnlyAReferenceIsFollowed() {
        byte[] pdf = new PdfBytes("1.4")
                .object(1, "<< /Type /Catalog >>")
                .object(2, "3 0 R")
                .object(3, "(end)")
                .object(4, "5 0 R")
                .object(5, "4 0 R")
                .build("/Root 1 0 R");
        XrefReader xref = new XrefReader(pdf);
        assertThat(xref.resolve(new PdfReference(2, 0))).isEqualTo(new PdfString(ascii("end")));
        assertThatThrownBy(() -> xref.resolve(new PdfReference(4, 0)))
                .isInstanceOf(PdfFormatException.class)
                .hasMessageContaining("loop");
    }

    @Test
    public void objectNumbersPastTheLargestAreRejected() {
        PdfBytes pdf = new PdfBytes("1.4").object(1, "<< /Type /Catalog >>");
        int xref = pdf.size();
        byte[] bytes = pdf.raw("xref\n2147483647 2\n0000000000 00000 f \n0000000000 00000 f \n"
                + "trailer\n<< /Root 1 0 R >>\nstartxref\n" + xref + "\n%%EOF\n").bytes();
        assertThatThrownBy(() -> new XrefReader(bytes))
                .isInstanceOf(PdfFormatException.class)
                .hasMessageContaining("largest object number");
    }

    @Test
    public void anXrefStreamTypeIsReadAtItsFullWidth() {
        PdfBytes pdf = new PdfBytes("1.5").object(1, "<< /Type /Catalog >>");
        int offset = pdf.offset(1);
        int xref = pdf.size();
        // /W [8 4 0]: object 0's type is FFFFFFFF00000001, which isn't type 1.
        byte[] rows = new byte[24];
        java.nio.ByteBuffer.wrap(rows).putLong(0xFFFFFFFF00000001L).putInt(offset)
                .putLong(1).putInt(offset);
        pdf.stream(2, "/Type /XRef /Size 2 /W [8 4 0] /Root 1 0 R", rows);
        byte[] bytes = pdf.raw("startxref\n" + xref + "\n%%EOF\n").bytes();
        assertThat(new XrefReader(bytes).entry(0)).containsInstanceOf(XrefReader.Free.class);
    }

    @Test
    public void oneDecodeParmsDictionaryIsNotAppliedToSeveralFilters() {
        PdfStream stream = new PdfStream(PdfDictionary.of(
                "Filter", new PdfArray(java.util.List.of(PdfName.of("FlateDecode"), PdfName.of("FlateDecode"))),
                "DecodeParms", PdfDictionary.of("Predictor", PdfNumber.of(12))), new byte[0], 0);
        assertThatThrownBy(() -> new StreamDecoder().decode(stream))
                .isInstanceOf(UnsupportedFilterException.class)
                .hasMessageContaining("/DecodeParms");
    }
}
