package dev.yjimmy.printlab.afp;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.Arrays;
import java.util.BitSet;
import java.util.Locale;

/**
 * The MO:DCA pieces for a TrueType/OpenType font used as a <em>data-object font</em>: the
 * {@code MDR} repeating group a page maps it with, and the inline resource that carries the font
 * file itself when it is embedded. A FOCA coded font is mapped by name with an {@code MCF}
 * ({@link PageBuilder#mapCodedFont}); a TrueType font is mapped with an {@code MDR} instead, by its
 * full font name, and PTOCA text in it is UTF-16BE.
 *
 * <p>The layouts follow "Using OpenType Fonts in an AFP System" (G544-5876) and the MO:DCA
 * Reference, and match what Apache FOP writes for a TrueType font (its {@code AFPTrailerFont},
 * {@code ActiveEnvironmentGroup} and {@code Registry}, and the field and triplet sequence its
 * {@code AFPTrueTypeTestCase} expects), cross-checked against a production sample (the AFPWorld
 * healthcare letter, whose pages map their TrueType fonts with an MDR and whose BOC has the same
 * shape):
 * <ul>
 *   <li><b>MDR repeating group</b>: its 2-byte length, then the Coded Graphic Character Set
 *   Global ID triplet (X'01', CCSID 1200: the text is UTF-16BE), a Fully Qualified Name triplet
 *   (X'02', type X'DE', data-object external resource reference) with the full font name in
 *   UTF-16BE, another (X'02', type X'BE', data-object internal resource reference) whose one
 *   byte is the local ID PTOCA's Set Coded Font Local selects, the Object Classification triplet
 *   (X'10', class X'41' data-object font, the TrueType/OpenType OID), and the Data-Object Font
 *   Descriptor triplet (X'8B': technology X'20' TrueType/OpenType, the size in 1440ths of an inch,
 *   encoding environment X'0003' Microsoft and encoding ID X'0001' Unicode).</li>
 *   <li><b>Inline resource</b>: {@code BRS} (8-byte name, 2 reserved bytes, a Resource Object Type
 *   triplet X'21' with type X'92' object container, the Object Classification triplet, the X'01'
 *   triplet with CCSID 1200, which says the name after it is UTF-16BE, and a Fully Qualified Name
 *   triplet X'02' type X'01' with the full font name, which is how the print server matches the
 *   MDR to it), then {@code BOC} (the same name and an Object Classification that says the data
 *   is in the container's OCD fields), the font file in {@code OCD} fields, {@code EOC} and
 *   {@code ERS}. It goes in the print file level resource group, before the {@code BDT}.</li>
 * </ul>
 * A font that is only referenced has no resource in the file: the printer or print server finds
 * it by its full font name in its font library (on InfoPrint and ProcessDirector systems, the
 * {@code IBM_DataObjectFont.rat} Resource Access Table).
 */
public final class DataObjectFont {

    /**
     * The registered OID of a TrueType/OpenType font, 1.3.18.0.4.1.1.51, in its ASN.1 encoding.
     * (A TrueType collection, .ttc, has a different one, 1.3.18.0.4.1.1.53, and isn't written.)
     */
    static final byte[] TRUETYPE_OID = {0x06, 0x07, 0x2B, 0x12, 0x00, 0x04, 0x01, 0x01, 0x33};
    /** The Object Classification triplet's class for a data-object font. */
    static final int CLASS_DATA_OBJECT_FONT = 0x41;
    /** The Resource Object Type triplet's type for an object container. */
    static final int OBJECT_TYPE_CONTAINER = 0x92;
    /** The Data-Object Font Descriptor's font technology for TrueType/OpenType. */
    static final int TECHNOLOGY_TRUETYPE = 0x20;
    /** CCSID 1200: UTF-16, big-endian. */
    static final int CCSID_UTF16BE = 1200;
    /** How much of the font file goes in one OCD field, as Apache FOP writes it. */
    static final int OCD_CHUNK = 8192;
    /** The largest font size the descriptor's 2-byte field holds, in points (1440ths / 20). */
    public static final int MAX_POINT_SIZE = 0xFFFF / 20;

    private static final int TRIPLET_CGCSGID = 0x01;
    private static final int TRIPLET_FQN = 0x02;
    private static final int TRIPLET_OBJECT_CLASSIFICATION = 0x10;
    private static final int TRIPLET_RESOURCE_OBJECT_TYPE = 0x21;
    private static final int TRIPLET_DATA_OBJECT_FONT = 0x8B;
    private static final int FQN_REPLACE_FIRST_GID = 0x01;
    private static final int FQN_DATA_OBJECT_INTERNAL_REF = 0xBE;
    private static final int FQN_DATA_OBJECT_EXTERNAL_REF = 0xDE;
    private static final int FQN_FORMAT_CHARACTER_STRING = 0x00;
    /** The shortest Object Classification triplet: up to and including the 16-byte OID field. */
    private static final int OBJECT_CLASSIFICATION_LENGTH = 24;
    /** A triplet's length is one byte, and counts its own length and ID bytes. */
    private static final int MAX_TRIPLET_LENGTH = 255;

