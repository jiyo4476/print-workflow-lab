package dev.yjimmy.printlab.pdf;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import dev.yjimmy.printlab.testsupport.PdfBytes;
import java.nio.charset.StandardCharsets;
import java.util.List;
import org.junit.Test;

/** Bytes from a file never reach a dump or a message raw. */
public class PdfHostileTextTest {

    private static final String ESC = String.valueOf((char) 27);
    private static final String CATALOG = "<< /Type /Catalog /Pages 2 0 R >>";

    private static byte[] ascii(String text) {
        return text.getBytes(StandardCharsets.ISO_8859_1);
    }

    @Test
    public void dictionaryKeysPrintAsNames() {
        String text = PdfDictionary.of("Evil" + ESC + "[2J\nforged", PdfName.of("x")).toString();
        assertThat(text).isEqualTo("<</Evil#1B#5B2J#0Aforged /x>>");
    }

    @Test
    public void dumpsEscapeKeysFontNamesAndFilterNames() {
        byte[] pdf = new PdfBytes("1.4")
                .object(1, CATALOG)
                .object(2, "<< /Type /Pages /Kids [3 0 R] /Count 1 >>")
                .object(3, "<< /Type /Page /Parent 2 0 R /Contents [4 0 R 5 0 R] /Evil#1B 1 /Resources"
                        + " << /Font << /F#1B << /BaseFont /Bad#1BFont >> >>"
                        + " /XObject << /X0 6 0 R >> >> >>")
                .stream(4, "", ascii("BT /F#1B 9 Tf ET /X0 Do"))
                .stream(5, "", ascii(""))
                .stream(6, "/Subtype /Odd#1B", ascii(""))
                .stream(7, "/Filter /Odd#1B", ascii("x"))
                .build("/Root 1 0 R /Evil#1B 1");
        PdfDocumentReader reader = new PdfDocumentReader(pdf);
        StringBuilder out = new StringBuilder();
        new PdfDump().dump(reader, out);
        new PdfDump().dumpContent(reader, 1, out);
        new PdfDump().dumpObject(reader, 3, out);
        new PdfDump().dumpObject(reader, 7, out);
        assertThat(out.toString()).contains("#1B").doesNotContain(ESC);
        assertThatThrownBy(() -> reader.decode((PdfStream) reader.resolve(new PdfReference(7, 0))))
                .hasMessageContaining("/Odd#1B")
                .satisfies(e -> assertThat(e.getMessage()).doesNotContain(ESC));
    }

    @Test
    public void fontNamesInIssuesStayReadableWithoutTheirControlCharacters() {
        byte[] pdf = new PdfBytes("1.4")
                .object(1, CATALOG)
                .object(2, "<< /Type /Pages /Kids [3 0 R] /Count 1 >>")
                .object(3, "<< /Type /Page /Parent 2 0 R /MediaBox [0 0 612 792] /Resources << /Font"
                        + " << /A << /Subtype /TrueType /BaseFont /Times#20New#20Roman >>"
                        + " /B << /Subtype /TrueType /BaseFont /Caf#E9#1B#9B >> >> >> >>")
                .build("/Root 1 0 R");
        List<String> issues = new PreflightChecker(new PreflightChecker.Settings(new PdfVersion(2, 0), true,
                List.of(PreflightChecker.PageSize.named("letter")), 1.0, false)).issues(new PdfDocumentReader(pdf));
        assertThat(issues).contains("page 1: font Times New Roman not embedded",
                "page 1: font Caf" + (char) 0xE9 + "#1B#9B not embedded");
    }

    @Test
    public void lexerMessagesEscapeTheBytesTheyQuote() {
        for (String bad : new String[] {"1" + ESC, "<" + ESC + ">"}) {
            assertThatThrownBy(() -> new PdfLexer(ascii(bad)).next())
                    .isInstanceOf(PdfFormatException.class)
                    .satisfies(e -> assertThat(e.getMessage()).contains("#1B").doesNotContain(ESC));
        }
    }

    @Test
    public void anIndirectFilterOnACrossReferenceStreamIsAFormatError() {
        for (String entry : new String[] {"/Filter 5 0 R", "/Filter [5 0 R]", "/DecodeParms 5 0 R"}) {
            String filter = entry.startsWith("/Filter") ? entry : "/Filter /FlateDecode " + entry;
            byte[] pdf = new PdfBytes("1.5").object(1, CATALOG).buildWithXrefStream(2, "/Root 1 0 R " + filter);
            assertThatThrownBy(() -> new PdfDocumentReader(pdf)).as(entry)
                    .isInstanceOf(PdfFormatException.class)
                    .hasMessageContaining("must be direct");
        }
    }

    @Test
    public void anEncryptedFileWhoseCatalogCantBeReadIsReportedAsEncrypted() {
        // As an encrypted compressed save looks to a reader without the key: the object stream
        // holding the catalog isn't valid Flate data.
        byte[] pdf = new PdfBytes("1.5")
                .stream(3, "/Type /ObjStm /N 1 /First 4 /Filter /FlateDecode", ascii("garbled"))
                .inObjectStream(1, 3, 0)
                .buildWithXrefStream(4, "/Root 1 0 R /Encrypt << /Filter /Standard >>");
        PdfDocumentReader reader = new PdfDocumentReader(pdf);
        assertThat(reader.isEncrypted()).isTrue();
        StringBuilder out = new StringBuilder();
        new PdfDump().dump(reader, out);
        assertThat(out.toString()).contains("Encrypted yes", "can't be read: the file is encrypted");
        assertThat(new PreflightChecker(new PreflightChecker.Settings(new PdfVersion(2, 0), true,
                List.of(PreflightChecker.PageSize.LETTER), 1, true)).issues(reader))
                .containsExactly(PreflightChecker.ENCRYPTED);
        assertThatThrownBy(reader::pages)
                .isInstanceOf(PdfFormatException.class)
                .hasMessageContaining("encrypted");
    }
}
