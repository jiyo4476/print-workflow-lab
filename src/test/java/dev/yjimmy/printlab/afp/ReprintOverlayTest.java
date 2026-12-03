package dev.yjimmy.printlab.afp;

import static org.assertj.core.api.Assertions.assertThat;
import static org.junit.Assert.assertThrows;

import dev.yjimmy.printlab.testdata.StatementAfpGenerator;
import dev.yjimmy.printlab.testdata.StatementDataGenerator;
import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import org.junit.Test;

/** The PRD-21 reprint overlay: defined once, mapped and included on every page. */
public class ReprintOverlayTest {

    private static final String PARENT = "job-parent";

    private static byte[] generated(int statements, long seed) throws IOException {
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        StatementAfpGenerator.write(new StatementDataGenerator(seed).generate(statements, 0), out);
        return out.toByteArray();
    }

    private static byte[] markOverlay(byte[] afp) throws IOException {
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        AfpReprintMark.mark(new ByteArrayInputStream(afp), out, PARENT, OverlayWriter.NAME,
                AfpReprintMark.Position.DEFAULT, AfpReprintMark.Style.OVERLAY);
        return out.toByteArray();
    }

    private static byte[] markOverlayAt(byte[] afp, AfpReprintMark.Position position)
            throws IOException {
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        AfpReprintMark.mark(new ByteArrayInputStream(afp), out, PARENT, OverlayWriter.NAME,
                position, AfpReprintMark.Style.OVERLAY);
        return out.toByteArray();
    }

    /** Whether a field is a Reprint TLE. */
    private static boolean isReprintTle(StructuredField field) {
        if (field.type() != FieldType.TLE) {
            return false;
        }
        try {
            return "Reprint".equals(TleDecoder.decode(field).name());
        } catch (IllegalArgumentException e) {
            return false;
        }
    }

    private static List<StructuredField> fields(byte[] afp) throws IOException {
        List<StructuredField> fields = new ArrayList<>();
        try (AfpReader reader = new AfpReader(new ByteArrayInputStream(afp))) {
            reader.forEachRemaining(fields::add);
        }
        return fields;
    }

    private static int count(List<StructuredField> fields, FieldType type) {
        return (int) fields.stream().filter(f -> f.type() == type).count();
    }

    /** The BMO, IPO or BRS that names the reprint overlay. */
    private static int countNamed(List<StructuredField> fields, FieldType type) {
        return (int) fields.stream()
                .filter(f -> f.type() == type && OverlayWriter.isReprintName(f.data()))
                .count();
    }

    @Test
    public void overlayResourceIsInlineOnce() throws IOException {
        List<StructuredField> marked = fields(markOverlay(generated(3, 7)));

        assertThat(countNamed(marked, FieldType.BMO)).as("overlay definitions").isEqualTo(1);
        assertThat(countNamed(marked, FieldType.BRS)).as("overlay resource envelopes").isEqualTo(1);
    }

    @Test
    public void overlayGroupComesBeforeTheDocument() throws IOException {
        // MO:DCA IS/3 allows a resource group only at print file level, before the BDT.
        List<StructuredField> marked = fields(markOverlay(generated(2, 3)));

        int bdt = indexOf(marked, FieldType.BDT);
        assertThat(indexOf(marked, FieldType.BRG)).as("the new resource group").isZero();
        assertThat(indexOfNamed(marked, FieldType.BMO)).as("overlay definition").isLessThan(bdt);
        assertThat(indexOf(marked, FieldType.ERG)).as("end of the resource group")
                .isEqualTo(bdt - 1);
        assertThat(count(marked, FieldType.BRG)).as("resource groups").isEqualTo(1);
    }

    @Test
    public void existingResourceGroupGetsOverlayAdded() throws IOException {
        // A file with its own print file level resource group (before the BDT): the overlay goes
        // into that group, before its ERG, rather than in a second group (PRD-21, FR-2).
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        AfpWriter afp = new AfpWriter(out);
        afp.begin(FieldType.BRG, "RESGRP00");
        afp.end(FieldType.ERG);
        afp.begin(FieldType.BDT, "RUN");
        afp.begin(FieldType.BNG, "S0000001");
        afp.begin(FieldType.BPG, "P0000001");
        afp.write(FieldType.BAG, new byte[0]);
        afp.write(FieldType.PGD, PageBuilder.pageDescriptor(12_240, 15_840));
        afp.end(FieldType.EAG);
        afp.end(FieldType.EPG);
        afp.end(FieldType.ENG);
        afp.end(FieldType.EDT);
        afp.flush();

        List<StructuredField> marked = fields(markOverlay(out.toByteArray()));

        assertThat(count(marked, FieldType.BRG)).as("resource groups").isEqualTo(1);
        int overlay = indexOfNamed(marked, FieldType.BMO);
        int erg = indexOf(marked, FieldType.ERG);
        assertThat(overlay).as("overlay definition").isGreaterThan(indexOf(marked, FieldType.BRG));
        assertThat(overlay).as("overlay definition, before the group's ERG").isLessThan(erg);
    }

    @Test
    public void everyPageMapsAndIncludesTheOverlay() throws IOException {
        List<StructuredField> original = fields(generated(3, 7));
        int pages = count(original, FieldType.BPG);

        List<StructuredField> marked = fields(markOverlay(generated(3, 7)));

        assertThat(pages).isGreaterThan(0);
        assertThat(count(marked, FieldType.MPO)).as("page maps").isEqualTo(pages);
        assertThat(countNamed(marked, FieldType.IPO)).as("page includes").isEqualTo(pages);
        for (StructuredField mpo : marked.stream()
                .filter(f -> f.type() == FieldType.MPO).toList()) {
            assertThat(OverlayWriter.readMapPageOverlay(mpo.data()))
                    .containsExactly(new OverlayWriter.Mapping(OverlayWriter.NAME,
                            OverlayWriter.LOCAL_ID));
        }
    }