    /**
     * Structure flags: two bits each for "carried in an object container", "the container has an
     * object environment group" and "the data is in OCD fields", B'11' for yes and B'01' for no.
     * The BOC's: the font is in the container, in OCD fields, with no OEG.
     */
    static final int STRUCTURE_CONTAINER = 0xDC00;
    /**
     * The MDR's and the BRS's: B'01' for all three, as Apache FOP writes them (only the BOC
     * describes the container itself).
     */
    static final int STRUCTURE_REFERENCE = 0x5400;

    private DataObjectFont() {}

    /**
     * One MDR repeating group that maps the TrueType font {@code fullName} at {@code pointSize}
     * under {@code localId}, the ID PTOCA's SCFL selects it with.
     *
     * @throws IllegalArgumentException if the name is empty or too long for a triplet, the local
     *     ID isn't 1 to 254, or the size isn't 1 to {@link #MAX_POINT_SIZE} points
     */
    public static byte[] mapDataResource(String fullName, int localId, int pointSize) {
        if (localId < 1 || localId > 254) {
            throw new IllegalArgumentException("a font local ID is 1 to 254, not " + localId);
        }
        if (pointSize < 1 || pointSize > MAX_POINT_SIZE) {
            throw new IllegalArgumentException("a font size is 1 to " + MAX_POINT_SIZE
                    + " points, not " + pointSize);
        }
        ByteArrayOutputStream group = new ByteArrayOutputStream();
        group.writeBytes(utf16Encoding());
        group.writeBytes(nameTriplet(FQN_DATA_OBJECT_EXTERNAL_REF, fullName));
        group.writeBytes(new byte[] {5, TRIPLET_FQN, (byte) FQN_DATA_OBJECT_INTERNAL_REF,
            FQN_FORMAT_CHARACTER_STRING, (byte) localId});
        group.writeBytes(objectClassification(STRUCTURE_REFERENCE));
        group.writeBytes(fontDescriptor(pointSize));
        int length = 2 + group.size();
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        out.write(length >> 8);
        out.write(length);
        out.writeBytes(group.toByteArray());
        return out.toByteArray();
    }

    /**
     * Writes the font file {@code program} as one inline resource named {@code token} (an 8-byte
     * name token), labelled with the full font name the pages' MDR uses. It belongs inside a
     * print file level resource group ({@code BRG} ... {@code ERG}).
     *
     * @throws IllegalArgumentException if the program is empty or isn't a TrueType or OpenType
     *     font file (a collection, {@code ttcf}, isn't one)
     */
    public static void writeResource(AfpWriter out, String token, String fullName, byte[] program)
            throws IOException {
        requireFontFile(program);
        byte[] name = AfpWriter.name(token);
        out.write(FieldType.BRS, concat(name, new byte[2],
                new byte[] {10, TRIPLET_RESOURCE_OBJECT_TYPE, (byte) OBJECT_TYPE_CONTAINER,
                    0, 0, 0, 0, 0, 0, 0},
                objectClassification(STRUCTURE_REFERENCE),
                utf16Encoding(),
                nameTriplet(FQN_REPLACE_FIRST_GID, fullName)));
        out.write(FieldType.BOC, concat(name, objectClassification(STRUCTURE_CONTAINER)));
        for (int at = 0; at < program.length; at += OCD_CHUNK) {
            out.write(FieldType.OCD,
                    Arrays.copyOfRange(program, at, Math.min(program.length, at + OCD_CHUNK)));
        }
        out.write(FieldType.EOC, new byte[0]);
        out.write(FieldType.ERS, name);
    }

    /**
     * The font local IDs an MDR's repeating groups map with a data-object internal resource
     * reference (X'02' type X'BE'). Groups or triplets that run past their end stop the scan, so
     * a damaged MDR gives the IDs read before the damage.
     */
    public static BitSet localIds(byte[] mdr) {
        BitSet ids = new BitSet(256);
        for (int group = 0; group + 2 <= mdr.length; ) {
            int length = ((mdr[group] & 0xFF) << 8) | (mdr[group + 1] & 0xFF);
            if (length < 2 || group + length > mdr.length) {
                break;
            }
            int end = group + length;
            for (int t = group + 2; t + 2 <= end; ) {
                int triplet = mdr[t] & 0xFF;
                if (triplet < 2 || t + triplet > end) {
                    break;
                }
                if (triplet >= 5 && (mdr[t + 1] & 0xFF) == TRIPLET_FQN
                        && (mdr[t + 2] & 0xFF) == FQN_DATA_OBJECT_INTERNAL_REF) {
                    ids.set(mdr[t + 4] & 0xFF);
                }
                t += triplet;
            }
            group = end;
        }
        return ids;
    }

