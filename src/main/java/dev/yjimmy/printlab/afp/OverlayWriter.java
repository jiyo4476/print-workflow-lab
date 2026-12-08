package dev.yjimmy.printlab.afp;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;

/**
 * The MO:DCA pieces of a reprint page overlay (PRD-21): the {@code REPRINT} overlay resource,
 * written once in an inline resource group, and the {@code MPO} and {@code IPO} structured fields
 * that map it and place it on a page. The layouts follow the MO:DCA Reference:
 * <ul>
 *   <li>{@code BRS} and {@code ERS} carry the 8-byte resource name, and a Resource Object Type
 *   triplet (X'21') whose object type X'FC' is an overlay;</li>
 *   <li>{@code BMO} and {@code EMO} carry the 8-byte overlay name; the overlay's own environment
 *   group (BAG to EAG) holds its font, its size and its text presentation;</li>
 *   <li>{@code MPO} is a repeating group: its 2-byte length, a Fully Qualified Name triplet
 *   (X'02', type X'84') naming the overlay, and a Resource Local Identifier triplet (X'24', type
 *   X'02', page overlay);</li>
 *   <li>{@code IPO} is the overlay name, the X and Y origin as 3-byte signed values in page units,
 *   and a 2-byte orientation (X'0000', no rotation).</li>
 * </ul>
 * The overlay is {@value #WIDTH} by {@value #HEIGHT} units (2 by 0.5 inches at 1440 units per
 * inch), the same units every page this project writes uses.
 */
public final class OverlayWriter {

    /** The name of the reprint overlay. */
    public static final String NAME = "REPRINT";
    /** The overlay's width and height in its own units: 2 by 0.5 inches at 1440 per inch. */
    public static final int WIDTH = 2880;
    public static final int HEIGHT = 720;
    /** Where the mark's text starts inside the overlay: 0.1 inch in, baseline 0.35 inch down. */
    static final int TEXT_X = 144;
    static final int TEXT_Y = 504;
    /** The local ID a page maps the overlay under in its MPO. */
    public static final int LOCAL_ID = 1;

    private static final int TRIPLET_FQN = 0x02;
    private static final int FQN_OVERLAY_REFERENCE = 0x84;
    private static final int TRIPLET_RESOURCE_LOCAL_ID = 0x24;
    private static final int LID_PAGE_OVERLAY = 0x02;
    private static final int TRIPLET_RESOURCE_OBJECT_TYPE = 0x21;
    /** The Resource Object Type triplet's object type for an overlay. */
    public static final int OBJECT_TYPE_OVERLAY = 0xFC;
    private static final int RESOURCE_OBJECT_TYPE_LENGTH = 10;
    private static final int NAME_LENGTH = AfpWriter.NAME_LENGTH;

    private OverlayWriter() {}

    /** An overlay's placement on a page: its name and the origin it is included at. */
    public record Placement(String name, int x, int y) {}

    /** A page's mapping of an overlay: its name and the local ID the page maps it under. */
    public record Mapping(String name, int localId) {}

    /**
     * Writes the overlay as one inline resource group: {@code BRG}, the resource envelope
     * ({@code BRS}), the overlay ({@code BMO} to {@code EMO}), then {@code ERS} and {@code ERG}.
     * The overlay's text is {@code text}, drawn in the overlay's own font.
     */
    public static void writeResourceGroup(AfpWriter out, String text) throws IOException {
        out.write(FieldType.BRG, new byte[0]);
        writeResource(out, text);
        out.write(FieldType.ERG, new byte[0]);
    }

    /**
     * Writes the overlay as one resource ({@code BRS} to {@code ERS}), without a group around it.
     * It goes inside a document's existing resource group when there is one (PRD-21, FR-2).
     */
    public static void writeResource(AfpWriter out, String text) throws IOException {
        byte[] name = AfpWriter.name(NAME);
        PageBuilder.McfWithFont font = PageBuilder.withFontAdded(new byte[0]);

        out.write(FieldType.BRS, concat(name, new byte[2], resourceObjectType()));
        out.write(FieldType.BMO, name);
        out.write(FieldType.BAG, new byte[0]);
        out.write(FieldType.MCF, font.data());
        out.write(FieldType.PGD, PageBuilder.pageDescriptor(WIDTH, HEIGHT));
        out.write(FieldType.PTD, PageBuilder.textDescriptor(WIDTH, HEIGHT));
        out.write(FieldType.EAG, new byte[0]);
        out.write(FieldType.BPT, new byte[0]);
        out.write(FieldType.PTX, PageBuilder.ptoca(font.localId(), List.of(
                new PageBuilder.TextRun(TEXT_X, TEXT_Y, Ebcdic.encodeStrict(text,
                        Ebcdic.IBM037)))));
        out.write(FieldType.EPT, new byte[0]);
        out.write(FieldType.EMO, name);
        out.write(FieldType.ERS, name);
    }

    /** The MPO data that maps the overlay {@code name} under {@code localId} on one page. */
    public static byte[] mapPageOverlay(String name, int localId) {
        ByteArrayOutputStream group = new ByteArrayOutputStream();
        byte[] overlay = AfpWriter.name(name);
        group.write(4 + overlay.length);
        group.write(TRIPLET_FQN);
        group.write(FQN_OVERLAY_REFERENCE);
        group.write(0x00);
        group.writeBytes(overlay);
        group.write(4);
        group.write(TRIPLET_RESOURCE_LOCAL_ID);
        group.write(LID_PAGE_OVERLAY);
        group.write(localId);
        int length = 2 + group.size();
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        out.write(length >> 8);
        out.write(length);
        out.writeBytes(group.toByteArray());
        return out.toByteArray();
    }

