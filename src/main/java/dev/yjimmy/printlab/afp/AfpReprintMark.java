package dev.yjimmy.printlab.afp;

import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.util.ArrayList;
import java.util.BitSet;
import java.util.List;
import java.util.OptionalInt;

/**
 * Marks an AFP document as a reprint (PRD-15, FR-9 to FR-13). Every copy gets:
 * <ul>
 *   <li>a {@code Reprint} TLE after its first named page group's BNG, valued with the parent job's
 *   id, so inserters and archives can tell it's a reprint;</li>
 *   <li>on every page, one presentation text object with the mark, added after the page's
 *   existing objects and just before its EPG. The page's own text is never edited.</li>
 * </ul>
 * The mark uses the coded font the page already maps in its MCF. A page that maps none gets the
 * generator's coded font under a local ID unused by its MCF and by any TrueType font its MDR
 * maps. The mark's position is in inches from the page's top-left corner, converted with the
 * page's own units from its PGD.
 *
 * <p>The document is streamed one field at a time, and one page at a time is held in memory.
 * Every field other than the ones inserted is copied byte for byte, except a Reprint TLE from an
 * earlier mark, which is replaced by this one.
 */
public final class AfpReprintMark {

    /** The name of the TLE that marks a reprint. */
    public static final String REPRINT_TLE_NAME = "Reprint";
    /** The margin a right-aligned mark keeps from the page's right edge, in inches. */
    public static final double RIGHT_MARGIN_INCHES = 2.5;
    /** The default distance of the mark from the page's top edge, in inches. */
    public static final double DEFAULT_TOP_INCHES = 0.2;

    /**
     * Where the mark sits, in inches from the page's top-left corner. A null {@code x} puts the
     * mark {@link #RIGHT_MARGIN_INCHES} in from the right edge, whatever the page's width.
     */
    public record Position(Double x, double y) {

        public static final Position DEFAULT = new Position(null, DEFAULT_TOP_INCHES);
        /** The default for the overlay style: 1 inch from the top-left corner, clear of the text. */
        public static final Position OVERLAY_DEFAULT = new Position(1.0, 1.0);
    }

    /** One field of a page, either as read from the input or new. */
    private record Piece(FieldType type, byte[] data, StructuredField original) {

        static Piece read(StructuredField field) {
            return new Piece(field.type(), null, field);
        }

        static Piece of(FieldType type, byte[] data) {
            return new Piece(type, data, null);
        }

        void writeTo(AfpWriter out) throws IOException {
            if (original != null) {
                out.write(original);
            } else {
                out.write(type, data);
            }
        }

        byte[] bytes() {
            return original != null ? original.data() : data;
        }
    }

    private AfpReprintMark() {}

    /** How the reprint is marked on each page. */
    public enum Style {
        /** A presentation text object with the mark on each page (PRD-15). */
        TEXT,
        /**
         * A reprint page overlay, defined once in the print file level resource group (before the
         * BDT) and placed on every page with an MPO and an IPO (PRD-21).
         */
        OVERLAY
    }

    /** Marks the document with the text style, as PRD-15 does. */
    public static void mark(InputStream in, OutputStream out, String parentJobId, String text,
            Position position) throws IOException {
        mark(in, out, parentJobId, text, position, Style.TEXT);
    }