    /** Text for a page in a data-object font: UTF-16BE, as the MDR's CCSID 1200 says. */
    public static byte[] encode(String text) {
        return text.getBytes(StandardCharsets.UTF_16BE);
    }

    /**
     * The Coded Graphic Character Set Global ID triplet in its CCSID form (length 6, X'01', GCSGID
     * X'0000', CCSID 1200): the names and text after it are UTF-16BE.
     */
    private static byte[] utf16Encoding() {
        return new byte[] {6, TRIPLET_CGCSGID, 0, 0, (byte) (CCSID_UTF16BE >> 8),
            (byte) CCSID_UTF16BE};
    }

    /** A Fully Qualified Name triplet: length, X'02', type, format X'00', the name in UTF-16BE. */
    private static byte[] nameTriplet(int fqnType, String name) {
        if (name.isEmpty()) {
            throw new IllegalArgumentException("a font's full name is empty");
        }
        byte[] text = encode(name);
        if (4 + text.length > MAX_TRIPLET_LENGTH) {
            throw new IllegalArgumentException("the font name " + Ebcdic.quote(name) + " is "
                    + text.length + " bytes in UTF-16BE; a name triplet holds at most "
                    + (MAX_TRIPLET_LENGTH - 4));
        }
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        out.write(4 + text.length);
        out.write(TRIPLET_FQN);
        out.write(fqnType);
        out.write(FQN_FORMAT_CHARACTER_STRING);
        out.writeBytes(text);
        return out.toByteArray();
    }

    /**
     * The Object Classification triplet, in its short form: length, X'10', reserved, the class,
     * 2 reserved bytes, the structure flags, and the OID padded with zeros to 16 bytes.
     */
    private static byte[] objectClassification(int structure) {
        byte[] triplet = new byte[OBJECT_CLASSIFICATION_LENGTH];
        triplet[0] = OBJECT_CLASSIFICATION_LENGTH;
        triplet[1] = TRIPLET_OBJECT_CLASSIFICATION;
        triplet[3] = (byte) CLASS_DATA_OBJECT_FONT;
        triplet[6] = (byte) (structure >> 8);
        triplet[7] = (byte) structure;
        System.arraycopy(TRUETYPE_OID, 0, triplet, 8, TRUETYPE_OID.length);
        return triplet;
    }

    /**
     * The Data-Object Font Descriptor: length 16, X'8B', flags 0, technology, vertical size in
     * 1440ths of an inch, horizontal scale 0 (the same as the size), rotation 0, encoding
     * environment X'0003' and encoding ID X'0001', 2 reserved bytes.
     */
    private static byte[] fontDescriptor(int pointSize) {
        int size = pointSize * 20;
        return new byte[] {16, (byte) TRIPLET_DATA_OBJECT_FONT, 0, TECHNOLOGY_TRUETYPE,
            (byte) (size >> 8), (byte) size, 0, 0, 0, 0, 0, 3, 0, 1, 0, 0};
    }

    /** A TrueType font starts with 0x00010000 or "true"; an OpenType font with CFF with "OTTO". */
    private static void requireFontFile(byte[] program) {
        if (program.length < 4) {
            throw new IllegalArgumentException("a font file is " + program.length
                    + " bytes; it can't be a TrueType font");
        }
        String tag = new String(program, 0, 4, StandardCharsets.ISO_8859_1);
        boolean trueType = program[0] == 0 && program[1] == 1 && program[2] == 0
                && program[3] == 0;
        if (!trueType && !tag.equals("true") && !tag.equals("OTTO")) {
            String start = tag.equals("ttcf")
                    ? "'ttcf', a TrueType collection, which needs its own OID"
                    : String.format(Locale.ROOT, "%02X%02X%02X%02X",
                            program[0], program[1], program[2], program[3]);
            throw new IllegalArgumentException("the font file starts with " + start
                    + "; only a TrueType or OpenType font file can be embedded");
        }
    }

    private static byte[] concat(byte[]... parts) {
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        for (byte[] part : parts) {
            out.writeBytes(part);
        }
        return out.toByteArray();
    }
}