    /** The IPO data that includes the overlay {@code name} at ({@code x}, {@code y}). */
    public static byte[] includePageOverlay(String name, int x, int y) {
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        out.writeBytes(AfpWriter.name(name));
        write24(out, checkedOrigin(x, "x"));
        write24(out, checkedOrigin(y, "y"));
        out.writeBytes(new byte[2]);
        return out.toByteArray();
    }

    /** Whether a field is the {@code BMO} that begins the reprint overlay. */
    public static boolean beginsOverlay(StructuredField field) {
        return field.type() == FieldType.BMO && isReprintName(field.data());
    }

    /** Whether a field is an {@code IPO} that includes the reprint overlay. */
    public static boolean includesOverlay(StructuredField field) {
        return field.type() == FieldType.IPO && isReprintName(field.data());
    }

    /**
     * The object type of a BRS's Resource Object Type triplet (X'21'), or -1 if it has none. The
     * triplets start at offset 10, after the 8-byte name and the 2-byte identifier.
     */
    public static int resourceObjectType(byte[] brs) {
        for (int t = 10; t + 2 <= brs.length; ) {
            int length = brs[t] & 0xFF;
            if (length < 2 || t + length > brs.length) {
                return -1;
            }
            if ((brs[t + 1] & 0xFF) == TRIPLET_RESOURCE_OBJECT_TYPE && length >= 3) {
                return brs[t + 2] & 0xFF;
            }
            t += length;
        }
        return -1;
    }

    /** Reads an IPO's name and origin. */
    public static Placement readIncludePageOverlay(byte[] data) {
        requireLength(data, 16, "an IPO");
        return new Placement(name(data, 0), read24(data, 8), read24(data, 11));
    }

    /** Reads an MPO's repeating groups: each overlay name and the local ID it is mapped under. */
    public static List<Mapping> readMapPageOverlay(byte[] data) {
        List<Mapping> mappings = new ArrayList<>();
        for (int group = 0; group + 2 <= data.length; ) {
            int length = ((data[group] & 0xFF) << 8) | (data[group + 1] & 0xFF);
            if (length < 2 || group + length > data.length) {
                throw new IllegalArgumentException("an MPO repeating group runs past the end");
            }
            String overlay = null;
            int localId = -1;
            for (int t = group + 2; t + 2 <= group + length; ) {
                int triplet = data[t] & 0xFF;
                if (triplet < 2 || t + triplet > group + length) {
                    throw new IllegalArgumentException("an MPO triplet runs past its group");
                }
                int id = data[t + 1] & 0xFF;
                int type = triplet >= 3 ? data[t + 2] & 0xFF : -1;
                if (id == TRIPLET_FQN && type == FQN_OVERLAY_REFERENCE) {
                    // Length, ID, type, format, then the 8-byte name.
                    if (triplet < 4 + NAME_LENGTH) {
                        throw new IllegalArgumentException("an MPO overlay name triplet is too"
                                + " short for an 8-byte name (length " + triplet + ")");
                    }
                    overlay = name(data, t + 4);
                } else if (id == TRIPLET_RESOURCE_LOCAL_ID && type == LID_PAGE_OVERLAY) {
                    // Length, ID, type, then the local ID.
                    if (triplet < 4) {
                        throw new IllegalArgumentException("an MPO local ID triplet is too short"
                                + " for its ID (length " + triplet + ")");
                    }
                    localId = data[t + 3] & 0xFF;
                }
                t += triplet;
            }
            if (overlay == null || localId < 0) {
                throw new IllegalArgumentException("an MPO group needs an overlay name and a"
                        + " local ID");
            }
            mappings.add(new Mapping(overlay, localId));
            group += length;
        }
        return mappings;
    }

    /** The overlay name in an 8-byte name token, trimmed. */
    private static String name(byte[] data, int at) {
        return Ebcdic.decode(data, at, NAME_LENGTH, Ebcdic.IBM037).strip();
    }

    /** Whether the data starts with the reprint overlay's name token. */
    public static boolean isReprintName(byte[] data) {
        return data.length >= NAME_LENGTH
                && Arrays.equals(Arrays.copyOf(data, NAME_LENGTH), AfpWriter.name(NAME));
    }

    private static byte[] resourceObjectType() {
        return new byte[] {
            RESOURCE_OBJECT_TYPE_LENGTH, TRIPLET_RESOURCE_OBJECT_TYPE,
            (byte) OBJECT_TYPE_OVERLAY, 0, 0, 0, 0, 0, 0, 0};
    }

    /** The IPO origin is a 3-byte signed value. */
    private static final int MIN_ORIGIN = -(1 << 23);
    private static final int MAX_ORIGIN = (1 << 23) - 1;

    private static int checkedOrigin(int value, String axis) {
        if (value < MIN_ORIGIN || value > MAX_ORIGIN) {
            throw new IllegalArgumentException("the overlay's " + axis + " origin " + value
                    + " is outside the IPO range " + MIN_ORIGIN + " to " + MAX_ORIGIN);
        }
        return value;
    }

    private static void write24(ByteArrayOutputStream out, int value) {
        out.write(value >> 16);
        out.write(value >> 8);
        out.write(value);
    }

    /** A 3-byte signed big-endian value. */
    private static int read24(byte[] data, int at) {
        int value = ((data[at] & 0xFF) << 16) | ((data[at + 1] & 0xFF) << 8)
                | (data[at + 2] & 0xFF);
        return (value << 8) >> 8;
    }

    private static void requireLength(byte[] data, int length, String what) {
        if (data.length < length) {
            throw new IllegalArgumentException(what + " is " + length + " bytes or more, not "
                    + data.length);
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