    /**
     * Copies the AFP document {@code in} to {@code out} with the reprint marks added. The output
     * is not closed.
     *
     * <p>With {@link Style#OVERLAY}, the {@value OverlayWriter#NAME} overlay is written into the
     * print file level resource group before the BDT (a new one if there is none), unless the
     * file already has it, and each page that doesn't already include it gets an MPO and an IPO.
     *
     * @param parentJobId the id of the job the reprint came from, which the TLE holds
     * @param text the mark's text, in the EBCDIC code page the generator uses
     * @throws IllegalStateException if the document has no page group to carry the TLE, or a page
     *     has no PGD, no environment group, or a mark that would fall off the page
     * @throws IOException if the input can't be read or the output can't be written
     */
    public static void mark(InputStream in, OutputStream out, String parentJobId, String text,
            Position position, Style style) throws IOException {
        AfpWriter writer = new AfpWriter(out);
        boolean tleWritten = false;
        boolean overlayPresent = false;
        boolean overlayDone = style == Style.TEXT;
        List<Piece> page = null;
        try (AfpReader reader = new AfpReader(in)) {
            while (reader.hasNext()) {
                StructuredField field = reader.next();
                if (page != null) {
                    page.add(Piece.read(field));
                    if (field.type() == FieldType.EPG) {
                        for (Piece piece : style == Style.TEXT
                                ? markPage(page, text, position)
                                : markPageWithOverlay(page, position)) {
                            piece.writeTo(writer);
                        }
                        page = null;
                    }
                    continue;
                }
                // MO:DCA IS/3 allows a resource group only at print file level, before the first
                // BDT. The overlay goes into that group, just before its ERG, or into a new group
                // just before the BDT if there is none. A file with no BDT gets the group before
                // its first page group.
                if (!overlayDone && field.type() == FieldType.ERG) {
                    if (!overlayPresent) {
                        OverlayWriter.writeResource(writer, text);
                    }
                    overlayDone = true;
                } else if (!overlayDone && (field.type() == FieldType.BDT
                        || field.type() == FieldType.BNG || field.type() == FieldType.BPG)) {
                    if (!overlayPresent) {
                        OverlayWriter.writeResourceGroup(writer, text);
                    }
                    overlayDone = true;
                }
                if (OverlayWriter.beginsOverlay(field)) {
                    overlayPresent = true;
                }
                if (field.type() == FieldType.BPG) {
                    page = new ArrayList<>();
                    page.add(Piece.read(field));
                    continue;
                }
                if (isReprintTle(field)) {
                    // An earlier reprint's TLE is replaced, not copied, so a document marked again
                    // carries one Reprint TLE, with this job's parent.
                    continue;
                }
                writer.write(field);
                if (field.type() == FieldType.BNG && !tleWritten) {
                    writer.write(FieldType.TLE, TleEncoder.encode(REPRINT_TLE_NAME, parentJobId));
                    tleWritten = true;
                }
            }
        }
        if (page != null) {
            throw new IllegalStateException("the AFP document ends inside a page group");
        }
        if (!tleWritten) {
            throw new IllegalStateException("the AFP document has no named page group to carry"
                    + " the Reprint TLE");
        }
        writer.flush();
    }

    /** Whether a field is a Reprint TLE, which the mark replaces with this job's own. */
    private static boolean isReprintTle(StructuredField field) {
        if (field.type() != FieldType.TLE) {
            return false;
        }
        try {
            return REPRINT_TLE_NAME.equals(TleDecoder.decode(field).name());
        } catch (IllegalArgumentException e) {
            return false;
        }
    }

    /** The page's pieces with the mark added, in the order they are to be written. */
    private static List<Piece> markPage(List<Piece> page, String text, Position position) {
        PageBuilder.PageSize size = pageSize(page);
        int bagStart = indexOf(page, FieldType.BAG, 0);
        if (bagStart < 0) {
            throw new IllegalStateException("a page has no environment group (BAG), so it has no"
                    + " font to mark with");
        }
        int bagEnd = indexOf(page, FieldType.EAG, bagStart);
        if (bagEnd < 0) {
            throw new IllegalStateException("a page's environment group is not ended (EAG)");
        }

        List<Piece> marked = new ArrayList<>(page);
        // TrueType fonts mapped by an MDR take local IDs from the same set PTOCA selects from,
        // and the mark's text is EBCDIC, so it never uses one: it gets a coded font of its own.
        BitSet trueTypeIds = new BitSet();
        for (int i = bagStart; i < bagEnd; i++) {
            if (marked.get(i).type() == FieldType.MDR) {
                trueTypeIds.or(DataObjectFont.localIds(marked.get(i).bytes()));
            }
        }
        int fontId;
        int mcf = indexOf(marked, FieldType.MCF, bagStart);
        if (mcf >= 0 && mcf < bagEnd) {
            OptionalInt existing = PageBuilder.codedFontLocalId(marked.get(mcf).bytes());
            if (existing.isPresent()) {
                fontId = existing.getAsInt();
            } else {
                // The page maps no font: add the generator's under an unused local ID.
                PageBuilder.McfWithFont added = PageBuilder.withFontAdded(
                        marked.get(mcf).bytes(), trueTypeIds);
                marked.set(mcf, Piece.of(FieldType.MCF, added.data()));
                fontId = added.localId();
            }
        } else {
            // No MCF in the environment: add one that maps the generator's font.
            PageBuilder.McfWithFont added = PageBuilder.withFontAdded(new byte[0], trueTypeIds);
            marked.add(bagEnd, Piece.of(FieldType.MCF, added.data()));
            fontId = added.localId();
        }

        double xInches = position.x() != null ? position.x()
                : size.width() / size.xUnitsPerInch() - RIGHT_MARGIN_INCHES;
        int x = (int) Math.round(xInches * size.xUnitsPerInch());
        int y = (int) Math.round(position.y() * size.yUnitsPerInch());
        if (x < 0 || y < 0 || x >= size.width() || y >= size.height()) {
            throw new IllegalStateException("the reprint mark at (" + xInches + ", "
                    + position.y() + ") inches falls off the page");
        }
        byte[] ptoca = PageBuilder.ptoca(fontId, List.of(new PageBuilder.TextRun(x, y,
                Ebcdic.encodeStrict(text, Ebcdic.IBM037))));

        int end = marked.size() - 1;
        if (marked.get(end).type() != FieldType.EPG) {
            throw new IllegalStateException("a page does not end with EPG");
        }
        marked.add(end, Piece.of(FieldType.BPT, new byte[0]));
        marked.add(end + 1, Piece.of(FieldType.PTX, ptoca));
        marked.add(end + 2, Piece.of(FieldType.EPT, new byte[0]));
        return marked;
    }

