package dev.yjimmy.printlab.afp;

import static org.assertj.core.api.Assertions.assertThat;
import static org.junit.Assert.assertArrayEquals;
import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertThrows;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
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
    public void brsNamesTheResourceAndTheFontInUtf16AndBocClassifiesTheContainer()
            throws IOException {
        List<StructuredField> fields = written("TTF00001", "Liberation Sans", program(64));

        byte[] token = AfpWriter.name("TTF00001");
        byte[] name = utf16("Liberation Sans");
        assertArrayEquals("BRS", concat(token, new byte[2],
                new byte[] {10, 0x21, (byte) 0x92, 0, 0, 0, 0, 0, 0, 0},
                objectClassification(0x5400),
                new byte[] {6, 0x01, 0, 0, 0x04, (byte) 0xB0},
                new byte[] {(byte) (4 + name.length), 0x02, 0x01, 0x00}, name),
                fields.get(0).data());
        assertArrayEquals("BOC", concat(token, objectClassification(0xDC00)),
                fields.get(1).data());
        // A 64-byte program is one OCD: BRS, BOC, OCD, EOC, ERS.
        assertArrayEquals("EOC", new byte[0], fields.get(3).data());
        assertArrayEquals("ERS", token, fields.get(4).data());
    }

    // --- Against Apache FOP -------------------------------------------------------------------
    //
    // The expected values below are not taken from DataObjectFont: they are what Apache FOP writes
    // for a TrueType font (xmlgraphics-fop at deadc1c, 2026-12-04). The triplet sequences are the
    // ones its AFPTrueTypeTestCase expects for "MAP DATA_RESOURCE" and "BEGIN NAME_RESOURCE"; the
    // values come from its Registry (the OID), EncodingTriplet(1200), ObjectClassificationTriplet
    // with setupTruetypeMDR(res, false) for the MDR and BRS and (res, true) for the BOC, and
    // DataObjectFontTriplet. The triplets are found with the parser below, not by offset.

    private static final byte[] FOP_TRUETYPE_OID =
            {0x06, 0x07, 0x2B, 0x12, 0x00, 0x04, 0x01, 0x01, 0x33};

    /** A triplet as read: its ID and its bytes after the length and ID. */
    private record Triplet(int id, byte[] body) {
        int u8(int at) {
            return body[at] & 0xFF;
        }

        int u16(int at) {
            return (u8(at) << 8) | u8(at + 1);
        }
    }

    /** The triplets from {@code at} to the end, each sized by its own length byte. */
    private static List<Triplet> triplets(byte[] data, int at) {
        List<Triplet> triplets = new ArrayList<>();
        while (at < data.length) {
            int length = data[at] & 0xFF;
            assertThat(length).as("triplet length at %d", at).isBetween(2, data.length - at);
            triplets.add(new Triplet(data[at + 1] & 0xFF,
                    Arrays.copyOfRange(data, at + 2, at + length)));
            at += length;
        }
        return triplets;
    }

    private static List<Integer> ids(List<Triplet> triplets) {
        return triplets.stream().map(Triplet::id).toList();
    }

    private static void assertDataObjectFontClassification(Triplet triplet, int structure) {
        assertEquals("X'10'", 0x10, triplet.id());
        assertEquals("class: data-object font", 0x41, triplet.u8(1));
        assertEquals("structure flags", structure, triplet.u16(4));
        assertArrayEquals("OID", FOP_TRUETYPE_OID,
                Arrays.copyOfRange(triplet.body(), 6, 6 + FOP_TRUETYPE_OID.length));
    }

    @Test
    public void mdrGroupHasTheTripletsFopWritesForATrueTypeFont() {
        byte[] group = DataObjectFont.mapDataResource("DejaVu LGC Serif", 2, 12);

        List<Triplet> triplets = triplets(group, 2);

        // AFPTrueTypeTestCase: "MAP DATA_RESOURCE Triplets: 0x01,FULLY_QUALIFIED_NAME,
        // FULLY_QUALIFIED_NAME,OBJECT_CLASSIFICATION,DATA_OBJECT_FONT_DESCRIPTOR"
        assertEquals("MDR triplets", List.of(0x01, 0x02, 0x02, 0x10, 0x8B), ids(triplets));
        assertEquals("CCSID 1200", 1200, triplets.get(0).u16(2));
        assertEquals("FQN type: data-object external reference", 0xDE, triplets.get(1).u8(0));
        assertEquals("full font name", "DejaVu LGC Serif", new String(triplets.get(1).body(), 2,
                triplets.get(1).body().length - 2, StandardCharsets.UTF_16BE));
        assertEquals("FQN type: data-object internal reference", 0xBE, triplets.get(2).u8(0));
        assertEquals("local ID", 2, triplets.get(2).u8(2));
        assertDataObjectFontClassification(triplets.get(3), 0x5400);
        Triplet descriptor = triplets.get(4);
        assertEquals("descriptor length", 14, descriptor.body().length);
        assertEquals("technology: TrueType/OpenType", 0x20, descriptor.u8(1));
        assertEquals("size in 1/20 pt", 240, descriptor.u16(2));
        assertEquals("encoding environment: Microsoft", 3, descriptor.u16(8));
        assertEquals("encoding ID: Unicode", 1, descriptor.u16(10));
    }

    @Test
    public void resourceHasTheFieldsAndTripletsFopWritesForATrueTypeFont() throws IOException {
        List<StructuredField> fields = written("TTF00001", "DejaVu LGC Serif", program(64));

        // AFPTrueTypeTestCase: "BEGIN NAME_RESOURCE ... Triplets: OBJECT_FUNCTION_SET_SPECIFICATION,
        // OBJECT_CLASSIFICATION,0x01,FULLY_QUALIFIED_NAME". (FOP names X'21' by its old name; it
        // is the Resource Object Type triplet.)
        List<Triplet> brs = triplets(fields.get(0).data(), 10);
        assertEquals("BRS triplets", List.of(0x21, 0x10, 0x01, 0x02), ids(brs));
        assertEquals("resource type: object container", 0x92, brs.get(0).u8(0));
        assertDataObjectFontClassification(brs.get(1), 0x5400);
        assertEquals("CCSID 1200: the name is UTF-16BE", 1200, brs.get(2).u16(2));
        assertEquals("FQN type: replace first GID name", 0x01, brs.get(3).u8(0));
        assertEquals("full font name", "DejaVu LGC Serif", new String(brs.get(3).body(), 2,
                brs.get(3).body().length - 2, StandardCharsets.UTF_16BE));

        List<Triplet> boc = triplets(fields.get(1).data(), 8);
        assertEquals("BOC triplets", List.of(0x10), ids(boc));
        assertDataObjectFontClassification(boc.get(0), 0xDC00);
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
