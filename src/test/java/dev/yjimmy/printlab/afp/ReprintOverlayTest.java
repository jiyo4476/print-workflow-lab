package dev.yjimmy.printlab.afp;

import static org.assertj.core.api.Assertions.assertThat;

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
    public void existingResourceGroupGetsOverlayAdded() throws IOException {
        // A document with its own resource group before its first page: the overlay goes into
        // that group, before its ERG, rather than in a second group (PRD-21, FR-2).
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        AfpWriter afp = new AfpWriter(out);
        afp.begin(FieldType.BDT, "RUN");
        afp.begin(FieldType.BRG, "RESGRP00");
        afp.end(FieldType.ERG);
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
        assertThat(overlay).isGreaterThan(0);
        assertThat(overlay).isLessThan(erg);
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

        assertThat(countNamed(twice, FieldType.BMO)).isEqualTo(1);
        assertThat(countNamed(twice, FieldType.IPO))
                .isEqualTo(count(twice, FieldType.BPG));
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
        List<StructuredField> marked = fields(markOverlay(generated(2, 3)));

        // Every original field appears in the marked document, in the same order, with the same
        // type and data. The inserted overlay fields are the only extras.
        int next = 0;
        for (StructuredField field : marked) {
            if (next < original.size() && same(field, original.get(next))) {
                next++;
            }
        }
        assertThat(next).as("original fields found in order").isEqualTo(original.size());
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
