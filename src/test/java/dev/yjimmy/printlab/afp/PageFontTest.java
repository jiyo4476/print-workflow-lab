package dev.yjimmy.printlab.afp;

import static org.assertj.core.api.Assertions.assertThat;
import static org.junit.Assert.assertArrayEquals;
import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertThrows;
import static org.junit.Assert.assertTrue;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.util.List;
import java.util.function.IntPredicate;
import org.junit.Test;

/** The two {@link PageFont}s: what each writes at print file level, maps and encodes. */
public class PageFontTest {

    private static final IntPredicate LATIN = c -> c < 0x250;
    private static final byte[] PROGRAM = {0, 1, 0, 0, 9, 8, 7, 6};

    private static List<FieldType> resources(PageFont font) throws IOException {
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        try (AfpWriter afp = new AfpWriter(out)) {
            font.writeResources(afp);
        }
        return AfpReader.readAll(new ByteArrayInputStream(out.toByteArray())).stream()
                .map(StructuredField::type).toList();
    }

    @Test
    public void codedFontIsMappedByMcfInEbcdicWithNothingEmbedded() throws IOException {
        PageFont font = CodedPageFont.INSTANCE;

        assertEquals("resources", List.of(), resources(font));
        assertEquals("mapping field", FieldType.MCF, font.mappingField());
        assertArrayEquals(PageBuilder.mapCodedFont(2), font.mappingData(2));
        assertArrayEquals(Ebcdic.encodeStrict("Account:", Ebcdic.IBM037),
                font.encode("Account:"));
    }

    @Test
    public void embeddedTrueTypeFontWritesAResourceGroupAndIsMappedByMdr() throws IOException {
        TrueTypePageFont font = TrueTypePageFont.embedded("ABCDEF+Liberation Sans", 10, LATIN,
                PROGRAM);

        assertTrue("embedded", font.isEmbedded());
        assertEquals(List.of(FieldType.BRG, FieldType.BRS, FieldType.BOC, FieldType.OCD,
                FieldType.EOC, FieldType.ERS, FieldType.ERG), resources(font));
        assertEquals("mapping field", FieldType.MDR, font.mappingField());
        assertArrayEquals(DataObjectFont.mapDataResource("ABCDEF+Liberation Sans", 1, 10),
                font.mappingData(1));
        assertEquals("ABCDEF+Liberation Sans", font.fullName());
        assertEquals(10, font.pointSize());
    }

    @Test
    public void embeddedFontKeepsItsOwnCopyOfTheProgram() throws IOException {
        byte[] program = PROGRAM.clone();
        TrueTypePageFont font = TrueTypePageFont.embedded("Font", 10, LATIN, program);
        program[0] = 'x';

        ByteArrayOutputStream out = new ByteArrayOutputStream();
        try (AfpWriter afp = new AfpWriter(out)) {
            font.writeResources(afp);
        }
        StructuredField ocd = AfpReader.readAll(new ByteArrayInputStream(out.toByteArray()))
                .stream().filter(f -> f.type() == FieldType.OCD).findFirst().orElseThrow();
        assertArrayEquals(PROGRAM, ocd.data());
    }

    @Test
    public void referencedTrueTypeFontWritesNothingAndIsMappedByMdr() throws IOException {
        TrueTypePageFont font = TrueTypePageFont.referenced("Liberation Sans", 12, LATIN);

        assertFalse("embedded", font.isEmbedded());
        assertEquals("resources", List.of(), resources(font));
        assertArrayEquals(DataObjectFont.mapDataResource("Liberation Sans", 5, 12),
                font.mappingData(5));
    }

    @Test
    public void trueTypeTextIsUtf16AndCheckedAgainstTheFont() {
        TrueTypePageFont font = TrueTypePageFont.referenced("Liberation Sans", 10, LATIN);

        assertArrayEquals(new byte[] {0, 'Z', 0, (byte) 0xE9}, font.encode("Zé"));
        assertThat(assertThrows(IllegalArgumentException.class,
                () -> font.encode("Tea ☕")).getMessage())
                .contains("no glyph for U+2615").contains("\"Liberation Sans\"");
    }

    @Test
    public void badNameOrSizeFailsWhenTheFontIsMade() {
        assertThat(assertThrows(IllegalArgumentException.class,
                () -> TrueTypePageFont.referenced("", 10, LATIN)).getMessage())
                .contains("empty");
        assertThat(assertThrows(IllegalArgumentException.class,
                () -> TrueTypePageFont.embedded("Font", 0, LATIN, PROGRAM)).getMessage())
                .contains("points");
        assertThrows(NullPointerException.class,
                () -> TrueTypePageFont.embedded("Font", 10, LATIN, null));
    }
}
