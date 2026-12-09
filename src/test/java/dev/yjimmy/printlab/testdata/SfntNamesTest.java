package dev.yjimmy.printlab.testdata;

import static org.assertj.core.api.Assertions.assertThat;
import static org.junit.Assert.assertArrayEquals;
import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertThrows;

import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.util.LinkedHashMap;
import java.util.Map;
import org.apache.fontbox.ttf.TTFParser;
import org.apache.fontbox.ttf.TrueTypeFont;
import org.apache.pdfbox.io.RandomAccessReadBuffer;
import org.junit.Test;

public class SfntNamesTest {

    private static byte[] liberationSans() throws IOException {
        try (InputStream in = SfntNamesTest.class.getResourceAsStream(
                "/fonts/LiberationSans-Regular.ttf")) {
            return in.readAllBytes();
        }
    }

    /** Each table's bytes by tag, read from the table directory. */
    private static Map<String, byte[]> tables(byte[] font) {
        Map<String, byte[]> tables = new LinkedHashMap<>();
        int count = ((font[4] & 0xFF) << 8) | (font[5] & 0xFF);
        for (int i = 0; i < count; i++) {
            int record = 12 + i * 16;
            String tag = new String(font, record, 4, StandardCharsets.ISO_8859_1);
            int offset = readInt(font, record + 8);
            int length = readInt(font, record + 12);
            byte[] data = new byte[length];
            System.arraycopy(font, offset, data, 0, length);
            tables.put(tag, data);
        }
        return tables;
    }

    private static int readInt(byte[] data, int at) {
        return ((data[at] & 0xFF) << 24) | ((data[at + 1] & 0xFF) << 16)
                | ((data[at + 2] & 0xFF) << 8) | (data[at + 3] & 0xFF);
    }

    @Test
    public void fullNameIsReplacedAndOtherNamesKept() throws IOException {
        byte[] renamed = SfntNames.withFullName(liberationSans(), "QWERTY+Liberation Sans");

        try (TrueTypeFont ttf = new TTFParser().parse(new RandomAccessReadBuffer(renamed))) {
            assertEquals("full name", "QWERTY+Liberation Sans",
                    ttf.getNaming().getName(4, 3, 1, 0x409));
            assertEquals("family", "Liberation Sans", ttf.getNaming().getName(1, 3, 1, 0x409));
            assertEquals("subfamily", "Regular", ttf.getNaming().getName(2, 3, 1, 0x409));
            assertThat(ttf.getUnicodeCmapLookup().getGlyphId('A')).as("glyph A").isPositive();
        }
    }

    @Test
    public void otherTablesAreCopiedUnchangedAndChecksumsHold() throws IOException {
        byte[] original = liberationSans();

        byte[] renamed = SfntNames.withFullName(original, "QWERTY+Liberation Sans");

        Map<String, byte[]> before = tables(original);
        Map<String, byte[]> after = tables(renamed);
        assertEquals("tables", before.keySet(), after.keySet());
        for (String tag : before.keySet()) {
            if (!tag.equals("name") && !tag.equals("head")) {
                assertArrayEquals(tag, before.get(tag), after.get(tag));
            }
        }
        for (int i = 0; i < after.size(); i++) {
            int record = 12 + i * 16;
            int offset = readInt(renamed, record + 8);
            assertEquals("table " + i + " starts on a 4-byte boundary", 0, offset % 4);
        }
        // The OpenType rule: with head.checkSumAdjustment set, the whole file sums to 0xB1B0AFBA.
        assertEquals("whole-file checksum", 0xB1B0AFBAL,
                SfntNames.checksum(renamed, 0, renamed.length));
    }

    @Test
    public void malformedFontsAreRefused() {
        assertThat(assertThrows(IllegalArgumentException.class,
                () -> SfntNames.withFullName(new byte[5], "X")).getMessage())
                .contains("5 bytes");
        assertThat(assertThrows(IllegalArgumentException.class,
                () -> SfntNames.withFullName("%PDF-1.7 not a font".getBytes(StandardCharsets.ISO_8859_1),
                        "X")).getMessage())
                .contains("table directory");
        // A font with no tables: nothing to rename.
        byte[] empty = {0, 1, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0};
        assertThat(assertThrows(IllegalArgumentException.class,
                () -> SfntNames.withFullName(empty, "X")).getMessage())
                .contains("no name table");
    }
}