    /**
     * The page with the reprint overlay mapped and included: an MPO inside its environment group,
     * and an IPO after the group. A page that already includes the overlay is returned as it is.
     */
    private static List<Piece> markPageWithOverlay(List<Piece> page, Position position) {
        PageBuilder.PageSize size = pageSize(page);
        int bagStart = indexOf(page, FieldType.BAG, 0);
        if (bagStart < 0) {
            throw new IllegalStateException("a page has no environment group (BAG), so the reprint"
                    + " overlay has nowhere to be mapped");
        }
        int bagEnd = indexOf(page, FieldType.EAG, bagStart);
        if (bagEnd < 0) {
            throw new IllegalStateException("a page's environment group is not ended (EAG)");
        }
        for (Piece piece : page) {
            if (piece.type() == FieldType.IPO && OverlayWriter.isReprintName(piece.bytes())) {
                return page;
            }
        }

        double xInches = position.x() != null ? position.x()
                : size.width() / size.xUnitsPerInch() - RIGHT_MARGIN_INCHES;
        int x = (int) Math.round(xInches * size.xUnitsPerInch());
        int y = (int) Math.round(position.y() * size.yUnitsPerInch());
        // The overlay is 2 by 0.5 inches, in its own units; the page's units may differ.
        double overlayUnitsPerInch = PageBuilder.UNITS_PER_10_INCHES / 10.0;
        int overlayWidth = (int) Math.round(OverlayWriter.WIDTH / overlayUnitsPerInch
                * size.xUnitsPerInch());
        int overlayHeight = (int) Math.round(OverlayWriter.HEIGHT / overlayUnitsPerInch
                * size.yUnitsPerInch());
        if (x < 0 || y < 0 || x + overlayWidth > size.width()
                || y + overlayHeight > size.height()) {
            throw new IllegalStateException("the reprint overlay at (" + xInches + ", "
                    + position.y() + ") inches falls off the page");
        }

        List<Piece> marked = new ArrayList<>(page);
        marked.add(bagEnd, Piece.of(FieldType.MPO,
                OverlayWriter.mapPageOverlay(OverlayWriter.NAME, OverlayWriter.LOCAL_ID)));
        // The EAG has moved one place along, so the IPO goes two places past the MPO's slot.
        marked.add(bagEnd + 2, Piece.of(FieldType.IPO,
                OverlayWriter.includePageOverlay(OverlayWriter.NAME, x, y)));
        return marked;
    }

    private static PageBuilder.PageSize pageSize(List<Piece> page) {
        int pgd = indexOf(page, FieldType.PGD, 0);
        if (pgd < 0) {
            throw new IllegalStateException("a page has no page descriptor (PGD), so its size and"
                    + " units are unknown");
        }
        return PageBuilder.decodePgd(page.get(pgd).bytes());
    }

    private static int indexOf(List<Piece> pieces, FieldType type, int from) {
        for (int i = from; i < pieces.size(); i++) {
            if (pieces.get(i).type() == type) {
                return i;
            }
        }
        return -1;
    }
}