    @Test
    public void reprintingTwiceDoesNotDuplicateTheOverlay() throws IOException {
        byte[] once = markOverlay(generated(2, 3));
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        AfpReprintMark.mark(new ByteArrayInputStream(once), out, PARENT, OverlayWriter.NAME,
                AfpReprintMark.Position.DEFAULT, AfpReprintMark.Style.OVERLAY);

        List<StructuredField> twice = fields(out.toByteArray());

        assertThat(countNamed(twice, FieldType.BMO)).as("overlay definitions").isEqualTo(1);
        assertThat(count(twice, FieldType.MPO)).as("page maps")
                .isEqualTo(count(twice, FieldType.BPG));
        assertThat(countNamed(twice, FieldType.IPO)).as("page includes")
                .isEqualTo(count(twice, FieldType.BPG));
        assertThat(twice.stream().filter(ReprintOverlayTest::isReprintTle).count())
                .as("Reprint TLEs").isEqualTo(1);
    }

    @Test
    public void reprintedAfpReadsBackCleanly() throws IOException {
        StringBuilder dump = new StringBuilder();
        int problems;
        try (var in = new ByteArrayInputStream(markOverlay(generated(3, 7)))) {
            problems = new AfpDump().dump(in, dump);
        }

        assertThat(problems).as(dump.toString()).isZero();
    }

    @Test
    public void originalPageFieldsAreUnchanged() throws IOException {
        List<StructuredField> original = fields(generated(2, 3));
        assertThat(count(original, FieldType.BRG)).as("no resource group to start with").isZero();
        List<StructuredField> marked = fields(markOverlay(generated(2, 3)));

        // Take out what the mark inserts: the overlay resource with its group, the MPO and IPO,
        // and the Reprint TLE. What is left must be the original, field for field.
        List<StructuredField> rest = new ArrayList<>();
        boolean inOverlay = false;
        for (StructuredField field : marked) {
            if (field.type() == FieldType.BRS && OverlayWriter.isReprintName(field.data())) {
                inOverlay = true;
            }
            if (inOverlay) {
                inOverlay = field.type() != FieldType.ERS;
                continue;
            }
            if (field.type() == FieldType.MPO || field.type() == FieldType.IPO
                    || field.type() == FieldType.BRG || field.type() == FieldType.ERG
                    || isReprintTle(field)) {
                continue;
            }
            rest.add(field);
        }
        assertThat(rest).as("fields left after removing the mark").hasSameSizeAs(original);
        for (int i = 0; i < original.size(); i++) {
            assertThat(same(rest.get(i), original.get(i))).as("field %d", i).isTrue();
        }
    }

    @Test
    public void dumpShowsOverlayNameAndPositionForMpoAndIpo() throws IOException {
        StringBuilder dump = new StringBuilder();
        try (var in = new ByteArrayInputStream(markOverlay(generated(1, 5)))) {
            new AfpDump().dump(in, dump);
        }

        assertThat(dump.toString())
                .contains("MPO")
                .contains("\"REPRINT\" as local ID " + OverlayWriter.LOCAL_ID)
                .contains("IPO")
                .contains("\"REPRINT\" at x=");
    }

    @Test
    public void overlayRunningOffThePageFailsTheMark() throws IOException {
        // On the 8.5 inch page (12240 units), an overlay 9 inches in starts past the edge.
        IllegalStateException e = assertThrows(IllegalStateException.class,
                () -> markOverlayAt(generated(1, 5),
                        new AfpReprintMark.Position(9.0, 1.0)));

        assertThat(e.getMessage()).contains("falls off the page");
    }

    @Test
    public void overlayEndingExactlyAtTheRightEdgeIsPlaced() throws IOException {
        // 6.5 inches in, the 2-inch overlay ends at 8.5 inches: the page edge, not past it.
        byte[] marked = markOverlayAt(generated(1, 5), new AfpReprintMark.Position(6.5, 1.0));

        StructuredField include = fields(marked).stream()
                .filter(f -> f.type() == FieldType.IPO).findFirst().orElseThrow();
        assertThat(OverlayWriter.readIncludePageOverlay(include.data()).x()).isEqualTo(9_360);
    }

    @Test
    public void pageWithoutEnvironmentGroupFailsTheMark() throws IOException {
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        AfpWriter afp = new AfpWriter(out);
        afp.begin(FieldType.BDT, "RUN");
        afp.begin(FieldType.BNG, "S0000001");
        afp.begin(FieldType.BPG, "P0000001");
        afp.write(FieldType.PGD, PageBuilder.pageDescriptor(12_240, 15_840));
        afp.end(FieldType.EPG);
        afp.end(FieldType.ENG);
        afp.end(FieldType.EDT);
        afp.flush();

        IllegalStateException e = assertThrows(IllegalStateException.class,
                () -> markOverlayAt(out.toByteArray(), AfpReprintMark.Position.DEFAULT));

        assertThat(e.getMessage()).contains("environment group");
    }

    private static boolean same(StructuredField a, StructuredField b) {
        return a.type() == b.type() && Arrays.equals(a.data(), b.data());
    }

    private static int indexOf(List<StructuredField> fields, FieldType type) {
        for (int i = 0; i < fields.size(); i++) {
            if (fields.get(i).type() == type) {
                return i;
            }
        }
        return -1;
    }

    private static int indexOfNamed(List<StructuredField> fields, FieldType type) {
        for (int i = 0; i < fields.size(); i++) {
            if (fields.get(i).type() == type && OverlayWriter.isReprintName(fields.get(i).data())) {
                return i;
            }
        }
        return -1;
    }
}
