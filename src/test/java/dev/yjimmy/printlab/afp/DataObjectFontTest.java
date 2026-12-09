package dev.yjimmy.printlab.afp;

import static org.assertj.core.api.Assertions.assertThat;
import static org.junit.Assert.assertArrayEquals;
import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertThrows;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.Arrays;
import java.util.BitSet;
import java.util.List;
import org.junit.Test;

public class DataObjectFontTest {

    /** A TrueType header (sfnt version 0x00010000) and some bytes: enough to embed. */
    private static byte[] program(int length) {
        byte[] program = new byte[length];
        program[1] = 1;
        for (int i = 4; i < length; i++) {
            program[i] = (byte) (i * 31);
        }
        return program;
    }

    private static byte[] utf16(String text) {
        return text.getBytes(StandardCharsets.UTF_16BE);
    }

    private static byte[] concat(byte[]... parts) {
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        for (byte[] part : parts) {
            out.writeBytes(part);
        }
        return out.toByteArray();
    }

    private static List<StructuredField> written(String token, String name, byte[] program)
            throws IOException {
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        try (AfpWriter afp = new AfpWriter(out)) {
            DataObjectFont.writeResource(afp, token, name, program);
        }
        return AfpReader.readAll(new ByteArrayInputStream(out.toByteArray()));
    }

    /** The short Object Classification triplet for a TrueType data-object font. */
    private static byte[] objectClassification(int structure) {
        byte[] triplet = new byte[24];
        triplet[0] = 24;
        triplet[1] = 0x10;
        triplet[3] = 0x41;
        triplet[6] = (byte) (structure >> 8);
        triplet[7] = (byte) structure;
        byte[] oid = {0x06, 0x07, 0x2B, 0x12, 0x00, 0x04, 0x01, 0x01, 0x33};
        System.arraycopy(oid, 0, triplet, 8, oid.length);
        return triplet;
    }

    @Test
    public void mdrGroupMapsFontByFullNameWithLocalIdSizeAndUnicodeEncoding() {
        byte[] group = DataObjectFont.mapDataResource("Arial", 3, 10);

        byte[] expected = concat(
                new byte[] {6, 0x01, 0, 0, 0x04, (byte) 0xB0},          // CCSID 1200
                new byte[] {14, 0x02, (byte) 0xDE, 0x00}, utf16("Arial"), // full font name
                new byte[] {5, 0x02, (byte) 0xBE, 0x00, 3},             // local ID 3
                objectClassification(0x5400),
                new byte[] {16, (byte) 0x8B, 0, 0x20, 0x00, (byte) 200, // 10 pt = 200/1440 in
                    0, 0, 0, 0, 0, 3, 0, 1, 0, 0});
        int length = 2 + expected.length;
        assertArrayEquals(concat(new byte[] {(byte) (length >> 8), (byte) length}, expected),
                group);
    }

    @Test
    public void mdrRejectsBadLocalIdSizeAndName() {
        assertThat(assertThrows(IllegalArgumentException.class,
                () -> DataObjectFont.mapDataResource("Arial", 0, 10)).getMessage())
                .contains("1 to 254, not 0");
        assertThat(assertThrows(IllegalArgumentException.class,
                () -> DataObjectFont.mapDataResource("Arial", 255, 10)).getMessage())
                .contains("not 255");
        assertThat(assertThrows(IllegalArgumentException.class,
                () -> DataObjectFont.mapDataResource("Arial", 1, 0)).getMessage())
                .contains("not 0");
        assertThat(assertThrows(IllegalArgumentException.class,
                () -> DataObjectFont.mapDataResource("Arial", 1,
                        DataObjectFont.MAX_POINT_SIZE + 1)).getMessage())
                .contains("points");
        assertThat(assertThrows(IllegalArgumentException.class,
                () -> DataObjectFont.mapDataResource("", 1, 10)).getMessage())
                .contains("empty");
        assertThat(assertThrows(IllegalArgumentException.class,
                () -> DataObjectFont.mapDataResource("x".repeat(126), 1, 10)).getMessage())
                .contains("at most 251");
    }

    @Test
    public void longestNameThatFitsATripletIsAccepted() {
        byte[] group = DataObjectFont.mapDataResource("x".repeat(125), 1, 10);

        assertEquals("name triplet length", 254, group[2 + 6] & 0xFF);
    }

    @Test
    public void localIdsReadsEveryGroupsInternalReference() {
        byte[] mdr = concat(DataObjectFont.mapDataResource("Arial", 1, 10),
                DataObjectFont.mapDataResource("Arial Bold", 7, 12));

        BitSet expected = new BitSet();
        expected.set(1);
        expected.set(7);
        assertEquals(expected, DataObjectFont.localIds(mdr));
    }

    @Test
    public void localIdsStopsAtDamageAndKeepsWhatItRead() {
        byte[] good = DataObjectFont.mapDataResource("Arial", 4, 10);
        byte[] truncated = Arrays.copyOf(DataObjectFont.mapDataResource("Arial", 9, 10), 10);
        // A group whose first triplet claims to run past the group.
        byte[] badTriplet = {0, 6, 40, 0x02, (byte) 0xBE, 0};

        assertEquals("good group, then a group longer than the data", BitSet.valueOf(
                new long[] {1L << 4}), DataObjectFont.localIds(concat(good, truncated)));
        assertEquals("a triplet past its group", new BitSet(),
                DataObjectFont.localIds(badTriplet));
        assertEquals("a group length under 2", new BitSet(),
                DataObjectFont.localIds(new byte[] {0, 1, 0}));
        assertEquals("empty", new BitSet(), DataObjectFont.localIds(new byte[0]));
    }

    @Test
    public void resourceIsBrsBocOcdsEocErsWithTheFileSplitIntoChunks() throws IOException {
        byte[] program = program(DataObjectFont.OCD_CHUNK * 2 + 100);

        List<StructuredField> fields = written("TTF00001", "Liberation Sans", program);

        assertEquals(List.of(FieldType.BRS, FieldType.BOC, FieldType.OCD, FieldType.OCD,
                FieldType.OCD, FieldType.EOC, FieldType.ERS),
                fields.stream().map(StructuredField::type).toList());
        ByteArrayOutputStream data = new ByteArrayOutputStream();
        fields.stream().filter(f -> f.type() == FieldType.OCD)
                .forEach(f -> data.writeBytes(f.data()));
        assertArrayEquals("the OCDs carry the font file unchanged", program, data.toByteArray());
        assertEquals("first OCD", DataObjectFont.OCD_CHUNK, fields.get(2).data().length);
        assertEquals("last OCD", 100, fields.get(4).data().length);
    }

    @Test
    public void brsNamesTheResourceAndTheFontAndClassifiesItAsAnInlineContainer()
            throws IOException {
        List<StructuredField> fields = written("TTF00001", "Liberation Sans", program(64));

        byte[] token = AfpWriter.name("TTF00001");
        byte[] name = utf16("Liberation Sans");
        assertArrayEquals("BRS", concat(token, new byte[2],
                new byte[] {10, 0x21, (byte) 0x92, 0, 0, 0, 0, 0, 0, 0},
                objectClassification(0xDC00),
                new byte[] {(byte) (4 + name.length), 0x02, 0x01, 0x00}, name),
                fields.get(0).data());
        assertArrayEquals("BOC", concat(token, objectClassification(0xDC00)),
                fields.get(1).data());
        assertArrayEquals("EOC", new byte[0], fields.get(5).data());
        assertArrayEquals("ERS", token, fields.get(6).data());
    }

    @Test
    public void openTypeAndAppleTrueTypeFilesAreAccepted() throws IOException {
        for (String tag : List.of("OTTO", "true")) {
            byte[] program = program(16);
            System.arraycopy(tag.getBytes(StandardCharsets.ISO_8859_1), 0, program, 0, 4);

            assertThat(written("TTF00001", "Font", program)).as(tag).hasSize(5);
        }
    }

    @Test
    public void collectionsAndOtherFilesAreRefused() {
        byte[] collection = program(16);
        System.arraycopy("ttcf".getBytes(StandardCharsets.ISO_8859_1), 0, collection, 0, 4);
        byte[] pdf = "%PDF-1.7".getBytes(StandardCharsets.ISO_8859_1);

        assertThat(assertThrows(IllegalArgumentException.class,
                () -> written("TTF00001", "Font", collection)).getMessage())
                .contains("TrueType collection");
        assertThat(assertThrows(IllegalArgumentException.class,
                () -> written("TTF00001", "Font", pdf)).getMessage())
                .contains("starts with 25504446");
        assertThat(assertThrows(IllegalArgumentException.class,
                () -> written("TTF00001", "Font", new byte[3])).getMessage())
                .contains("3 bytes");
    }

    @Test
    public void textIsUtf16BigEndian() {
        assertArrayEquals(new byte[] {0, 'A', 0x20, (byte) 0xAC, (byte) 0xD8, 0x3D,
            (byte) 0xDE, 0x00}, DataObjectFont.encode("A€😀"));
    }
}
